package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.ln

/**
 * Modo revenda (3.1), aviso do evento de transferências (3.2) e treino que valoriza (3.3). Nada aqui gasta Boss Coins nem compra sozinho:
 * só marca no Mercado quem está abaixo do preço-alvo e mede o lucro real depois (plano `resale` por slot).
 *
 * O Mercado só mostra o PREÇO pedido (não o valor do jogador): o valor é ESTIMADO por regressão (log do valor ~ força + idade) sobre o próprio elenco
 * do slot, e a revenda sai sempre marcada como estimativa, com o nº de jogadores usados e o erro típico.
 */
object Resale {
    /** Margem de segurança sobre o preço de venda esperado: só vale comprar abaixo de (valor × razão) × (1 − margem). */
    const val MARGIN = 0.25
    const val MAX_PICKS = 5

    class ValueModel(val a: Double, val b: Double, val c: Double, val n: Int, val err: Double) {
        fun predict(strength: Int, age: Int): Double = exp(a + b * strength + c * age)
    }

    /** log(valor em M) = a + b·força + c·idade, mínimos quadrados sobre o elenco (≥8 jogadores com valor, força e idade). */
    fun fitValue(players: List<PlayerEntity>): ValueModel? {
        val pts = players.mapNotNull { p ->
            val v = Money.parse(p.valueText)?.takeIf { it > 0.0 } ?: return@mapNotNull null
            val s = p.strength ?: return@mapNotNull null; val a = p.age ?: return@mapNotNull null
            Triple(s.toDouble(), a.toDouble(), ln(v))
        }
        if (pts.size < 8) return null
        // equações normais 3×3 (1, s, a)
        val m = Array(3) { DoubleArray(4) }
        for ((s, a, y) in pts) { val x = doubleArrayOf(1.0, s, a); for (i in 0..2) { for (j in 0..2) m[i][j] += x[i] * x[j]; m[i][3] += x[i] * y } }
        for (i in 0..2) {
            var p = i; for (r in i + 1..2) if (kotlin.math.abs(m[r][i]) > kotlin.math.abs(m[p][i])) p = r
            if (kotlin.math.abs(m[p][i]) < 1e-9) return null
            val t = m[i]; m[i] = m[p]; m[p] = t
            for (r in 0..2) if (r != i) { val f = m[r][i] / m[i][i]; for (c in i..3) m[r][c] -= f * m[i][c] }
        }
        val a0 = m[0][3] / m[0][0]; val b0 = m[1][3] / m[1][1]; val c0 = m[2][3] / m[2][2]
        val rmse = Math.sqrt(pts.sumOf { (s, a, y) -> val e = y - (a0 + b0 * s + c0 * a); e * e } / pts.size)
        if (b0 <= 0.0) return null        // valor tem de subir com a força; senão a amostra não serve
        return ValueModel(a0, b0, c0, pts.size, rmse)
    }

    class Pick(val name: String, val nameKey: String, val strength: Int?, val age: Int?, val price: Double, val estValue: Double, val target: Double, val profit: Double)

    /** Jogadores do Mercado com preço pedido ≤ preço-alvo. `ratio` = quanto a CPU paga (aprendido ou teto da liga). */
    fun picks(listings: List<ListingEntity>, mine: Set<String>, model: ValueModel?, ratio: Double, cashM: Double?): List<Pick> {
        if (model == null) return emptyList()
        return listings.filter { it.nameKey !in mine }.mapNotNull { l ->
            val price = Money.parse(l.priceText)?.takeIf { it > 0.0 } ?: return@mapNotNull null
            val s = l.strength ?: return@mapNotNull null; val a = l.age ?: return@mapNotNull null
            if (cashM != null && price > cashM) return@mapNotNull null
            val est = model.predict(s, a)
            val sell = est * ratio
            val target = sell * (1 - MARGIN)
            if (price > target) null else Pick(l.name, l.nameKey, s, a, price, est, target, sell - price)
        }.sortedByDescending { it.profit }.take(MAX_PICKS)
    }

    private fun m(x: Double) = Playbook.money(x)

    /** Avisos de revenda do slot (vazio quando não há elenco para estimar o valor ou nada passa do preço-alvo). */
    suspend fun tips(repo: Repo, slot: Int, f: Map<String, StoredField>, events: Set<OsmEvents.Kind>, listedUsed: Int?, now: Long): List<Playbook.Tip> {
        val players = repo.playersOf(slot).filter { it.owner == "MY" }
        val ledger = Ledger.parse(repo.dao.plan(slot, "ledger")?.json)
        val hist = repo.dao.plan(slot, "phist")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        track(repo, slot, ledger, now)
        val paid = SellPrices.learnedRatio(ledger, hist)
        val ceiling = repo.dao.plan(slot, "ceiling")?.json?.let { runCatching { JSONObject(it).optDouble("r", Playbook.MAX_PRICE) }.getOrNull() } ?: Playbook.MAX_PRICE
        val ratio = paid?.first ?: ceiling
        val cap = SlotRules.load(repo, slot)?.maxBuy
        val listings = repo.dao.listingsOf(slot).filter { cap == null || (it.strength ?: 0) <= cap }
        val model = fitValue(players)
        val transfer = OsmEvents.Kind.TRANSFER in events
        val maxListed = if (transfer) 6 else Playbook.MAX_LISTED
        val free = listedUsed?.let { (maxListed - it).coerceAtLeast(0) }
        val cash = Money.parse(f[K.CASH]?.value)
        val ps = picks(listings, players.map { it.nameKey }.toSet(), model, ratio, cash)
        val summary = summaryTip(repo, slot)
        if (ps.isEmpty()) return listOfNotNull(summary)
        flag(repo, slot, ps, ratio, now)
        val lines = ps.take(3).joinToString("; ") { "${it.name} (${it.strength ?: "?"}, ${it.age ?: "?"}a) pedem ${m(it.price)} → lucro esperado ~${m(it.profit)}" }
        val why = "Preço-alvo = valor × ${"%.2f".format(ratio).replace('.', ',')} (${if (paid != null) "a CPU pagou isso nas suas ${paid.second} vendas" else "teto da liga; ainda sem 3 vendas suas"}) menos ${(MARGIN * 100).toInt()}% de margem. " +
            "O Mercado só mostra o preço pedido: o VALOR é ESTIMADO (${model!!.n} jogadores do seu elenco, erro típico ~${(model.err * 100).toInt()}%), então confira o valor no cartão antes de comprar. " +
            (free?.let { if (it > 0) "Vagas livres na lista de venda: $it de $maxListed. " else "Lista de venda cheia ($maxListed de $maxListed): venda antes de comprar. " } ?: "") +
            (cash?.let { "Caixa: ${m(it)}. " } ?: "") +
            (if (transfer) "Evento de transferências: a CPU paga o máximo, revender agora rende mais. " else "") + "Nunca gasta Boss Coins."
        return listOfNotNull(Playbook.Tip("🔁", "Revenda: ${ps.size} do Mercado abaixo do preço-alvo — $lines", why, if (transfer) 94 else 55, 6), summary)
    }

    // ---- livro de revendas (plano `resale`): marcados, comprados e vendidos, com lucro e tempo reais
    private fun load(repo0: JSONObject?) = repo0 ?: JSONObject()

    private suspend fun flag(repo: Repo, slot: Int, ps: List<Pick>, ratio: Double, now: Long) {
        val j = load(repo.dao.plan(slot, "resale")?.json?.let { runCatching { JSONObject(it) }.getOrNull() })
        val fl = j.optJSONObject("flags") ?: JSONObject().also { j.put("flags", it) }
        var ch = false
        for (p in ps) if (!fl.has(p.nameKey)) { fl.put(p.nameKey, JSONObject().put("n", p.name).put("price", p.price).put("sell", p.price + p.profit).put("ratio", ratio).put("at", now)); ch = true }
        // esquece marcas com mais de 7 dias que nunca foram compradas
        for (k in fl.keys().asSequence().toList()) if (!fl.getJSONObject(k).has("bought") && now - fl.getJSONObject(k).optLong("at") > 7 * 86400000L) { fl.remove(k); ch = true }
        if (ch) repo.dao.putPlan(PlanEntity(slot, "resale", j.toString(), now))
    }

    /** Liga a compra e a venda do livro de caixa às marcas: lucro REAL (venda − compra, só com preços exatos) e dias até vender. */
    suspend fun track(repo: Repo, slot: Int, ledger: List<Ledger.Entry>, now: Long) {
        val j = repo.dao.plan(slot, "resale")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        val fl = j.optJSONObject("flags") ?: return
        val done = j.optJSONArray("done") ?: JSONArray().also { j.put("done", it) }
        var ch = false
        for (k in fl.keys().asSequence().toList()) {
            val o = fl.getJSONObject(k)
            val at = o.optLong("at")
            if (!o.has("bought")) {
                val b = ledger.filter { it.type == "buy" && it.key == k && it.at >= at - 3600000L && it.price != null && !it.estimated }.minByOrNull { it.at }
                if (b != null) { o.put("bought", b.price).put("boughtAt", b.at); ch = true }
            }
            if (o.has("bought")) {
                val s = ledger.filter { it.type == "sell" && it.key == k && it.at > o.optLong("boughtAt") && it.price != null && !it.estimated }.minByOrNull { it.at }
                if (s != null) {
                    done.put(JSONObject().put("n", o.optString("n")).put("bought", o.optDouble("bought")).put("sold", s.price).put("profit", s.price!! - o.optDouble("bought"))
                        .put("days", Math.round((s.at - o.optLong("boughtAt")) / 86400000.0 * 10) / 10.0).put("at", s.at))
                    fl.remove(k); ch = true
                }
            }
        }
        if (ch) repo.dao.putPlan(PlanEntity(slot, "resale", j.toString(), now))
    }

    class Stats(val n: Int, val profit: Double, val avgDays: Double, val open: Int)
    fun stats(json: String?): Stats {
        val j = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Stats(0, 0.0, 0.0, 0)
        val d = j.optJSONArray("done") ?: JSONArray()
        val items = (0 until d.length()).mapNotNull { d.optJSONObject(it) }
        val open = j.optJSONObject("flags")?.let { fl -> fl.keys().asSequence().count { fl.getJSONObject(it).has("bought") } } ?: 0
        return Stats(items.size, items.sumOf { it.optDouble("profit") }, if (items.isEmpty()) 0.0 else items.sumOf { it.optDouble("days") } / items.size, open)
    }

    private suspend fun summaryTip(repo: Repo, slot: Int): Playbook.Tip? {
        val s = stats(repo.dao.plan(slot, "resale")?.json)
        if (s.n == 0 && s.open == 0) return null
        return Playbook.Tip("📈", "Revendas: ${s.n} concluída(s), lucro real ${m(s.profit)}" + (if (s.n > 0) ", ${"%.1f".format(s.avgDays).replace('.', ',')} dia(s) até vender em média" else "") + (if (s.open > 0) " • ${s.open} comprada(s) à espera de venda" else ""),
            "Medido no livro de caixa só com preços exatos (compra e venda lidas na tela de Negociações); estimativa não entra.", 20, 6)
    }

    // ---- 3.2: aviso do evento "Loucura de transferências"
    class Line(val name: String, val ask: Double?, val note: String)

    /** O que vender no slot durante o evento: excesso do MarketEngine (preço a pedir = valor × teto) e jogadores já comprados para revenda. */
    suspend fun transferLines(repo: Repo, slot: Int): List<Line> {
        val ledger = Ledger.parse(repo.dao.plan(slot, "ledger")?.json)
        val hist = repo.dao.plan(slot, "phist")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val paid = SellPrices.learnedRatio(ledger, hist)?.first
        val ceiling = repo.dao.plan(slot, "ceiling")?.json?.let { runCatching { JSONObject(it).optDouble("r", Playbook.MAX_PRICE) }.getOrNull() } ?: Playbook.MAX_PRICE
        val out = ArrayList<Line>()
        val plan = Director.marketPlan(repo, slot)
        for (s in plan?.sell.orEmpty()) out.add(Line(s.name, s.valueM?.let { Playbook.prices(it, true, ceiling, paid).first }, "excesso de ${s.cat}"))
        val mine = repo.playersOf(slot).filter { it.owner == "MY" }
        val fl = repo.dao.plan(slot, "resale")?.json?.let { runCatching { JSONObject(it).optJSONObject("flags") }.getOrNull() }
        if (fl != null) for (k in fl.keys()) {
            val o = fl.getJSONObject(k); if (!o.has("bought")) continue
            val p = mine.firstOrNull { it.nameKey == k } ?: continue
            if (out.none { it.name == p.name }) out.add(Line(p.name, Money.parse(p.valueText)?.let { Playbook.prices(it, true, ceiling, paid).first }, "revenda (comprado por ${m(o.optDouble("bought"))})"))
        }
        return out
    }

    fun transferText(lines: List<Line>): String = lines.take(5).joinToString("\n") { "• ${it.name}: ${it.ask?.let { a -> "peça até ${m(a)}" } ?: "peça o máximo"} (${it.note})" }
}

/** 3.3: quanto o VALOR sobe por dia de treino, por faixa de idade (medido no histórico `phist`, como [TrainLearn.rates] faz com a força). */
object TrainValue {
    /** Faixa → (M por dia de treino, nº de medições). Só pares de leituras seguidas com o jogador treinando no 1º (0,2–4 dias). */
    fun rates(hists: List<JSONObject>, ages: Map<String, Int?>): Map<String, Pair<Double, Int>> {
        val gain = HashMap<String, Double>(); val days = HashMap<String, Double>(); val n = HashMap<String, Int>()
        for (h in hists) for (k in h.keys()) {
            val pts = Growth.points(h, k).filter { it.value != null }
            val b = TrainLearn.bucket(ages[k])
            for (i in 0 until pts.size - 1) {
                val a = pts[i]; val c = pts[i + 1]
                if (!a.training) continue
                val d = (c.at - a.at) / 86400000.0
                if (d < 0.2 || d > 4.0) continue
                val g = c.value!! - a.value!!
                if (g < -2.0 || g > 5.0) continue
                gain[b] = (gain[b] ?: 0.0) + g; days[b] = (days[b] ?: 0.0) + d; n[b] = (n[b] ?: 0) + 1
            }
        }
        return days.keys.filter { (days[it] ?: 0.0) >= 1.0 }.associateWith { Pair((gain[it] ?: 0.0) / days[it]!!, n[it] ?: 0) }
    }

    /** Quem mais valoriza por dia de treino entre [cands] (só faixas medidas). Devolve o jogador, M/dia e nº de medições da faixa. */
    fun pick(cands: List<PlayerEntity>, rates: Map<String, Pair<Double, Int>>): Triple<PlayerEntity, Double, Int>? =
        cands.mapNotNull { p -> rates[TrainLearn.bucket(p.age)]?.let { r -> Triple(p, r.first, r.second) } }.filter { it.second > 0.0 }.maxByOrNull { it.second }

    fun coverage(rates: Map<String, Pair<Double, Int>>): String =
        if (rates.isEmpty()) "ainda sem medições de valor" else rates.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}: ${it.value.second} medição(ões)" }
}

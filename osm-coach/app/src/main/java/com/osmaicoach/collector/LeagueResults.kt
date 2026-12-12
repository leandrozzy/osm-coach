package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Resultados de TODOS os jogos da liga (tela de resultados da jornada), classificação cruzada e Radar do rival (24/11).
 * Guardado no plano "lres" do slot: { "<competição>|<total>": { "<jornada>": { "<casa>|<fora>": {h,a,gh,ga,n,at} }, ... } }.
 * Uma partida é salva uma vez (por slot, competição/temporada, jornada e confronto); reler só confirma. Leitura incerta nunca apaga dado melhor.
 * Layout da tela NÃO validado com print real (o parser é tolerante: linha "A 1-2 B" ou nome | placar | nome na mesma altura).
 */
object LeagueResults {
    data class Game(val home: String, val away: String, val gh: Int, val ga: Int)
    /** [stage] = fase da copa (2 oitavos … 5 final) quando o cabeçalho da lista é "Oitavos-de-final" etc. em vez de "Jornada N"; [pending] = confrontos SEM placar (a jogar). */
    data class Parsed(val round: Int?, val games: List<Game>, val stage: Int? = null, val pending: List<Pair<String, String>> = emptyList())
    /** Contexto da rolagem: o cabeçalho "Jornada N" some ao rolar; só herda dentro da mesma sessão de tela. */
    class Session { var slot: Int = -1; var round: Int = -1; var at: Long = 0L; var stage: Int = 0; var hdrAt: Long = 0L; var eid: String? = null
        fun reset() { slot = -1; round = -1; at = 0L; stage = 0; hdrAt = 0L; eid = null }
        /** Herança válida: mesmo slot, mesma edição, ≤40 s da última leitura E ≤90 s do último cabeçalho EXPLÍCITO (a cadeia não se renova sozinha). */
        fun fresh(slot: Int, now: Long, eid: String?): Boolean = this.slot == slot && now - at <= INHERIT_MS && now - hdrAt <= HEADER_MS && this.eid == eid }
    const val INHERIT_MS = 40_000L
    const val HEADER_MS = 90_000L

    private val RX_SCORE = Regex("^(\\d{1,2})\\s*[-–:xX×]\\s*(\\d{1,2})$")
    private val RX_LINE = Regex("^(.+?)\\s+(\\d{1,2})\\s*[-–:xX×]\\s*(\\d{1,2})\\s+(.+)$")
    private val RX_ROUND = Regex("(?:jornada|rodada)\\s*(\\d{1,2})")

    private fun isOtherScreen(t: String): Boolean =
        t.contains("primeira parte") || t.contains("homem do jogo") || t.contains("resumo da epoca") || t.contains("zonas de acao") ||
            t.contains("gm-gs") || t.contains("plantel") && t.contains("idade") || t.contains("preparacao para o jogo")

    /** Cabeçalhos da lista (jornada ou fase) com a altura em que aparecem; o de cima é a barra fixa, os de baixo são títulos de seção DENTRO da lista. */
    private class Head(val yc: Float, val round: Int?, val stage: Int?)
    private fun heads(o: OcrResult): List<Head> = o.lines.filter { it.yc >= 0.10f && it.xc in 0.25f..0.75f }.mapNotNull { l ->
        val r = RX_ROUND.find(Txt.norm(l.text))?.groupValues?.get(1)?.toIntOrNull()
        if (r != null) Head(l.yc, r, null) else phaseOf(l.text)?.let { Head(l.yc, null, it) }
    }.sortedBy { it.yc }

    /**
     * A lista de Resultados é contínua: a barra azul do topo mostra a jornada/fase da seção que está no alto, mas mais abaixo pode começar OUTRA seção (título "Jornada N"
     * ou "Fase preliminar" no meio da lista). Cada jogo pertence ao último cabeçalho acima dele; sem isso jogos de uma jornada eram gravados na outra.
     */
    fun sections(o: OcrResult): List<Parsed> {
        val hs = heads(o)
        val distinct = ArrayList<Head>()
        for (h in hs) { val last = distinct.lastOrNull(); if (last == null || last.round != h.round || last.stage != h.stage) distinct.add(h) }
        if (distinct.size <= 1) return listOfNotNull(parse(o))
        val out = ArrayList<Parsed>()
        for ((i, h) in distinct.withIndex()) {
            val from = if (i == 0) 0f else h.yc - 0.01f
            val to = if (i + 1 < distinct.size) distinct[i + 1].yc - 0.01f else 2f
            val band = OcrResult(o.lines.filter { it.yc >= from && it.yc < to }, o.tokens.filter { (it.t + it.b) / 2 >= from && (it.t + it.b) / 2 < to })
            val sub = parseCore(band, h.round?.let { listOf(it) } ?: emptyList(), h.stage, true)
            if (sub != null) out.add(sub)
        }
        return out
    }

    fun parse(o: OcrResult): Parsed? {
        val t = Txt.norm(o.fullText)
        if (isOtherScreen(t)) return null
        val rounds = o.lines.filter { it.yc < 0.40f }.mapNotNull { RX_ROUND.find(Txt.norm(it.text))?.groupValues?.get(1)?.toIntOrNull() }.distinct()
        if (rounds.size > 1) return null                  // dois cabeçalhos diferentes: ambíguo (sections() separa)
        val stage = if (rounds.isEmpty()) o.lines.filter { it.yc < 0.40f && it.xc in 0.25f..0.75f }.mapNotNull { phaseOf(it.text) }.distinct().singleOrNull() else null
        return parseCore(o, rounds, stage, false)
    }

    private fun parseCore(o: OcrResult, rounds: List<Int>, stage: Int?, sectionBand: Boolean): Parsed? {
        val t = Txt.norm(o.fullText)
        if (isOtherScreen(t)) return null
        if (League.isStandingsScreen(o)) return null   // tabela da Classificação (nome + números) nunca é lista de confrontos a jogar
        val games = ArrayList<Game>()
        for (ln in o.lines) {
            val tx = ln.text.trim()
            val single = RX_LINE.find(tx)
            if (single != null && ln.r - ln.l > 0.30f) {
                val h = single.groupValues[1].trim(); val a = single.groupValues[4].trim()
                if (Txt.letters(h) >= 2 && Txt.letters(a) >= 2 && single.groupValues[2].toInt() <= 15 && single.groupValues[3].toInt() <= 15) { games.add(Game(h, a, single.groupValues[2].toInt(), single.groupValues[3].toInt())); continue }
            }
            val sc = RX_SCORE.find(tx) ?: continue
            if (ln.xc !in 0.30f..0.70f || ln.yc < 0.12f || sc.groupValues[1].toInt() > 15 || sc.groupValues[2].toInt() > 15) continue
            // cada lado tem 2 linhas: NOME (em cima) e apelido do treinador (embaixo, mais fraco); o placar fica entre as duas. Vale a de cima.
            val same = o.lines.filter { it !== ln && abs(it.yc - ln.yc) <= 0.050f && Txt.letters(it.text) >= 2 }
            val left = same.filter { it.r <= ln.l + 0.03f }.minByOrNull { it.yc }
            val right = same.filter { it.l >= ln.r - 0.03f }.minByOrNull { it.yc }
            if (left == null || right == null) continue
            games.add(Game(left.text.trim(), right.text.trim(), sc.groupValues[1].toInt(), sc.groupValues[2].toInt()))
        }
        val uniq = games.distinctBy { Txt.key(it.home) + "|" + Txt.key(it.away) }
        // cabeçalho de copa na MESMA lista ("Oitavos-de-final", "Quartos de final", "Meias finais", "Final"): nunca vira "Jornada"
        val hasHeader = rounds.isNotEmpty() || stage != null
        val minRows = if (hasHeader) 2 else 3
        val pend = pendingPairs(o, uniq).let { if ((it.size >= 2 && (hasHeader || uniq.size >= minRows || it.size >= 3)) || (it.size == 1 && hasHeader && stage != null)) it else emptyList() }
        if (uniq.size < minRows && pend.isEmpty()) return null
        return Parsed(rounds.firstOrNull(), if (uniq.size >= minRows) uniq else emptyList(), stage, pend)
    }

    /**
     * Confrontos SEM placar da lista de resultados (jogo ainda por fazer: no lugar do placar o OSM mostra o árbitro e o termômetro): nome da casa à esquerda e do
     * visitante à direita na MESMA altura, sem número no meio. A linha do apelido do treinador (logo abaixo do nome) não conta como confronto.
     */
    /** Apelidos de treinador (Txt.key) dos clubes do cadastro do slot em leitura; ResultsIngest preenche antes de ler a tela. */
    @Volatile var nickHint: Set<String> = emptySet()

    fun pendingPairs(o: OcrResult, played: List<Game>): List<Pair<String, String>> {
        val scoreYs = o.lines.filter { it.xc in 0.30f..0.70f && RX_SCORE.find(it.text.trim()) != null }.map { it.yc }
        // tela de cartões da copa (placar com os nomes embaixo, "VS" nos jogos a definir): não é lista de confrontos
        if ((scoreYs.isNotEmpty() && played.isEmpty()) || o.lines.any { Txt.norm(it.text) == "vs" }) return emptyList()
        val names = o.lines.filter { it.yc >= 0.12f && Txt.letters(it.text) >= 3 && RX_SCORE.find(it.text.trim()) == null && phaseOf(it.text) == null && !junkName(it.text) }
        val left = names.filter { it.xc < 0.40f && it.r <= 0.52f }.sortedBy { it.yc }
        val right = names.filter { it.xc > 0.60f && it.l >= 0.48f }
        class P(val yc: Float, val h: String, val a: String)
        val pairs = left.mapNotNull { l ->
            val r = right.filter { abs(it.yc - l.yc) <= 0.02f }.minByOrNull { abs(it.yc - l.yc) } ?: return@mapNotNull null
            if (scoreYs.any { abs(it - l.yc) <= 0.03f }) return@mapNotNull null
            P(l.yc, l.text.trim(), r.text.trim())
        }
        // OCR que perdeu o NOME de um lado (nome longo sobre o brasão, ex. "EC Cruzeiro Belo Horizonte") e leu só o apelido do treinador logo abaixo: o apelido CONHECIDO
        // (cadastro do slot) fica ~0,04 abaixo do nome do outro lado e nunca pareava (±0,02). Só vale com apelido conhecido, sem par e ABAIXO do outro nome (≤0,055).
        val usedL = pairs.map { it.h }.toSet(); val usedR = pairs.map { it.a }.toSet()
        val hint = nickHint
        val extra = ArrayList<P>()
        if (hint.isNotEmpty()) {
            val fl = left.filter { it.text.trim() !in usedL }; val fr = right.filter { it.text.trim() !in usedR }
            for (l in fl) if (Txt.key(l.text) in hint) {
                val r = fr.filter { it.yc < l.yc && l.yc - it.yc <= 0.055f && Txt.key(it.text) !in hint }.minByOrNull { l.yc - it.yc } ?: continue
                if (scoreYs.none { abs(it - r.yc) <= 0.03f }) extra.add(P(r.yc, l.text.trim(), r.text.trim()))
            }
            for (r in fr) if (Txt.key(r.text) in hint) {
                val l = fl.filter { it.yc < r.yc && r.yc - it.yc <= 0.055f && Txt.key(it.text) !in hint }.minByOrNull { r.yc - it.yc } ?: continue
                if (scoreYs.none { abs(it - l.yc) <= 0.03f }) extra.add(P(l.yc, l.text.trim(), r.text.trim()))
            }
        }
        val all = pairs + extra
        val rows = all.filter { p -> all.none { q -> p.yc - q.yc in 0.01f..0.045f } }
        return rows.map { Pair(it.h, it.a) }.filter { (h, a) -> !same(h, a) && played.none { g -> same(g.home, h) && same(g.away, a) } }
            .distinctBy { Txt.key(it.first) + "|" + Txt.key(it.second) }
    }

    // ------------------------------------------------------------------ chave estável da competição
    // O nome da competição lido pelo OCR varia ("Alemanha 3ª divisão" → "3divisaoo"/"pdivisao", "Brasileirão" → "brasileiraoo"): cada variante criava uma chave nova e os
    // resultados/jogos a jogar/copa ficavam repartidos. As chaves da MESMA competição (mesmo prefixo copa|, mesmo total de rodadas, nome igual sem letras duplicadas ou ≥0,85 parecido)
    // são tratadas como uma só: gravação cai na chave que já existe (e funde as outras nela, sem apagar jogo) e a leitura une todas.
    private val META = setOf("lastAt", "lastComp", "lastRound")
    private fun splitKey(k: String): Triple<String, String, String> {
        val cup = k.startsWith("copa|"); val body = if (cup) k.removePrefix("copa|") else k
        val i = body.lastIndexOf('|')
        return Triple(if (cup) "copa|" else "", if (i >= 0) body.substring(0, i) else body, if (i >= 0) body.substring(i + 1) else "")
    }
    private fun collapse(n: String): String = n.replace(Regex("(.)\\1+"), "$1")
    fun sameComp(a: String, b: String): Boolean {
        if (a == b) return true
        val (pa, na, ta) = splitKey(a); val (pb, nb, tb) = splitKey(b)
        if (pa != pb || ta != tb) return false
        return collapse(na) == collapse(nb) || Txt.sim(na, nb) >= 0.85
    }
    fun variantKeys(root: JSONObject?, comp: String): List<String> {
        root ?: return listOf(comp)
        val out = ArrayList<String>()
        if (root.has(comp)) out.add(comp)
        for (k in root.keys()) if (k !in META && k != comp && sameComp(k, comp)) out.add(k)
        return if (out.isEmpty()) listOf(comp) else out
    }
    /** Une as variantes de `comp` numa só (cópia; não altera o original): rodada a rodada, jogo a jogo (o mais confirmado fica). */
    fun unified(root: JSONObject?, comp: String): JSONObject? {
        root ?: return null
        val keys = variantKeys(root, comp).filter { root.has(it) }
        if (keys.isEmpty()) return null
        if (keys.size == 1) return root.optJSONObject(keys[0])
        val out = JSONObject()
        for (k in keys) { val c = root.optJSONObject(k) ?: continue
            for (rk in c.keys()) { val r = c.optJSONObject(rk) ?: continue; val tr = out.optJSONObject(rk) ?: JSONObject().also { out.put(rk, it) }
                for (gk in r.keys()) { val e = r.optJSONObject(gk) ?: continue
                    val have = tr.optJSONObject(gk)
                    val dup = tr.keys().asSequence().firstOrNull { x -> tr.optJSONObject(x)?.let { same(it.optString("h"), e.optString("h")) && same(it.optString("a"), e.optString("a")) } == true }
                    if (dup == null) tr.put(gk, e) else if (have == null && dup != gk) { /* mesmo confronto com outra grafia: já está */ }
                    else if ((tr.optJSONObject(dup)?.optInt("n", 1) ?: 0) < e.optInt("n", 1)) tr.put(dup, e)
                } } }
        return out
    }
    /** Chave onde gravar: a variante que já existe (a com mais rodadas), senão a nova; as outras variantes são fundidas nela. */
    private fun target(root: JSONObject, comp: String): String {
        val keys = variantKeys(root, comp).filter { root.has(it) }
        if (keys.isEmpty()) return comp
        val t = keys.maxByOrNull { root.optJSONObject(it)?.length() ?: 0 }!!
        if (keys.size > 1) { root.put(t, unified(root, comp)); for (k in keys) if (k != t) root.remove(k) }
        return t
    }

    /**
     * Limpeza do que já está guardado (lres2/lfix): tira jogo cujo nome não é clube da competição (lixo de banner, nome de jogador, "Casa", "Fora"), troca a grafia pela canônica
     * e tira o jogo repetido (mesma rodada, mesmo confronto escrito de outro jeito). Só roda com a lista de clubes oficial (≥8). Devolve (JSON novo, removidos) ou null se nada mudou.
     */
    fun purge(root: JSONObject?, canon: List<String>, maxRound: Int? = null, ligaCap: Int? = null): Pair<JSONObject, Int>? {
        root ?: return null
        if (canon.size < 8) return null
        var removed = 0; var changed = false
        for (k in root.keys().asSequence().toList()) {
            if (k in META) continue
            val c = root.optJSONObject(k) ?: continue
            val cup = k.startsWith("copa|")
            for (rk in c.keys().asSequence().toList()) {
                val r = c.optJSONObject(rk) ?: continue
                // rodada que ainda NÃO foi jogada nesta edição não tem resultado: é de uma edição antiga (ex.: rodadas 8–38 com o jogo na 7)
                if (!cup && maxRound != null && (rk.toIntOrNull() ?: 0) > maxRound + 1) { removed += r.length(); c.remove(rk); changed = true; continue }
                val seen = HashSet<String>()
                for (gk in r.keys().asSequence().toList()) {
                    val e = r.optJSONObject(gk) ?: continue
                    val h = knownClub(e.optString("h"), canon); val a = knownClub(e.optString("a"), canon)
                    if (h == null || a == null || h == a || junkName(e.optString("h")) || junkName(e.optString("a")) || !seen.add(Txt.key(h) + "|" + Txt.key(a))) { r.remove(gk); removed++; changed = true; continue }
                    if (e.optString("h") != h || e.optString("a") != a) { e.put("h", h).put("a", a); changed = true }
                }
                // um clube joga UMA vez por rodada/fase e a rodada comporta `cap` jogos: ficam os lidos mais RECENTEMENTE (o resto é de outra edição ou leitura errada)
                val cap = if (cup) cupCap(rk.toIntOrNull() ?: 0, ligaCap?.times(2)) else ligaCap
                val used = HashSet<String>(); var cnt = 0
                for (gk in r.keys().asSequence().toList().sortedByDescending { r.optJSONObject(it)?.optLong("at") ?: 0L }) {
                    val e = r.optJSONObject(gk) ?: continue
                    val hk = Txt.key(e.optString("h")); val ak = Txt.key(e.optString("a"))
                    if (hk in used || ak in used || (cap != null && cnt >= cap)) { r.remove(gk); removed++; changed = true; continue }
                    used.add(hk); used.add(ak); cnt++
                }
            }
        }
        return if (changed) Pair(root, removed) else null
    }

    /** Tamanho da fase da copa: 8/4/2/1; a preliminar é o que falta para chegar a 16 (20 clubes → 4 jogos, os outros 12 entram nas oitavas). */
    fun cupCap(stage: Int, clubs: Int?): Int? = CUP_SIZE[stage] ?: if (stage == 1 && clubs != null && clubs in 17..31) clubs - 16 else null

    private class Sec(val key: String, val round: Int, val obj: JSONObject)
    private fun sections(root: JSONObject?, key: String): List<Sec> {
        root ?: return emptyList()
        val c = root.optJSONObject(target(root, key)) ?: return emptyList()
        return c.keys().asSequence().toList().mapNotNull { rk -> c.optJSONObject(rk)?.let { o -> rk.toIntOrNull()?.let { Sec(key, it, o) } } }
    }
    private fun entries(o: JSONObject) = o.keys().asSequence().toList().mapNotNull { k -> o.optJSONObject(k)?.let { Pair(k, it) } }
    private fun maxAt(o: JSONObject) = entries(o).maxOfOrNull { it.second.optLong("at") } ?: 0L

    /**
     * Repara o que já está gravado, só com regras do futebol (nada é apagado se não houver prova):
     * (1) todos os jogos de uma rodada/fase começam juntos: rodada com confronto A JOGAR não tem placar, e vice-versa; vale o mais recente;
     * (2) rodada da liga/fase da copa acima do que comporta: sai o que também está (mesmo confronto e placar) em outra seção;
     * Devolve quantos jogos saíram.
     */
    fun reconcile(lres: JSONObject?, lfix: JSONObject?, comp: String, clubs: Int?): Int {
        var n = 0
        val ck = "copa|$comp"
        // por PARTIDA (nunca por rodada inteira): confronto a jogar que já tem resultado gravado na MESMA rodada/fase sai da lista de pendentes; o resto das duas listas fica
        for (key in listOf(comp, ck)) {
            for (ps in sections(lfix, key)) {
                val sc = sections(lres, key).firstOrNull { it.round == ps.round } ?: continue
                for ((pk, pe) in entries(ps.obj)) {
                    if (entries(sc.obj).any { (_, re) -> same(re.optString("h"), pe.optString("h")) && same(re.optString("a"), pe.optString("a")) }) { ps.obj.remove(pk); n++ }
                }
            }
        }
        // (a regra "mesmo confronto e placar na liga e na copa" foi REMOVIDA: coincidência de placar não prova identidade; o excesso é barrado na gravação por `fitRound`)
        return n
    }

    /** Seção (liga: rodada; copa: fase) onde o que a tela mostra JÁ está gravado (mesmo confronto e placar; a jogar: mesmo confronto). Só devolve se for UMA só seção. */
    fun locate(lres: JSONObject?, lfix: JSONObject?, comp: String, games: List<Game>, pend: List<Pair<String, String>>): Triple<Boolean, Int, Int>? {
        val hits = HashMap<Pair<Boolean, Int>, Int>()
        for ((cup, key) in listOf(false to comp, true to "copa|$comp")) {
            for (sc in sections(lres, key)) {
                val c = games.count { g -> entries(sc.obj).any { (_, e) -> same(e.optString("h"), g.home) && same(e.optString("a"), g.away) && e.optInt("gh") == g.gh && e.optInt("ga") == g.ga } }
                if (c > 0) hits[cup to sc.round] = (hits[cup to sc.round] ?: 0) + c
            }
            for (ps in sections(lfix, key)) {
                val c = pend.count { (h, a) -> entries(ps.obj).any { (_, e) -> same(e.optString("h"), h) && same(e.optString("a"), a) } }
                if (c > 0) hits[cup to ps.round] = (hits[cup to ps.round] ?: 0) + c
            }
        }
        if (hits.isEmpty()) return null
        val best = hits.maxByOrNull { it.value }!!
        if (hits.count { it.value == best.value } > 1) return null
        return Triple(best.key.first, best.key.second, best.value)
    }

    /** A tela atual manda: jogo guardado na rodada/fase que bate com um clube de jogo NOVO mas com outro adversário é de outra edição/leitura errada e sai. Devolve quantos saíram. */
    fun dropClashes(root: JSONObject?, comp: String, round: Int, news: List<Game>): Int {
        root ?: return 0
        val c = root.optJSONObject(target(root, comp)) ?: return 0
        val r = c.optJSONObject(round.toString()) ?: return 0
        var n = 0
        for (gk in r.keys().asSequence().toList()) {
            val e = r.optJSONObject(gk) ?: continue
            val h = e.optString("h"); val a = e.optString("a")
            val samePair = news.any { same(it.home, h) && same(it.away, a) }
            val clash = news.any { g -> same(g.home, h) || same(g.away, h) || same(g.home, a) || same(g.away, a) }
            // jogo já confirmado em 2+ leituras NÃO é derrubado por uma leitura nova (o jogo não se repete: a leitura nova é que está errada)
            if (!samePair && clash && e.optInt("n", 1) < 2) { r.remove(gk); n++ }
        }
        return n
    }

    /** Jogos novos que cabem na rodada/fase: nenhum clube repetido com outro adversário (contra o já guardado e entre si) e no máximo `cap` jogos. */
    fun fitRound(have: List<Stored>, news: List<Game>, cap: Int?): List<Game> {
        val out = ArrayList<Game>()
        var total = have.size
        for (g in news) {
            val sameGame = have.any { same(it.home, g.home) && same(it.away, g.away) } || out.any { same(it.home, g.home) && same(it.away, g.away) }
            if (sameGame) { out.add(g); continue }   // releitura do mesmo jogo só confirma
            val clash = have.any { same(it.home, g.home) || same(it.away, g.home) || same(it.home, g.away) || same(it.away, g.away) } ||
                out.any { same(it.home, g.home) || same(it.away, g.home) || same(it.home, g.away) || same(it.away, g.away) }
            if (clash || (cap != null && total >= cap)) continue
            out.add(g); total++
        }
        return out
    }

    /** Confrontos a jogar guardados à parte (plano "lfix": { "<chave>": { "<rodada ou fase>": { "<casa|fora>": {h,a,at} } } }); jogo que já tem placar sai. */
    /**
     * A leitura atual, com o cabeçalho da jornada/fase à vista, manda: o mesmo mandante x visitante gravado em OUTRA rodada/fase da mesma chave (leitura antiga atribuída
     * ao cabeçalho errado) sai. Serve ao plano de jogados (`lres2`) e de a jogar (`lfix`); a rodada atual não é tocada. Devolve quantos saíram.
     */
    fun evictElsewhere(root: JSONObject?, comp: String, round: Int, pairs: List<Pair<String, String>>, maxN: Int = Int.MAX_VALUE): Int {
        root ?: return 0
        if (pairs.isEmpty()) return 0
        val c = root.optJSONObject(target(root, comp)) ?: return 0
        var n = 0
        for (rk in c.keys().asSequence().toList()) {
            if (rk == round.toString()) continue
            val r = c.optJSONObject(rk) ?: continue
            for (gk in r.keys().asSequence().toList()) {
                val e = r.optJSONObject(gk) ?: continue
                if (e.optInt("n", 1) <= maxN && pairs.any { (h, a) -> same(h, e.optString("h")) && same(a, e.optString("a")) }) { r.remove(gk); n++ }
            }
            if (r.length() == 0) c.remove(rk)
        }
        return n
    }

    fun storePending(old: JSONObject?, comp: String, round: Int, pend: List<Pair<String, String>>, now: Long): JSONObject {
        val root = old ?: JSONObject()
        val tk = target(root, comp)
        val c = root.optJSONObject(tk) ?: JSONObject().also { root.put(tk, it) }
        val r = c.optJSONObject(round.toString()) ?: JSONObject().also { c.put(round.toString(), it) }
        for ((h, a) in pend) {
            // o mesmo confronto lido com grafia um pouco diferente é UM só (antes ficava duplicado e a rodada "tinha" jogo a mais)
            val hit = r.keys().asSequence().firstOrNull { k -> r.optJSONObject(k)?.let { e -> same(e.optString("h"), h) && same(e.optString("a"), a) } == true }
            if (hit != null) r.getJSONObject(hit).let { it.put("at", now).put("n", it.optInt("n", 1) + 1) }
            else r.put(Txt.key(h) + "|" + Txt.key(a), JSONObject().put("h", h.trim()).put("a", a.trim()).put("n", 1).put("at", now))
        }
        return root
    }

    fun pending(j: JSONObject?, comp: String, round: Int, played: List<Stored> = emptyList()): List<Pair<String, String>> {
        val r = unified(j, comp)?.optJSONObject(round.toString()) ?: return emptyList()
        return r.keys().asSequence().mapNotNull { r.optJSONObject(it) }.map { Pair(it.optString("h"), it.optString("a")) }
            .filter { (h, a) -> h.isNotBlank() && a.isNotBlank() && !junkName(h) && !junkName(a) && !Overlay.own(h) && !Overlay.own(a) && played.none { it.round == round && same(it.home, h) && same(it.away, a) } }.toList()
            .let { l -> val out = ArrayList<Pair<String, String>>(); for (x in l) if (out.none { same(it.first, x.first) && same(it.second, x.second) }) out.add(x); out as List<Pair<String, String>> }
    }

    // ------------------------------------------------------------------ copa (fases: cartões com escudos, placar no meio e nomes embaixo)
    val PHASES = listOf("fase preliminar" to 1, "oitavos" to 2, "quartos" to 3, "meias" to 4, "final" to 5)
    fun phaseOf(text: String): Int? {
        val n = Txt.norm(text).trim()
        if (n.length > 30 || n.contains("jornada")) return null
        return PHASES.firstOrNull { (k, _) -> if (k == "final") n == "final" else n.startsWith(k) }?.second
    }

    /** Fase da copa (1 preliminar … 5 final) e os jogos JÁ JOGADOS dela (placar lido); "VS" = a definir/ainda não jogado, fica de fora. */
    class CupParsed(val games: List<Pair<Int, Game>>)
    fun parseCup(o: OcrResult): CupParsed? {
        val heads = o.lines.filter { it.xc in 0.35f..0.65f && it.yc < 0.97f }.mapNotNull { l -> phaseOf(l.text)?.let { Pair(l, it) } }.sortedBy { it.first.yc }
        if (heads.isEmpty()) return null
        val out = ArrayList<Pair<Int, Game>>()
        for (ln in o.lines) {
            val sc = RX_SCORE.find(ln.text.trim()) ?: continue
            if (sc.groupValues[1].toInt() > 15 || sc.groupValues[2].toInt() > 15) continue
            val head = heads.lastOrNull { it.first.yc < ln.yc } ?: continue
            if (ln.yc - head.first.yc > 0.45f) continue
            val cardW = 0.25f; val idx = (ln.xc / cardW).toInt().coerceIn(0, 3); val l0 = idx * cardW; val r0 = l0 + cardW
            val below = o.lines.filter { it.yc in (ln.yc + 0.05f)..(ln.yc + 0.22f) && it.xc in l0..r0 && Txt.letters(it.text) >= 2 && Txt.norm(it.text) != "vs" }
            val left = below.filter { it.xc < ln.xc }.minByOrNull { it.yc }
            val right = below.filter { it.xc > ln.xc }.minByOrNull { it.yc }
            if (left == null || right == null) continue
            out.add(Pair(head.second, Game(left.text.trim(), right.text.trim(), sc.groupValues[1].toInt(), sc.groupValues[2].toInt())))
        }
        return if (out.isEmpty()) null else CupParsed(out.distinctBy { it.first.toString() + Txt.key(it.second.home) + Txt.key(it.second.away) })
    }

    /** Define a jornada da leitura: do cabeçalho, ou herdada da MESMA tela/sessão (mesmo slot, até 40 s, cadeia contínua). Senão null = não salva. */
    fun resolveRound(p: Parsed, slot: Int, now: Long, s: Session, eid: String? = null): Int? {
        if (p.round != null) { s.slot = slot; s.round = p.round; s.at = now; s.hdrAt = now; s.eid = eid; return p.round }
        if (s.round > 0 && s.fresh(slot, now, eid)) { s.at = now; return s.round }
        return null
    }

    // ------------------------------------------------------------------ guardar
    fun compKey(f: Map<String, StoredField>): String? {
        val c = (f[K.COMPETITION]?.value ?: f[K.HUB_TITLE]?.value)?.takeIf { FieldMerge.known(it) } ?: return null
        val tot = f[K.ROUND_TOTAL]?.value?.filter { it.isDigit() }.orEmpty()
        return Txt.key(c).take(40) + "|" + tot
    }

    // "SK Sturm Graz ||" / "I|" / "Il" = "SK Sturm Graz II" (o OCR troca os traços do numeral); II ≠ III
    private fun same(a: String, b: String): Boolean {
        if (Txt.key(a) == Txt.key(b)) return true
        if (Clubs.same(a, b)) return true
        fun suf(s: String) = CrestAdmin.look(s).takeLastWhile { it == 'i' }.length
        return suf(a) == suf(b) && Txt.sim(Txt.key(a), Txt.key(b)) >= 0.85
    }
    fun sameClub(a: String, b: String): Boolean = same(a, b)

    /** Texto que NÃO é clube: coluna "Casa/Fora", faixa "35/45 PONTOS", "25- ANNIVERSARY", fase da copa, vaga a definir. */
    fun junkName(n: String): Boolean {
        val t = Txt.norm(n)
        return Fixtures.notAClub(n) || t in setOf("casa", "fora", "vs", "resultados", "classificacao", "calendario") ||
            Regex("\\d+\\s*h\\s*\\d+\\s*m|\\d+\\s*m\\s*\\d+\\s*s").containsMatchIn(t) || Regex("^\\d+[a-z]").containsMatchIn(t.trim()) ||
            t.contains("pontos") || t.contains("descanso") || t.contains("anniver") || t.contains("jornada") || t.contains("resultado")
    }

    /** Texto que é apelido de treinador (lido como se fosse clube): contém o apelido de algum clube da Classificação. */
    fun nickLike(n: String, nicks: List<String>): Boolean { val k = Txt.key(n); return nicks.any { it.length >= 5 && k.contains(Txt.key(it)) } }

    /** Tira do gravado o que não pode ser clube (cronômetro, número colado, apelido de treinador). Devolve quantos saíram. */
    fun purgeJunk(root: JSONObject?, nicks: List<String>): Int {
        root ?: return 0
        var n = 0
        for (k in root.keys().asSequence().toList()) {
            if (k in META) continue
            val c = root.optJSONObject(k) ?: continue
            for (rk in c.keys().asSequence().toList()) {
                val r = c.optJSONObject(rk) ?: continue
                for (gk in r.keys().asSequence().toList()) {
                    val e = r.optJSONObject(gk) ?: continue
                    val h = e.optString("h"); val a = e.optString("a")
                    if (junkName(h) || junkName(a) || nickLike(h, nicks) || nickLike(a, nicks)) { r.remove(gk); n++ }
                }
            }
        }
        return n
    }

    /** Nome do clube conhecido (Classificação do início da temporada, meu time, rivais do calendário): os clubes não mudam durante a temporada. */
    fun knownClub(n: String, canon: List<String>, nicks: List<Pair<String, String>> = emptyList()): String? {
        canon.firstOrNull { same(it, n) }?.let { return it }
        // o OCR da lista às vezes só traz o apelido do treinador (nome do clube comprido/coberto): o apelido É do clube do cadastro
        val k = Txt.key(n)
        if (k.length >= 5) {
            val byNick = nicks.filter { (nk, _) -> nk.length >= 5 && (nk == k || (nk.length >= 7 && Txt.sim(nk, k) >= 0.88)) }.map { it.second }.distinct()
            if (byNick.size == 1) return canon.firstOrNull { it == byNick[0] } ?: byNick[0]
        }
        // um caractere trocado pelo OCR ("1LFC", "5G Sonnenhof", "5C Fortuna"): só vale se UM clube conhecido é claramente o mais parecido
        if (k.length >= 8) {
            fun suf(s: String) = CrestAdmin.look(s).takeLastWhile { it == 'i' }.length
            val sc = canon.filter { suf(it) == suf(n) }.map { it to Txt.sim(Txt.key(it), k) }.sortedByDescending { it.second }
            if (sc.isNotEmpty() && sc[0].second >= 0.88 && (sc.size == 1 || sc[0].second - sc[1].second >= 0.06)) return sc[0].first
        }
        return null
    }

    private const val INDEP_MS = 600_000L

    /** Grava as partidas; devolve quantas são NOVAS. Dado existente só é confirmado (n+1); placar conflitante fica com o mais confirmado. */
    fun store(old: JSONObject?, comp: String, round: Int, games: List<Game>, canon: List<String>, now: Long): Pair<JSONObject, Int> {
        val root = old ?: JSONObject()
        val tk = target(root, comp)
        val c = root.optJSONObject(tk) ?: JSONObject().also { root.put(tk, it) }
        val r = c.optJSONObject(round.toString()) ?: JSONObject().also { c.put(round.toString(), it) }
        var added = 0
        fun canonical(n: String): String = canon.firstOrNull { same(it, n) } ?: n.trim()
        for (g in games) {
            val h = canonical(g.home); val a = canonical(g.away)
            if (same(h, a)) continue
            var hit: String? = null
            for (k in r.keys()) { val e = r.optJSONObject(k) ?: continue; if (same(e.optString("h"), h) && same(e.optString("a"), a)) { hit = k; break } }
            if (hit == null) {
                r.put(Txt.key(h) + "|" + Txt.key(a), JSONObject().put("h", h).put("a", a).put("gh", g.gh).put("ga", g.ga).put("n", 1).put("at", now)); added++
            } else {
                val e = r.getJSONObject(hit)
                val bk = now / INDEP_MS   // leitura INDEPENDENTE = janela de 10 min (quadros seguidos da mesma captura contam 1)
                if (e.optInt("gh") == g.gh && e.optInt("ga") == g.ga) {
                    e.put("n", e.optInt("n", 1) + 1).put("at", now)
                    val rb = e.optJSONArray("rb") ?: JSONArray().also { e.put("rb", it) }
                    if ((0 until rb.length()).none { rb.optLong(it) == bk } && rb.length() < 30) rb.put(bk)
                } else {
                    // placar DIFERENTE: candidato conflitante guardado à parte (leituras INDEPENDENTES = capturas com horários distintos; quadros repetidos da mesma captura contam 1)
                    val alt = e.optJSONObject("alt") ?: JSONObject().also { e.put("alt", it) }
                    val ck = "${g.gh}-${g.ga}"
                    val times = alt.optJSONArray(ck) ?: JSONArray().also { alt.put(ck, it) }
                    if ((0 until times.length()).none { times.optLong(it) == bk } && times.length() < 30) times.put(bk)
                    e.put("conf", true)
                    // corrige só com evidência claramente melhor: ≥3 leituras INDEPENDENTES E ao menos 2 a mais que as independentes do placar atual
                    // (o n do placar atual acumula quadros da mesma captura e não serve de régua; sem registro de janelas conta 1)
                    val curInd = maxOf(1, e.optJSONArray("rb")?.length() ?: 1)
                    if (times.length() >= 3 && times.length() >= curInd + 2) {
                        val hist = e.optJSONArray("hist") ?: JSONArray().also { e.put("hist", it) }
                        hist.put(JSONObject().put("de", "${e.optInt("gh")}-${e.optInt("ga")}").put("n", e.optInt("n", 1)).put("para", ck).put("leituras", times.length()).put("at", now))
                        e.put("gh", g.gh).put("ga", g.ga).put("n", times.length()).put("at", now).remove("alt"); e.remove("conf"); e.put("rb", JSONArray(times.toString()))
                    }
                }
            }
        }
        root.put("lastAt", now).put("lastComp", comp).put("lastRound", round)
        return Pair(root, added)
    }

    class Stored(val round: Int, val home: String, val away: String, val gh: Int, val ga: Int, val n: Int, val at: Long)

    fun games(j: JSONObject?, comp: String): List<Stored> {
        val c = unified(j, comp) ?: return emptyList()
        val out = ArrayList<Stored>()
        for (rk in c.keys()) {
            val rn = rk.toIntOrNull() ?: continue
            val r = c.optJSONObject(rk) ?: continue
            for (k in r.keys()) { val e = r.optJSONObject(k) ?: continue; out.add(Stored(rn, e.optString("h"), e.optString("a"), e.optInt("gh"), e.optInt("ga"), e.optInt("n", 1), e.optLong("at"))) }
        }
        return canonicalize(out).first
    }

    /**
     * Junta variações do nome do mesmo clube ("Athletico-PR"/"Atletico PR": o OCR lê diferente em cada passada) e tira o jogo repetido da mesma jornada.
     * Devolve os jogos já com o nome canônico e a quantidade de clubes distintos.
     */
    fun canonicalize(all: List<Stored>): Pair<List<Stored>, Int> {
        val count = HashMap<String, Int>()
        for (g in all) { count[g.home] = (count[g.home] ?: 0) + g.n; count[g.away] = (count[g.away] ?: 0) + g.n }
        val reps = ArrayList<String>(); val map = HashMap<String, String>()
        for (name in count.keys.sortedByDescending { count[it] }) {
            val k = Txt.key(name)
            val rep = reps.firstOrNull { r -> Txt.key(r) == k || same(r, name) }   // II ≠ III (mesma proteção do cadastro); sem limiar frouxo de similaridade
            if (rep == null) { reps.add(name); map[name] = name } else map[name] = rep
        }
        val seen = HashSet<String>(); val out = ArrayList<Stored>()
        for (g in all.sortedWith(compareBy({ it.round }, { -it.n }))) {
            val h = map[g.home] ?: g.home; val a = map[g.away] ?: g.away
            if (h == a || !seen.add("${g.round}|${Txt.key(h)}|${Txt.key(a)}")) continue
            out.add(Stored(g.round, h, a, g.gh, g.ga, g.n, g.at))
        }
        return Pair(out.sortedWith(compareBy({ it.round }, { it.home })), reps.size)
    }

    /**
     * Cobertura: jornadas lidas, jogos por jornada, quantos clubes a liga tem (pelos nomes lidos, ou pela classificação) e o que falta:
     * jornadas jogadas sem nenhuma leitura (missing), com menos jogos que o esperado (partial) ou com MAIS (over: nome lido de dois jeitos).
     */
    class Coverage(
        val rounds: Int, val games: Int, val perRound: Map<Int, Int>, val expectedPerRound: Int?, val lastAt: Long,
        val clubs: Int = 0, val missing: List<Int> = emptyList(), val partial: List<Int> = emptyList(), val over: List<Int> = emptyList()
    )
    fun coverage(j: JSONObject?, comp: String, clubs: Int?, played: Int? = null): Coverage? {
        val (g, nClubs) = canonicalize(games0(j, comp))
        if (g.isEmpty()) return null
        val per = g.groupBy { it.round }.mapValues { it.value.size }.toSortedMap()
        val n = (clubs?.takeIf { it >= 4 } ?: nClubs).takeIf { it in 4..40 }
        val exp = n?.div(2)
        val last = played?.takeIf { it > 0 } ?: per.keys.max()
        val missing = (1..last).filter { it !in per }
        val partial = if (exp != null) per.filter { it.value < exp }.keys.toList() else emptyList()
        val over = if (exp != null) per.filter { it.value > exp }.keys.toList() else emptyList()
        return Coverage(per.size, g.size, per, exp, g.maxOf { it.at }, nClubs, missing, partial, over)
    }

    private fun games0(j: JSONObject?, comp: String): List<Stored> {
        val c = unified(j, comp) ?: return emptyList()
        val out = ArrayList<Stored>()
        for (rk in c.keys()) {
            val rn = rk.toIntOrNull() ?: continue
            val r = c.optJSONObject(rk) ?: continue
            for (k in r.keys()) { val e = r.optJSONObject(k) ?: continue; out.add(Stored(rn, e.optString("h"), e.optString("a"), e.optInt("gh"), e.optInt("ga"), e.optInt("n", 1), e.optLong("at"))) }
        }
        return out
    }

    // ------------------------------------------------------------------ classificação feita só com os resultados lidos
    class Derived(val rows: List<League.Row>, val rounds: Int, val tieAmbiguous: Boolean)

    /**
     * Monta a tabela SÓ dos resultados lidos, e só quando eles estão COMPLETOS: todas as jornadas de 1 até a última lida com exatamente clubes/2 jogos
     * (senão qualquer jornada faltando mudaria os pontos). Ordem: pontos, saldo, gols pró (o desempate real do OSM é desconhecido: `tieAmbiguous`).
     */
    fun tableFromResults(all: List<Stored>): Derived? {
        val (g, clubs) = canonicalize(all)
        if (g.isEmpty() || clubs < 4 || clubs % 2 != 0) return null
        val per = g.groupBy { it.round }
        val last = per.keys.max()
        if ((1..last).any { (per[it]?.size ?: 0) != clubs / 2 }) return null
        val pts = HashMap<String, IntArray>()   // j, v, e, d, pts, gf, ga
        fun row(n: String) = pts.getOrPut(n) { IntArray(7) }
        for (x in g) {
            val h = row(x.home); val a = row(x.away)
            h[0]++; a[0]++; h[5] += x.gh; h[6] += x.ga; a[5] += x.ga; a[6] += x.gh
            if (x.gh > x.ga) { h[1]++; h[4] += 3; a[3]++ } else if (x.gh < x.ga) { a[1]++; a[4] += 3; h[3]++ } else { h[2]++; a[2]++; h[4]++; a[4]++ }
        }
        val sorted = pts.entries.sortedWith(compareByDescending<Map.Entry<String, IntArray>> { it.value[4] }.thenByDescending { it.value[5] - it.value[6] }.thenByDescending { it.value[5] })
        val rows = sorted.mapIndexed { i, e -> val v = e.value; League.Row(e.key, null, i + 1, v[0], v[1], v[2], v[3], v[4], v[5], v[6]) }
        val tie = sorted.zipWithNext().any { (a, b) -> a.value[4] == b.value[4] && a.value[5] - a.value[6] == b.value[5] - b.value[6] && a.value[5] == b.value[5] }
        return Derived(rows, last, tie)
    }

    // ------------------------------------------------------------------ classificação ajustada (sem somar duas vezes)
    class Adj(val club: String, val rank: Int?, val j: Int, val pts: Int, val applied: List<String>)
    class AdjResult(val rows: List<Adj>, val skipped: Int, val mixedRounds: Boolean, val unmatched: Int = 0, val roundGap: Int = 0, val maxSkippedRound: Int = 0)

    /**
     * Parte da classificação LIDA e só soma partidas que ela AINDA NÃO inclui: o jogo da jornada R está incluído se os dois clubes já têm j ≥ R.
     * Se os dois têm j = R−1 soma 3/1/0 (estimativa); qualquer outra combinação (jogos anteriores faltando, só um incluído) não entra.
     */
    fun adjust(st: List<League.Row>, games: List<Stored>): AdjResult {
        val base = st.filter { it.j != null && it.pts != null }
        val pts = HashMap<String, Int>(); val jj = HashMap<String, Int>(); val ap = HashMap<String, MutableList<String>>()
        for (r in base) { pts[r.club] = r.pts!!; jj[r.club] = r.j!!; ap[r.club] = ArrayList() }
        var skipped = 0; var unmatched = 0; var roundGap = 0; var maxRound = 0
        for (g in games.sortedBy { it.round }) {
            val h = League.find(base, g.home)?.club; val a = League.find(base, g.away)?.club
            if (h == null || a == null || h == a) { skipped++; unmatched++; continue }
            val jh = jj[h]!!; val ja = jj[a]!!
            when {
                jh >= g.round && ja >= g.round -> {}                        // já está na tabela
                jh == g.round - 1 && ja == g.round - 1 -> {
                    val (ph, pa) = if (g.gh > g.ga) Pair(3, 0) else if (g.gh < g.ga) Pair(0, 3) else Pair(1, 1)
                    pts[h] = pts[h]!! + ph; pts[a] = pts[a]!! + pa; jj[h] = jh + 1; jj[a] = ja + 1
                    ap[h]!!.add("J${g.round} ${g.home} ${g.gh}×${g.ga} ${g.away}"); ap[a]!!.add("J${g.round} ${g.home} ${g.gh}×${g.ga} ${g.away}")
                }
                else -> { skipped++; roundGap++; maxRound = maxOf(maxRound, g.round) }
            }
        }
        val rows = base.map { Adj(it.club, it.rank, jj[it.club]!!, pts[it.club]!!, ap[it.club]!!) }
        val js = rows.map { it.j }
        return AdjResult(rows, skipped, js.isNotEmpty() && js.max() - js.min() > 1, unmatched, roundGap, maxRound)
    }

    fun rankOf(rows: List<Adj>, club: String?): Int? {
        val me = rows.firstOrNull { League.key(it.club) == League.key(club ?: "") } ?: return null
        return 1 + rows.count { it.pts > me.pts }
    }

    // ------------------------------------------------------------------ comparar duas classificações
    class Movement(val rankFrom: Int, val rankTo: Int, val passed: List<String>, val closed: List<String>, val affecting: List<String>, val ptsGain: Int)

    /** Duas fotos comparáveis (≥80% dos mesmos clubes, com posição nas duas): quem ultrapassei, quem encostou e os resultados que mexeram. */
    fun movement(snaps: JSONArray?, myClub: String?, games: List<Stored>): Movement? {
        if (snaps == null || snaps.length() < 2 || myClub == null) return null
        val a = snaps.getJSONObject(snaps.length() - 2).optJSONObject("r") ?: return null
        val b = snaps.getJSONObject(snaps.length() - 1).optJSONObject("r") ?: return null
        val common = a.keys().asSequence().filter { b.has(it) }.toList()
        if (common.size < 0.8 * maxOf(a.length(), b.length())) return null
        val mk = common.firstOrNull { Txt.sim(it, League.key(myClub)) >= 0.85 } ?: return null
        fun rk(o: JSONObject, k: String) = o.getJSONArray(k).getInt(0)
        fun pt(o: JSONObject, k: String) = o.getJSONArray(k).getInt(2)
        fun jn(o: JSONObject, k: String) = o.getJSONArray(k).getInt(1)
        if (rk(a, mk) < 1 || rk(b, mk) < 1 || jn(b, mk) <= jn(a, mk)) return null
        val passed = ArrayList<String>(); val closed = ArrayList<String>()
        for (k in common) {
            if (k == mk) continue
            val name = b.getJSONArray(k).getString(3)
            if (rk(a, k) in 1 until rk(a, mk) && rk(b, k) > rk(b, mk)) passed.add(name)
            else if (rk(a, k) > rk(a, mk) && rk(b, k) > rk(b, mk)) {
                val gapA = pt(a, mk) - pt(a, k); val gapB = pt(b, mk) - pt(b, k)
                if (gapB < gapA && gapB in 0..3) closed.add(name)
            }
        }
        val rounds = (jn(a, mk) + 1)..jn(b, mk)
        val names = (passed + closed + b.getJSONArray(mk).getString(3)).map { League.key(it) }
        val aff = games.filter { it.round in rounds && names.any { n -> Txt.sim(n, League.key(it.home)) >= 0.85 || Txt.sim(n, League.key(it.away)) >= 0.85 } }
            .map { "J${it.round} ${it.home} ${it.gh}×${it.ga} ${it.away}" }
        return Movement(rk(a, mk), rk(b, mk), passed, closed, aff, pt(b, mk) - pt(a, mk))
    }

    // ------------------------------------------------------------------ projeção
    class Projection(
        val confirmedBest: Int, val confirmedWorst: Int, val remaining: Int,
        val estimateRank: Int?, val estimatePts: Int?, val tieNote: Boolean,
        val ifWin: Int?, val ifDraw: Int?, val ifLoss: Int?, val effectNote: String?, val limits: List<String>
    )

    /**
     * Faixa de posição final. "Confirmada" = só aritmética (todos ganham/perdem tudo o que falta; empate de pontos = desempate DESCONHECIDO, conta como possível contra mim
     * e nunca a favor). "Estimativa" = ritmo de pontos por jogo até agora (j ≥ 5), rotulada. Efeito do próximo jogo: minha posição na tabela atual se eu somar 3/1/0 (os outros não jogam).
     */
    fun project(adj: AdjResult, myClub: String?, totalRounds: Int?, hasNextGame: Boolean): Projection? {
        val rows = adj.rows
        if (rows.size < 4 || myClub == null) return null
        val me = rows.firstOrNull { League.key(it.club) == League.key(myClub) } ?: League.find(rows.map { League.Row(it.club, null, it.rank) }, myClub)?.let { m -> rows.firstOrNull { it.club == m.club } } ?: return null
        val lim = ArrayList<String>()
        if (adj.mixedRounds) lim.add("a tabela mistura jornadas diferentes: o efeito do próximo jogo não é comparável")
        if (adj.unmatched > 0) lim.add("${adj.unmatched} resultado(s) com clube que não achei na classificação lida")
        if (adj.roundGap > 0) lim.add("${adj.roundGap} resultado(s) lido(s) são de jornada que a classificação guardada ainda não alcança (J${adj.maxSkippedRound}): leia a Classificação de novo para somar")
        val tot = totalRounds?.takeIf { it >= me.j }
        if (tot == null) lim.add("total de jornadas desconhecido: sem faixa final")
        val rem = tot?.minus(me.j)
        var best = 0; var worst = 0
        var estRank: Int? = null; var estPts: Int? = null; var ties = false
        if (tot != null) {
            val myMax = me.pts + 3 * (tot - me.j)
            best = 1 + rows.count { it.club != me.club && it.pts > myMax }
            worst = 1 + rows.count { it.club != me.club && it.pts + 3 * maxOf(0, tot - it.j) >= me.pts }
            if (rows.all { it.j >= 5 }) {
                fun proj(r: Adj) = r.pts + Math.round(r.pts.toDouble() / r.j * (tot - r.j)).toInt()
                estPts = proj(me); estRank = 1 + rows.count { it.club != me.club && proj(it) > estPts }
                ties = rows.any { it.club != me.club && proj(it) == estPts }
            } else lim.add("menos de 5 jogos em algum clube: sem estimativa por ritmo")
        }
        var w: Int? = null; var d: Int? = null; var l: Int? = null; var note: String? = null
        if (hasNextGame && !adj.mixedRounds) {
            fun rankWith(add: Int) = 1 + rows.count { it.club != me.club && it.pts > me.pts + add }
            fun tied(add: Int) = rows.any { it.club != me.club && it.pts == me.pts + add }
            w = rankWith(3); d = rankWith(1); l = rankWith(0)
            note = "posição na tabela atual somando o resultado do próximo jogo; os outros jogos da rodada não entram" +
                (if (tied(3) || tied(1) || tied(0)) "; empate de pontos com outro clube: desempate desconhecido (posição é a melhor possível)" else "")
        } else if (!hasNextGame) lim.add("próximo jogo não confirmado no calendário: sem efeito de vitória/empate/derrota")
        return Projection(best, worst, rem ?: -1, estRank, estPts, ties, w, d, l, note, lim)
    }

    // ------------------------------------------------------------------ Radar do próximo rival
    class RadarGame(val round: Int, val opponent: String, val home: Boolean, val gf: Int, val ga: Int, val oppRank: Int?)
    class Radar(val rival: String, val games: List<RadarGame>, val homeAvg: Pair<Double, Double>?, val awayAvg: Pair<Double, Double>?, val reference: String?, val campaign: League.Row? = null)

    /** Até 5 partidas CONFIRMADAS (lidas) do rival na mesma competição; a amostra é a que existe (3 jogos = 3). Nada de formação/estilo deduzido. */
    /** Série de [team] nos resultados lidos: (V/E/D do mais antigo ao mais novo, até 5; rodada do último jogo). Só rodadas SEGUIDAS até a mais recente: rodada faltando = não adivinha o que veio antes. */
    fun formRun(all: List<Stored>, team: String?): Pair<String, Int> {
        if (team.isNullOrBlank()) return Pair("", 0)
        val mine = all.filter { same(it.home, team) || same(it.away, team) }.distinctBy { it.round }.sortedBy { it.round }
        if (mine.isEmpty()) return Pair("", 0)
        val run = ArrayList<Stored>()
        for (g in mine.reversed()) { if (run.isEmpty() || run.last().round - g.round == 1) run.add(g) else break }
        val f = run.reversed().takeLast(5).joinToString("") { g ->
            val home = same(g.home, team); val gf = if (home) g.gh else g.ga; val ga = if (home) g.ga else g.gh
            if (gf > ga) "V" else if (gf < ga) "D" else "E"
        }
        return Pair(f, mine.last().round)
    }

    fun formOf(all: List<Stored>, team: String?): String = formRun(all, team).first

    fun radar(all: List<Stored>, rival: String?, st: List<League.Row>, stAt: Long?): Radar? {
        if (rival.isNullOrBlank()) return null
        val camp = League.find(st, rival)?.takeIf { it.j != null && it.pts != null }
        val mine = all.filter { same(it.home, rival) || same(it.away, rival) }.sortedByDescending { it.round }.take(5)
        if (mine.isEmpty() && camp == null) return null
        val gs = mine.map { g ->
            val home = same(g.home, rival)
            val opp = if (home) g.away else g.home
            RadarGame(g.round, opp, home, if (home) g.gh else g.ga, if (home) g.ga else g.gh, League.find(st, opp)?.rank)
        }
        fun avg(l: List<RadarGame>) = if (l.isEmpty()) null else Pair(l.sumOf { it.gf }.toDouble() / l.size, l.sumOf { it.ga }.toDouble() / l.size)
        val ref = if (st.any { it.rank != null } && stAt != null) "posição na classificação lida em " + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("pt", "BR")).format(java.util.Date(stAt)) + " (a de hoje, não a da data do jogo)" else null
        return Radar(rival, gs, avg(gs.filter { it.home }), avg(gs.filter { !it.home }), ref, camp)
    }
}

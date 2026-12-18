package com.osmaicoach.collector

import org.json.JSONObject
import kotlin.math.abs

/**
 * Central de batalha (24/11): lê a tela de resultados da batalha (duas equipes, jornada, PLACAR OFICIAL ACUMULADO do cabeçalho, linhas com jogos e pontos).
 * Regras: o agregado vem SÓ do cabeçalho (nunca é somado das linhas: 78×60 já inclui tudo); linhas são "contribuição da rodada", guardadas por nome (reler substitui,
 * não soma); minha equipe = ajuste "Minha equipe de batalha" (padrão uzMitaofc), esquerda ou direita, e a escolha é gravada em cada leitura (trocar a equipe vale
 * para as próximas e não reatribui o histórico). Dados por batalha (par de equipes) e por slot. Layout NÃO validado com print real.
 */
object Battle {
    const val DEFAULT_TEAM = "uzMitaofc"
    val DEFAULT_NAMES = listOf("uzMitaofc", "leandrozzy")
    const val SETTING = "battle_team"

    data class Row(val side: Char, val name: String, val games: Int, val pts: Int)
    data class Parsed(val left: String, val right: String, val aggL: Int, val aggR: Int, val round: Int?, val rows: List<Row>)

    private val RX_AGG = Regex("^(\\d{1,3})\\s*[-–:xX×]\\s*(\\d{1,3})$")
    private val RX_ONE = Regex("^(.+?)\\s+(\\d{1,3})\\s*[-–:xX×]\\s*(\\d{1,3})\\s+(.+)$")
    private val RX_ROUND = Regex("(?:jornada|rodada)\\s*(\\d{1,2})")

    fun parse(o: OcrResult): Parsed? {
        val t = Txt.norm(o.fullText)
        if (t.contains("gm-gs") || t.contains("primeira parte") || t.contains("homem do jogo")) return null
        val round = o.lines.filter { it.yc < 0.45f }.mapNotNull { RX_ROUND.find(Txt.norm(it.text))?.groupValues?.get(1)?.toIntOrNull() }.distinct().let { if (it.size == 1) it[0] else null }
        var left: String? = null; var right: String? = null; var aggL = 0; var aggR = 0; var aggY = 0f
        for (ln in o.lines.filter { it.yc in 0.05f..0.45f }) {
            val one = RX_ONE.find(ln.text.trim())
            if (one != null && ln.r - ln.l > 0.30f) { left = one.groupValues[1].trim(); right = one.groupValues[4].trim(); aggL = one.groupValues[2].toInt(); aggR = one.groupValues[3].toInt(); aggY = ln.yc; break }
            val sc = RX_AGG.find(ln.text.trim()) ?: continue
            if (ln.xc !in 0.30f..0.70f) continue
            val same = o.lines.filter { it !== ln && abs(it.yc - ln.yc) <= 0.05f && Txt.letters(it.text) >= 2 && RX_ROUND.find(Txt.norm(it.text)) == null }
            val lf = same.filter { it.r <= ln.l + 0.03f }.maxByOrNull { it.r } ?: continue
            val rt = same.filter { it.l >= ln.r - 0.03f }.minByOrNull { it.l } ?: continue
            left = lf.text.trim(); right = rt.text.trim(); aggL = sc.groupValues[1].toInt(); aggR = sc.groupValues[2].toInt(); aggY = ln.yc; break
        }
        if (left == null || right == null || Txt.key(left) == Txt.key(right)) return null
        // linhas: nome + (jogos, pontos) do mesmo lado
        val rows = ArrayList<Row>()
        for (ln in o.lines) {
            if (ln.yc <= aggY + 0.04f || Txt.letters(ln.text) < 2) continue
            if (RX_ROUND.find(Txt.norm(ln.text)) != null) continue
            val leftSide = ln.xc < 0.5f
            val ints = o.tokens.filter { abs(it.yc - ln.yc) <= 0.022f && it.l >= ln.r - 0.005f && (if (leftSide) it.xc < 0.52f else true) && it.text.all { c -> c.isDigit() } }
                .sortedBy { it.xc }.mapNotNull { it.text.toIntOrNull() }
            // a linha pode ser "Nome 5 12" já inteira
            val inline = ln.text.trim().split(Regex("\\s+"))
            val trailing = inline.reversed().takeWhile { it.all { c -> c.isDigit() } }.reversed().mapNotNull { it.toIntOrNull() }
            val nums = if (trailing.size >= 2) trailing.takeLast(2) else ints.take(2)
            if (nums.size < 2 || nums[0] > 40 || nums[1] > 999) continue
            val name = (if (trailing.size >= 2) inline.dropLast(trailing.size).joinToString(" ") else ln.text).trim()
            if (Txt.letters(name) < 2  ) continue
            rows.add(Row(if (leftSide) 'L' else 'R', name, nums[0], nums[1]))
        }
        return Parsed(left, right, aggL, aggR, round, rows.distinctBy { it.side.toString() + Txt.key(it.name) })
    }

    /**
     * Lista "Batalhas" do OSM: cada confronto tem uma faixa "Jornada N" e, logo abaixo, EQUIPE esquerda, placar oficial, escudo VS, placar, EQUIPE direita
     * (os dois números vêm em linhas separadas, não "57 - 72"). Cada faixa é um confronto. Sem nomes dos dois lados e os dois números = não lê.
     */
    fun parseVs(o: OcrResult): List<Parsed> {
        val t = Txt.norm(o.fullText)
        if (t.contains("gm-gs") || t.contains("primeira parte") || t.contains("homem do jogo")) return emptyList()
        val banners = o.lines.filter { it.xc in 0.35f..0.70f && RX_ROUND.matches(Txt.norm(it.text).trim()) }.sortedBy { it.yc }
        if (banners.isEmpty()) return emptyList()
        val out = ArrayList<Parsed>()
        for ((i, b) in banners.withIndex()) {
            val lo = b.yc + 0.03f; val hi = minOf(b.yc + 0.16f, (banners.getOrNull(i + 1)?.yc ?: 1f) - 0.02f)
            val band = o.lines.filter { it.yc in lo..hi }
            val nums = band.filter { it.xc in 0.38f..0.68f && it.text.trim().all { c -> c.isDigit() } && it.text.trim().length in 1..3 }
            val nl = nums.filter { it.xc < b.xc }.minByOrNull { abs(it.yc - (lo + hi) / 2) } ?: continue
            val nr = nums.filter { it.xc >= b.xc }.minByOrNull { abs(it.yc - nl.yc) } ?: continue
            fun name(left: Boolean) = band.filter { (if (left) it.xc < b.xc - 0.12f else it.xc > b.xc + 0.12f) && abs(it.yc - nl.yc) <= 0.05f && Txt.letters(it.text) >= 3 && !it.text.trim().all { c -> c.isDigit() } && Txt.norm(it.text).trim() != "vs" }
                .minByOrNull { abs(it.yc - nl.yc) }?.text?.trim()
            val l = name(true) ?: continue; val r = name(false) ?: continue
            if (Txt.key(l) == Txt.key(r)) continue
            val rd = RX_ROUND.find(Txt.norm(b.text))?.groupValues?.get(1)?.toIntOrNull()
            out.add(Parsed(l, r, nl.text.trim().toInt(), nr.text.trim().toInt(), rd, emptyList()))
        }
        return out
    }

    /** Qual lado sou eu. Igualdade de chave vence; senão similaridade ≥0,85; se os dois lados qualificam igual, é ambíguo (null: não adivinha). */
    /** Nomes da minha equipe: o digitado em Ajustes (aceita vários separados por vírgula) + os padrões (uzMitaofc e o nome do treinador leandrozzy, que aparece como equipe em algumas batalhas). */
    fun myNames(myTeam: String): List<String> {
        val configured = myTeam.split(',', ';', '|', '/').map { Txt.key(it) }.filter { it.length >= 3 }.distinct()
        // nome EXPLÍCITO (diferente do padrão) tem prioridade e NÃO soma os aliases antigos; os aliases padrão valem só com o ajuste no padrão/vazio
        val isDefault = configured.isEmpty() || (configured.size == 1 && configured[0] == Txt.key(DEFAULT_TEAM))
        return if (isDefault) (configured + DEFAULT_NAMES.map { Txt.key(it) }).distinct() else configured
    }

    fun mySide(myTeam: String, left: String, right: String): Char? {
        val names = myNames(myTeam)
        if (names.isEmpty()) return null
        fun score(n: String): Double { val k = Txt.key(n); return names.maxOf { m -> if (k == m) 1.0 else Txt.sim(k, m).takeIf { it >= 0.85 } ?: 0.0 } }
        val l = score(left); val r = score(right)
        return when { l == 0.0 && r == 0.0 -> null; l > r -> 'L'; r > l -> 'R'; else -> null }
    }

    fun battleId(left: String, right: String): String = listOf(Txt.key(left), Txt.key(right)).sorted().joinToString("~")

    /** Guarda uma leitura. Agregado: só do cabeçalho; mesma jornada com valor diferente fica com o mais confirmado; agregado nunca diminui entre jornadas. */
    fun store(old: JSONObject?, p: Parsed, round: Int?, myTeam: String, now: Long): JSONObject {
        val root = old ?: JSONObject()
        val id = battleId(p.left, p.right)
        // EDIÇÃO nova com as mesmas equipes: mesma jornada já guardada com placar oficial DIFERENTE, confirmado por 2 leituras iguais (uma só pode ser erro do OCR)
        // → a edição antiga vai para "<id>#eN" (histórico) e a atual começa limpa; nunca mistura os agregados.
        root.optJSONObject(id)?.let { cur0 ->
            val ag = cur0.optJSONObject("agg")
            val seen = if (round != null) ag?.optJSONObject(round.toString()) else null
            if (seen != null) {
                val flip0 = cur0.has("A") && Txt.key(cur0.optString("A")) != Txt.key(p.left)
                val nA = if (flip0) p.aggR else p.aggL; val nB = if (flip0) p.aggL else p.aggR
                if (seen.optInt("a") == nA && seen.optInt("b") == nB) cur0.remove("pendEd")
                else {
                    val pe = cur0.optJSONObject("pendEd")
                    if (pe != null && pe.optInt("r") == round && pe.optInt("a") == nA && pe.optInt("b") == nB) {
                        if (pe.optInt("n") + 1 >= 2) {
                            var k = 1; while (root.has("$id#e$k")) k++
                            cur0.remove("pendEd")
                            root.put("$id#e$k", cur0)
                            root.remove(id)
                        } else pe.put("n", pe.optInt("n") + 1)
                    } else cur0.put("pendEd", JSONObject().put("r", round).put("a", nA).put("b", nB).put("n", 1))
                }
            }
        }
        val b = root.optJSONObject(id) ?: JSONObject().put("first", now).also { root.put(id, it) }
        // equipes em ordem estável da PRIMEIRA leitura: se a tela inverteu os lados, inverte os números junto
        val flipped = b.has("A") && Txt.key(b.optString("A")) != Txt.key(p.left)
        if (!b.has("A")) b.put("A", p.left).put("B", p.right)
        val aggA = if (flipped) p.aggR else p.aggL; val aggB = if (flipped) p.aggL else p.aggR
        val mineSide = mySide(myTeam, p.left, p.right)
        val mineAB: String? = mineSide?.let { s -> if ((s == 'L') != flipped) "A" else "B" }
        if (mineAB != null && !b.has("mine")) b.put("mine", mineAB).put("mineName", myTeam)       // vale para o histórico desta batalha: trocar o ajuste depois não reatribui
        val aggs = b.optJSONObject("agg") ?: JSONObject().also { b.put("agg", it) }
        if (round != null) {
            val cur = aggs.optJSONObject(round.toString())
            val prevOk = aggs.keys().asSequence().mapNotNull { it.toIntOrNull()?.let { r -> Pair(r, aggs.getJSONObject(it)) } }
                .filter { it.first < round }.all { aggA >= it.second.optInt("a") && aggB >= it.second.optInt("b") }
            val laterOk = aggs.keys().asSequence().mapNotNull { it.toIntOrNull()?.let { r -> Pair(r, aggs.getJSONObject(it)) } }
                .filter { it.first > round }.all { aggA <= it.second.optInt("a") && aggB <= it.second.optInt("b") }
            if (prevOk && laterOk) {
                if (cur == null) aggs.put(round.toString(), JSONObject().put("a", aggA).put("b", aggB).put("n", 1).put("at", now))
                else if (cur.optInt("a") == aggA && cur.optInt("b") == aggB) cur.put("n", cur.optInt("n", 1) + 1).put("at", now)
                // conflito na mesma jornada: mantém o já confirmado
            }
            val rr = b.optJSONObject("rows") ?: JSONObject().also { b.put("rows", it) }
            val cr = rr.optJSONObject(round.toString()) ?: JSONObject().also { rr.put(round.toString(), it) }
            for (r in p.rows) {
                val side = if ((r.side == 'L') != flipped) "A" else "B"
                cr.put(side + "|" + Txt.key(r.name), JSONObject().put("name", r.name).put("g", r.games).put("p", r.pts))   // substitui: reler não soma
            }
            b.put("round", maxOf(b.optInt("round", 0), round))
        }
        b.put("at", now)
        return root
    }

    class State(
        val teamA: String, val teamB: String, val mine: String?, val round: Int?, val aggA: Int?, val aggB: Int?, val aggRound: Int?, val aggAt: Long,
        val contribA: Int?, val contribB: Int?, val contribSource: String?, val myRow: Row?, val pendingKnown: Boolean,
        /** Leitura MAIS NOVA que não achou minha equipe ("A × B"): o resumo mostra a anterior, mas avisa. */
        val newerUnmatched: String? = null
    )

    fun state(j: JSONObject?, battleKey: String?, myNick: String): State? {
        if (j == null) return null
        val id = battleKey?.takeIf { j.has(it) } ?: j.keys().asSequence().filter { !it.contains('#') }.maxWithOrNull(compareBy({ j.getJSONObject(it).has("mine") }, { j.getJSONObject(it).optLong("at") })) ?: return null
        val b = j.optJSONObject(id) ?: return null
        val aggs = b.optJSONObject("agg")
        val last = aggs?.keys()?.asSequence()?.mapNotNull { it.toIntOrNull() }?.maxOrNull()
        val la = last?.let { aggs.getJSONObject(it.toString()) }
        val prev = last?.let { aggs.optJSONObject((it - 1).toString()) }
        var ca: Int? = null; var cb: Int? = null; var src: String? = null
        if (la != null && prev != null) { ca = la.optInt("a") - prev.optInt("a"); cb = la.optInt("b") - prev.optInt("b"); src = "diferença do placar oficial entre as jornadas" }
        else if (last != null) {
            val cr = b.optJSONObject("rows")?.optJSONObject(last.toString())
            if (cr != null && cr.length() > 0) {
                var sa = 0; var sb = 0
                for (k in cr.keys()) { val o = cr.getJSONObject(k); if (k.startsWith("A|")) sa += o.optInt("p") else sb += o.optInt("p") }
                ca = sa; cb = sb; src = "soma das linhas lidas (podem estar incompletas)"
            }
        }
        val mine = b.optString("mine").takeIf { it == "A" || it == "B" } ?: mySide(myNick, b.optString("A"), b.optString("B"))?.let { if (it == 'L') "A" else "B" }   // sem lado gravado: acha pelo nome (leandrozzy/uzMitaofc/Ajustes)
        var myRow: Row? = null
        if (last != null && mine != null) {
            val cr = b.optJSONObject("rows")?.optJSONObject(last.toString())
            if (cr != null) for (k in cr.keys()) if (k.startsWith(mine + "|") && (Txt.key(cr.getJSONObject(k).optString("name")) == Txt.key(myNick) || Txt.sim(Txt.key(cr.getJSONObject(k).optString("name")), Txt.key(myNick)) >= 0.85)) {
                val o = cr.getJSONObject(k); myRow = Row(mine[0], o.optString("name"), o.optInt("g"), o.optInt("p"))
            }
        }
        val latestId = j.keys().asSequence().filter { !it.contains('#') }.maxByOrNull { j.getJSONObject(it).optLong("at") }
        val newer = latestId?.takeIf { it != id }?.let { j.getJSONObject(it) }?.takeIf { o -> o.optLong("at") > b.optLong("at") && mySide(myNick, o.optString("A"), o.optString("B")) == null && o.optString("mine").isBlank() }?.let { o -> o.optString("A") + " × " + o.optString("B") }
        return State(b.optString("A"), b.optString("B"), mine, b.optInt("round", 0).takeIf { it > 0 }, la?.optInt("a"), la?.optInt("b"), last, la?.optLong("at") ?: 0L, ca, cb, src, myRow, false, newer)
    }

    /**
     * "Empate basta" / "precisa vencer" / "depende": SÓ com os pontos que ainda podem ser feitos por cada lado (conhecidos) e o agregado oficial.
     * Sem esses dados devolve null (o app mostra só o placar real; não inventa regra de pontuação).
     */
    fun outlook(myAgg: Int, oppAgg: Int, myRemainingMax: Int?, oppRemainingMax: Int?, myDrawPts: Int?): String? {
        if (myRemainingMax == null || oppRemainingMax == null) return null
        if (myAgg > oppAgg + oppRemainingMax) return "Garantido: o adversário não alcança mais"
        if (myAgg + myRemainingMax < oppAgg) return "Perdido: nem somando tudo o que falta"
        if (myDrawPts != null && myAgg + myDrawPts > oppAgg + oppRemainingMax) return "empate basta"
        if (myAgg + myRemainingMax > oppAgg) return if (myAgg <= oppAgg) "precisa vencer" else "depende dos outros jogos"
        return "depende dos outros jogos"
    }
}

/**
 * Cenários do MEU jogo na Batalha. Só afirma com dados CONFIRMADOS: placar oficial, regra de pontuação (vitória/empate/derrota) e o máximo de pontos
 * que ainda podem somar os OUTROS jogos de cada lado (null = não lido). Sem isso: "Dados insuficientes" + lista exata do que falta.
 * Não troca tática nenhuma; é só leitura da situação.
 */
object BattleScenario {
    class Rule(val win: Int, val draw: Int, val loss: Int)
    class Scenario(val result: String, val myFinal: Int, val oppFinal: Int, val verdict: String)
    class Outcome(val insufficient: Boolean, val missing: List<String>, val scenarios: List<Scenario>, val headline: String, val conditions: List<String>)

    /**
     * myAgg/oppAgg = placar oficial; [rule] = pontos do MEU jogo (do meu lado) e do adversário no jogo = inverso;
     * myOthersMax/oppOthersMax = pontos máximos ainda possíveis dos demais jogos (meu time / adversário).
     */
    fun analyze(myAgg: Int?, oppAgg: Int?, rule: Rule?, myPending: Int?, myOthersMax: Int?, oppOthersMax: Int?): Outcome {
        val miss = ArrayList<String>()
        if (myAgg == null || oppAgg == null) miss.add("placar oficial da batalha")
        if (rule == null) miss.add("regra de pontuação confirmada")
        if (myPending == null) miss.add("meu jogo pendente")
        if (myOthersMax == null || oppOthersMax == null) miss.add("jogos pendentes dos demais")
        if (miss.isNotEmpty() || myAgg == null || oppAgg == null || rule == null || myOthersMax == null || oppOthersMax == null)
            return Outcome(true, miss, emptyList(), "Dados insuficientes", emptyList())
        fun gain(r: String) = when (r) { "V" -> rule.win to rule.loss; "E" -> rule.draw to rule.draw; else -> rule.loss to rule.win }
        val sc = ArrayList<Scenario>()
        val conds = ArrayList<String>()
        val verdicts = HashMap<String, String>()
        for (r in listOf("V", "E", "D")) {
            val (g, o) = gain(r)
            val mf = myAgg + g; val of = oppAgg + o
            val v = when {
                mf > of + oppOthersMax -> "garantido"                      // ganha mesmo que os demais joguem contra
                mf + myOthersMax < of -> "impossível"                        // perde mesmo que os demais ajudem
                mf + myOthersMax == of -> "empata no máximo"
                else -> "depende dos demais"
            }
            verdicts[r] = v
            sc.add(Scenario(r, mf, of, v))
            if (v == "depende dos demais") conds.add("${when (r) { "V" -> "Vitória"; "E" -> "Empate"; else -> "Derrota" }}: precisa de pelo menos ${maxOf(0, of - mf + 1)} ponto(s) dos demais jogos do meu time e o adversário não pode somar mais de ${maxOf(0, mf + myOthersMax - of).coerceAtMost(oppOthersMax)} nos dele")
        }
        val head = when {
            verdicts["E"] == "garantido" -> "Empate basta"
            verdicts["V"] == "garantido" && verdicts["E"] != "garantido" -> "Precisa vencer"
            verdicts["V"] == "impossível" -> "Perdido: nem vencendo"
            else -> "Depende de resultados de terceiros"
        }
        return Outcome(false, emptyList(), sc, head, conds)
    }
}

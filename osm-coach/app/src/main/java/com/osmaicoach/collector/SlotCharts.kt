package com.osmaicoach.collector

import org.json.JSONObject

/**
 * Dados da aba "Gráficos" de cada slot. Só o que foi LIDO: sem leitura = lacuna ("sem leitura"), nunca zero;
 * Batalha, Liga, Copa e edições anteriores não se misturam; comparação de táticas só com humano confirmado e configuração aplicada INTEIRA confirmada.
 */
object SlotCharts {
    const val MIN_TOTAL = 6
    const val MIN_EACH = 3

    class Game(
        val key: String, val round: Int?, val rival: String?, val mode: String, val home: Boolean?, val human: Boolean?, val result: String?,
        val gf: Int?, val ga: Int?, val shotsFor: Int?, val shotsAgainst: Int?, val config: String?, val applied: Boolean,
        val rivalStyle: String?, val rivalFormation: String?, val bucket: String, val archived: Boolean,
        /** formação • estilo da tática registrada (jogada, se confirmada; senão a sugerida) */
        val tactic: String? = null, val slot: Int = 0,
        /** ID estável da partida no Calendário (`MatchEntity.mkey`); null = jogo sem vínculo com o Calendário (só tlog): não abre Resultados. */
        val matchKey: String? = null
    ) {
        val points: Int? get() = when (result) { "V" -> 3; "E" -> 1; "D" -> 0; else -> null }
        val hasStats: Boolean get() = shotsFor != null && shotsAgainst != null
    }

    class Filter(
        val archived: Boolean = false, val mode: String? = null, val home: Boolean? = null, val humanOnly: Boolean = false,
        val bucket: String? = null, val rivalFormation: String? = null, val rivalStyle: String? = null,
        /** nome da competição/edição (só rótulo: os jogos mostrados são sempre os da edição atual do slot) */
        val comp: String? = null
    ) {
        fun active(): List<String> = listOfNotNull(if (archived) "edições anteriores" else "edição atual" + (comp?.let { " ($it)" } ?: ""), mode, home?.let { if (it) "casa" else "fora" }, if (humanOnly) "humanos" else null, bucket, rivalFormation?.let { "rival $it" }, rivalStyle?.let { "estilo $it" })
        companion object {
            /** Filtro vindo da bolha: só o que foi confirmado no confronto (nada é preenchido no chute). */
            fun fromJson(s: String?): Filter? {
                val j = s?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
                fun str(k: String) = if (j.has(k) && !j.isNull(k)) j.optString(k).takeIf { it.isNotBlank() } else null
                return Filter(mode = str("mode"), home = if (j.has("home") && !j.isNull("home")) j.optBoolean("home") else null,
                    humanOnly = j.optString("mode") == "Batalha" || (j.has("human") && !j.isNull("human") && j.optBoolean("human")), bucket = str("bucket"),
                    rivalFormation = str("rivalFormation"), rivalStyle = str("rivalStyle"), comp = str("comp"))
            }
        }
    }

    fun apply(all: List<Game>, f: Filter): List<Game> = all.filter { g ->
        g.archived == f.archived && (f.mode == null || g.mode == f.mode) && (f.home == null || g.home == f.home) && (!f.humanOnly || g.human == true) &&
            (f.bucket == null || g.bucket == f.bucket) && (f.rivalFormation == null || g.rivalFormation == f.rivalFormation) && (f.rivalStyle == null || g.rivalStyle == f.rivalStyle)
    }

    /** Sliders em faixas de 5 (o OCR varia ±1); formação com letra, estilo e TODOS os campos entram: configurações completas diferentes não se agrupam. */
    fun configKey(j: JSONObject): String {
        fun q(k: String) = (Math.round(j.optInt(k, -1) / 5.0) * 5).toInt()
        return listOf(j.optString("formation"), Osm.style(j.optString("playStyle")) ?: j.optString("playStyle"), "P${q("pressure")}", "M${q("mentality")}", "T${q("tempo")}",
            j.optString("marking"), j.optString("offside"), j.optString("tackle"), j.optString("advAttack"), j.optString("advMid"), j.optString("advDef")).joinToString(" • ")
    }

    /** Chave AUSENTE ou JSON null = sem leitura (null); 0 lido de verdade continua 0. (`optInt` devolveria 0 para null.) */
    fun intOrNull(j: JSONObject?, key: String): Int? = if (j == null || !j.has(key) || j.isNull(key)) null else j.optInt(key)

    class RawLog(val kind: String, val json: JSONObject, val archived: Boolean)

    /** Monta os jogos: partidas do Calendário/Resultados (edição atual) + tlogs; tlog arquivado só entra em "edições anteriores". */
    fun build(slotMode: String, matches: List<MatchEntity>, logs0: List<RawLog>, slot: Int = 0, eid: String? = null): List<Game> {
        // log de OUTRA edição (eid gravado diferente da atual) nunca vincula a partida atual: vira "edição anterior"
        val logs = logs0.map { l -> val le = l.json.optString("eid"); if (!l.archived && eid != null && le.isNotBlank() && le != eid) RawLog(l.kind, l.json, true) else l }
        val out = ArrayList<Game>()
        val usedLogs = HashSet<RawLog>()
        fun sameRival(a: String?, b: String?) = a != null && b != null && Txt.sim(Txt.key(a), Txt.key(b)) >= 0.8
        fun game(key: String, round: Int?, rival: String?, mode: String, home: Boolean?, res: String?, gf: Int?, ga: Int?, log: JSONObject?, archived: Boolean, matchKey: String? = null, linkOk: Boolean = true): Game {
            val applied = log != null && linkOk && PlayedTactic.fullyConfirmed(log)
            val diff = log?.takeIf { it.has("myStrength") && !it.isNull("myStrength") && it.has("rivalStrength") && !it.isNull("rivalStrength") }?.let { it.optInt("myStrength") - it.optInt("rivalStrength") }
            return Game(key, round, rival, mode, home ?: log?.takeIf { it.has("home") && !it.isNull("home") }?.optBoolean("home"), log?.takeIf { it.has("human") && !it.isNull("human") }?.optBoolean("human"), res, gf, ga,
                intOrNull(log, "myShots"), intOrNull(log, "oppShots"),
                if (applied) configKey(log!!) else null, applied,
                log?.optString("rivalStyleRead")?.let { Osm.style(it) }, log?.optString("rivalFormationRead")?.takeIf { it.isNotBlank() }?.let { Formations.canonical(it) ?: it },
                EngineLab.diffBucket(diff), archived,
                log?.let { l -> l.optString("formation").takeIf { it.isNotBlank() }?.let { f -> f + " • " + (Osm.style(l.optString("playStyle")) ?: l.optString("playStyle")) } }, slot, matchKey)
        }
        for (m in matches) {
            val cup = Fixtures.isCup(m)
            val mode = if (cup) "Copa" else if (slotMode == "Batalha") "Batalha" else "Liga"
            // vínculo estrito (slot da lista + tipo + rodada + rival): log antigo ambíguo (Liga e Copa na mesma rodada/rival) NÃO vincula
            val log = logs.firstOrNull { !it.archived && it !in usedLogs && MatchIdentity.link(it.json, m, matches, slotMode) == MatchIdentity.Link.CONFIRMED }
            log?.let { usedLogs.add(it) }
            out.add(game("m|${m.mkey}", m.round, m.opponent, mode, m.home, m.result?.takeIf { it in listOf("V", "E", "D") }, m.scoreMine, m.scoreOpp, log?.json, false, m.mkey))
        }
        // tlog sem partida no Calendário (atual) e tlogs arquivados
        val seenLeft = HashSet<String>()
        for (l in logs) {
            if (l in usedLogs) continue
            val j = l.json
            if (!l.archived) {
                // UM jogo = UMA linha: log sobrando da mesma partida (rodada+rival) que já tem placar no Calendário, ou repetido, fica só consultável (sem 2ª vitória)
                val mt = j.optString("mtype")
                val cands = MatchIdentity.candidates(j, matches).filter { mt.isBlank() || MatchIdentity.typeOfMatch(it, slotMode) == mt }
                val k = j.optString("mtype") + "|" + j.optInt("round", -1) + "|" + Txt.key(j.optString("rival"))
                val dup = cands.any { it.result != null || it.scoreMine != null } || (j.optInt("round", -1) > 0 && !seenLeft.add(k))
                if (dup) {
                    // fica CONSULTÁVEL (linha própria), mas sem resultado nem tática comparável: não duplica o placar da partida nem entra em "aplicada"
                    out.add(game("t|${l.kind}", j.optInt("round", -1).takeIf { it > 0 }, j.optString("rival").takeIf { it != NI && it.isNotBlank() }, j.optString("mtype").ifBlank { "Sem marca" }, null, null, null, null, null, false, linkOk = false))
                    continue
                }
            }
            val res = j.optString("result").takeIf { it in listOf("V", "E", "D") }
            val mode = j.optString("mtype").takeIf { it.isNotBlank() } ?: if (j.has("battle") && !j.isNull("battle")) (if (j.optBoolean("battle")) "Batalha" else "Liga") else "Sem marca"
            val amb = !l.archived && j.optString("mtype").isBlank() && matches.any { MatchIdentity.link(j, it, matches, slotMode) == MatchIdentity.Link.AMBIGUOUS }
            out.add(game("t|${l.kind}", j.optInt("round", -1).takeIf { it > 0 }, j.optString("rival").takeIf { it != NI && it.isNotBlank() }, mode, null, res, null, null, j, l.archived, linkOk = !amb))
        }
        return out
    }

    // ------------------------------------------------------------------ gráfico 1
    class PlanRow(val label: String, val n: Int, val w: Int, val e: Int, val d: Int, val games: List<Game>) { val ppg get() = if (n == 0) 0.0 else (3.0 * w + e) / n }
    class PlanChart(val rows: List<PlanRow>, val comparable: Boolean, val best: PlanRow?, val note: String)

    fun plans(g: List<Game>): PlanChart {
        val elig = g.filter { it.human == true && it.applied && it.config != null && it.result != null }
        val rows = elig.groupBy { it.config!! }.map { (k, l) -> PlanRow(k, l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, l) }.sortedByDescending { it.n }
        val top = rows.take(2)
        val ok = rows.size >= 2 && elig.size >= MIN_TOTAL && top.all { it.n >= MIN_EACH }
        return PlanChart(rows, ok, if (ok) rows.filter { it.n >= MIN_EACH }.maxByOrNull { it.ppg } else null,
            if (rows.isEmpty()) "Sem jogos comparáveis: precisa de rival humano confirmado e da configuração aplicada inteira confirmada." else if (ok) "Compare com cautela: rivais e forças diferentes." else "Poucos jogos para comparar (mínimo $MIN_TOTAL no total e $MIN_EACH por configuração): sem vencedor.")
    }

    // ------------------------------------------------------------------ gráfico 3
    class RoundPoint(val round: Int, val points: Int?, val goalDiff: Int?, val game: Game)
    fun rounds(g: List<Game>): List<RoundPoint> = g.filter { it.round != null && it.result != null }.sortedBy { it.round }.map { RoundPoint(it.round!!, it.points, if (it.gf != null && it.ga != null) it.gf - it.ga else null, it) }

    // ------------------------------------------------------------------ gráfico 4
    class StyleRow(val style: String, val n: Int, val w: Int, val e: Int, val d: Int, val games: List<Game>) { val ppg get() = if (n == 0) 0.0 else (3.0 * w + e) / n }
    class StyleChart(val rows: List<StyleRow>, val unknown: Int)
    fun styles(g: List<Game>): StyleChart {
        val withRes = g.filter { it.result != null }
        val rows = withRes.filter { it.rivalStyle != null }.groupBy { it.rivalStyle!! }.map { (k, l) -> StyleRow(k, l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, l) }.sortedByDescending { it.n }
        return StyleChart(rows, withRes.count { it.rivalStyle == null })
    }

    // ------------------------------------------------------------------ gráfico 5
    class Coverage(val total: Int, val withScore: Int, val withStats: Int, val withApplied: Int, val humanConfirmed: Int, val inComparison: Int, val reasons: List<String>)
    fun coverage(g: List<Game>): Coverage {
        val played = g.filter { it.result != null }
        val comp = played.count { it.human == true && it.applied }
        val reasons = ArrayList<String>()
        val noHuman = played.count { it.human != true }; if (noHuman > 0) reasons.add("$noHuman sem rival humano confirmado (bot ou não identificado)")
        val noApplied = played.count { it.human == true && !it.applied }; if (noApplied > 0) reasons.add("$noApplied sem a configuração aplicada inteira confirmada (a tática montada não foi lida neste jogo)")
        return Coverage(played.size, played.count { it.gf != null && it.ga != null }, played.count { it.hasStats }, played.count { it.applied }, played.count { it.human == true }, comp, reasons)
    }

    suspend fun load(repo: Repo, slot: Int): Pair<String, List<Game>> {
        val f = repo.fieldMap(slot)
        val logs = repo.dao.tacticLogs(slot).mapNotNull { p -> runCatching { RawLog(p.kind, JSONObject(p.json), p.kind.startsWith("tlog_X")) }.getOrNull() }
        val slotMode = if (f[K.COMP_TYPE]?.value == "Batalha") "Batalha" else "Liga"
        return Pair(slotMode, build(slotMode, repo.dao.matchesOf(slot), logs, slot, SeasonGate.peekEdition(repo, slot)))
    }
}


/** Leitura "BI" automática: KPIs, evolução, o que funciona, casa/fora, humano/bot, estilo do rival e achados em texto. Sem filtros: o app escolhe. */
object SlotBi {
    class Kpi(val n: Int, val w: Int, val e: Int, val d: Int, val gf: Int, val ga: Int, val goalGames: Int) {
        val pts get() = 3 * w + e
        val ppg get() = if (n == 0) 0.0 else pts.toDouble() / n
        val rate get() = if (n == 0) 0 else Math.round(100.0 * pts / (3 * n)).toInt()
    }
    fun kpi(g: List<SlotCharts.Game>): Kpi {
        val p = g.filter { it.result != null }
        val sc = p.filter { it.gf != null && it.ga != null }
        return Kpi(p.size, p.count { it.result == "V" }, p.count { it.result == "E" }, p.count { it.result == "D" }, sc.sumOf { it.gf!! }, sc.sumOf { it.ga!! }, sc.size)
    }

    /** "3 vitórias seguidas" / "2 sem vencer" / null */
    fun streak(g: List<SlotCharts.Game>): String? {
        val l = g.filter { it.result != null && it.round != null }.sortedBy { it.round }.map { it.result!! }
        if (l.isEmpty()) return null
        val last = l.last(); var n = 0
        for (r in l.reversed()) if (r == last) n++ else break
        return when (last) { "V" -> "$n vitória(s) seguida(s)"; "D" -> "$n derrota(s) seguida(s)"; else -> "$n empate(s) seguido(s)" }
    }

    /** Pontos acumulados e aproveitamento móvel (últimos 5) por rodada, ordem do calendário. */
    class Evo(val rounds: List<Int>, val cumulative: List<Int>, val rolling: List<Int>, val results: List<String>, val games: List<SlotCharts.Game> = emptyList())
    fun evolution(g: List<SlotCharts.Game>): Evo {
        val l = g.filter { it.result != null && it.round != null }.sortedBy { it.round }
        var acc = 0
        val cum = l.map { acc += it.points ?: 0; acc }
        val roll = l.indices.map { i -> val w = l.subList(maxOf(0, i - 4), i + 1); Math.round(100.0 * w.sumOf { it.points ?: 0 } / (3 * w.size)).toInt() }
        return Evo(l.map { it.round!! }, cum, roll, l.map { it.result!! }, l)
    }

    class Row(val label: String, val n: Int, val w: Int, val e: Int, val d: Int, val confirmed: Boolean) {
        val ppg get() = if (n == 0) 0.0 else (3.0 * w + e) / n
        /** funcionando / atenção / neutro / poucos jogos */
        val verdict get() = when { n < 3 -> "poucos jogos"; ppg >= 2.0 -> "funcionando"; ppg <= 1.0 -> "atenção"; else -> "neutro" }
    }
    private fun rows(groups: Map<String, List<SlotCharts.Game>>, confirmed: Boolean) = groups.map { (k, l) -> Row(k, l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, confirmed) }.sortedByDescending { it.n }

    /** Tática jogada CONFIRMADA (inteira) × tática só SUGERIDA (aplicação não confirmada): nunca misturadas. */
    fun tactics(g: List<SlotCharts.Game>): Pair<List<Row>, List<Row>> {
        val p = g.filter { it.result != null && it.tactic != null }
        return Pair(rows(p.filter { it.applied }.groupBy { it.tactic!! }, true), rows(p.filter { !it.applied }.groupBy { it.tactic!! }, false))
    }
    /** Desempenho de cada tática (formação • estilo) separado por rival HUMANO × CPU; `conf` = jogos com a tática jogada confirmada. Rival não identificado fica fora. */
    class OppRow(val tactic: String, val human: Boolean, val n: Int, val w: Int, val e: Int, val d: Int, val conf: Int) {
        val ppg get() = if (n == 0) 0.0 else (3.0 * w + e) / n
    }
    fun tacticsByOpponent(g: List<SlotCharts.Game>): List<OppRow> {
        val p = g.filter { it.result != null && it.tactic != null && it.human != null }
        return p.groupBy { Pair(it.tactic!!, it.human == true) }.map { (k, l) ->
            OppRow(k.first, k.second, l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, l.count { it.applied })
        }.sortedWith(compareByDescending<OppRow> { it.human }.thenByDescending { it.n })
    }
    fun homeAway(g: List<SlotCharts.Game>): List<Row> {
        val p = g.filter { it.result != null && it.home != null }
        return rows(p.groupBy { if (it.home == true) "Em casa" else "Fora" }, true)
    }
    fun humanBot(g: List<SlotCharts.Game>): List<Row> {
        val p = g.filter { it.result != null && it.human != null }
        return rows(p.groupBy { if (it.human == true) "Contra humano" else "Contra CPU" }, true)
    }
    fun rivalStyles(g: List<SlotCharts.Game>): List<Row> = SlotCharts.styles(g).rows.map { Row(it.style, it.n, it.w, it.e, it.d, true) }
    fun bySlot(g: List<SlotCharts.Game>): List<Row> = rows(g.filter { it.result != null && it.slot > 0 }.groupBy { "Slot ${it.slot}" }, true).sortedBy { it.label }

    class Insight(val kind: String, val text: String)
    private fun f1(d: Double) = "%.1f".format(d).replace('.', ',')

    fun insights(g: List<SlotCharts.Game>): List<Insight> {
        val out = ArrayList<Insight>()
        val k = kpi(g)
        if (k.n == 0) return out
        val (conf, sug) = tactics(g)
        conf.filter { it.n >= 3 }.maxByOrNull { it.ppg }?.let { if (it.ppg >= 1.5) out.add(Insight("good", "Funcionando: ${it.label} — ${f1(it.ppg)} pts/jogo em ${it.n} jogos (tática jogada confirmada).")) }
        conf.filter { it.n >= 3 }.minByOrNull { it.ppg }?.let { if (it.ppg <= 1.0) out.add(Insight("warn", "Atenção: ${it.label} — só ${f1(it.ppg)} pts/jogo em ${it.n} jogos.")) }
        if (conf.isEmpty() && sug.isNotEmpty()) out.add(Insight("info", "Nenhuma tática jogada foi confirmada ainda: os números por tática abaixo são da SUGERIDA pelo app (abra a tela Tática do OSM antes dos jogos para eu confirmar)."))
        val ha = homeAway(g); val home = ha.firstOrNull { it.label == "Em casa" }; val away = ha.firstOrNull { it.label == "Fora" }
        if (home != null && away != null && home.n >= 3 && away.n >= 3 && Math.abs(home.ppg - away.ppg) >= 1.0)
            out.add(Insight("warn", if (home.ppg > away.ppg) "Fora de casa rende bem menos: ${f1(away.ppg)} pts/jogo contra ${f1(home.ppg)} em casa." else "Fora de casa rende mais que em casa: ${f1(away.ppg)} contra ${f1(home.ppg)}."))
        rivalStyles(g).filter { it.n >= 3 && it.ppg <= 1.0 }.minByOrNull { it.ppg }?.let { out.add(Insight("warn", "Contra rival de estilo ${it.label}: ${f1(it.ppg)} pts/jogo em ${it.n} jogos.")) }
        val l = g.filter { it.result != null && it.round != null }.sortedBy { it.round }
        if (l.size >= 8) {
            val last = l.takeLast(5); val before = l.dropLast(5).takeLast(5)
            val a = last.sumOf { it.points ?: 0 } / 5.0; val b = before.sumOf { it.points ?: 0 } / before.size.toDouble()
            if (Math.abs(a - b) >= 0.8) out.add(Insight(if (a > b) "good" else "warn", "Momento: últimos 5 jogos ${f1(a)} pts/jogo (antes ${f1(b)})."))
        }
        val unconf = g.count { it.result != null && !it.applied }
        if (unconf > 0 && conf.isNotEmpty()) out.add(Insight("info", "$unconf jogo(s) sem tática jogada confirmada ficam fora do ranking de táticas confirmadas (continuam no placar)."))
        return out
    }

    /** Distribuição V/E/D (só jogos com resultado lido). */
    fun distribution(g: List<SlotCharts.Game>): Triple<Int, Int, Int> { val k = kpi(g); return Triple(k.w, k.e, k.d) }

    /** Gols por rodada e saldo acumulado: SÓ jogos com placar lido (sem placar = fora, nunca zero). */
    class GoalsRound(val round: Int, val gf: Int, val ga: Int)
    fun goalsByRound(g: List<SlotCharts.Game>): List<GoalsRound> =
        g.filter { it.result != null && it.round != null && it.gf != null && it.ga != null }.sortedBy { it.round }.map { GoalsRound(it.round!!, it.gf!!, it.ga!!) }
    fun cumulativeGoalDiff(l: List<GoalsRound>): List<Int> { var a = 0; return l.map { a += it.gf - it.ga; a } }

    /** Jogos marcando / sem sofrer gol, sobre os jogos COM placar lido. */
    class GoalRates(val n: Int, val scored: Int, val cleanSheets: Int, val avgFor: Double, val avgAgainst: Double)
    fun goalRates(g: List<SlotCharts.Game>): GoalRates? {
        val p = g.filter { it.result != null && it.gf != null && it.ga != null }
        if (p.isEmpty()) return null
        return GoalRates(p.size, p.count { it.gf!! > 0 }, p.count { it.ga!! == 0 }, p.sumOf { it.gf!! }.toDouble() / p.size, p.sumOf { it.ga!! }.toDouble() / p.size)
    }

    /** Média de remates a favor/contra e gols por remate, SÓ nos jogos com os dois lados lidos. */
    class ShotAvg(val n: Int, val forAvg: Double, val againstAvg: Double, val goalsPerShot: Double?)
    fun shotAverages(g: List<SlotCharts.Game>): ShotAvg? {
        val p = g.filter { it.result != null && it.shotsFor != null && it.shotsAgainst != null }
        if (p.isEmpty()) return null
        val sf = p.sumOf { it.shotsFor!! }
        val gl = p.filter { it.gf != null }
        val gps = if (gl.isNotEmpty() && gl.sumOf { it.shotsFor!! } > 0) gl.sumOf { it.gf!! }.toDouble() / gl.sumOf { it.shotsFor!! } else null
        return ShotAvg(p.size, sf.toDouble() / p.size, p.sumOf { it.shotsAgainst!! }.toDouble() / p.size, gps)
    }

    /** Pts/jogo por força relativa do rival (favorito/parelho/azarão) e por formação do rival lida; jogos sem leitura ficam de fora. */
    fun byStrength(g: List<SlotCharts.Game>): List<Row> =
        rows(g.filter { it.result != null && it.bucket.isNotBlank() }.groupBy { it.bucket }, true)
    fun byRivalFormation(g: List<SlotCharts.Game>): List<Row> =
        rows(g.filter { it.result != null && !it.rivalFormation.isNullOrBlank() }.groupBy { it.rivalFormation!! }, true)
    /** Pts/jogo por formação MINHA (jogada confirmada × só sugerida não se misturam: aqui só confirmada). */
    fun byMyFormation(g: List<SlotCharts.Game>): List<Row> =
        rows(g.filter { it.result != null && it.applied && it.tactic != null }.groupBy { it.tactic!!.substringBefore(" • ") }, true)

    fun mainMode(g: List<SlotCharts.Game>): String? = g.filter { it.result != null }.groupBy { it.mode }.maxByOrNull { it.value.size }?.key
}


/** Finalizações de UM jogo para o gráfico: o placar é informação à parte; barra só com valores REALMENTE lidos (nulo ≠ zero). */
object ShotsView {
    class View(val scoreText: String, val forVal: Int?, val againstVal: Int?, val forFrac: Float?, val againstFrac: Float?, val missingLabel: String?)

    /** Escala = maior finalização LIDA de todos os jogos mostrados (gols nunca entram). */
    fun scale(games: List<SlotCharts.Game>): Int = (games.flatMap { listOfNotNull(it.shotsFor, it.shotsAgainst) }.maxOrNull() ?: 1).coerceAtLeast(1)

    fun of(g: SlotCharts.Game, max: Int): View {
        val score = if (g.gf != null && g.ga != null) "${g.gf}–${g.ga}" else "placar sem leitura"
        fun frac(v: Int?) = v?.let { it.toFloat() / max.coerceAtLeast(1) }?.coerceIn(0f, 1f)
        val missing = when {
            g.shotsFor == null && g.shotsAgainst == null -> "Finalizações sem leitura"
            g.shotsFor == null -> "Finalizações a favor sem leitura"
            g.shotsAgainst == null -> "Finalizações contra sem leitura"
            else -> null
        }
        return View(score, g.shotsFor, g.shotsAgainst, frac(g.shotsFor), frac(g.shotsAgainst), missing)
    }
}

/** Passa do gráfico para a partida EXATA em Resultados: slot + ID do Calendário. Sem vínculo confiável não navega (nunca uma partida aproximada). */
object ResultLink {
    class Target(val slot: Int, val matchKey: String)

    /** Resultados só tem linha própria para jogos de LIGA (mkey "L…"); Copa/Batalha não têm linha: não abrem (evita cair na rodada da Liga). */
    fun target(g: SlotCharts.Game): Target? {
        val k = g.matchKey ?: return null
        if (g.slot !in 1..4 || !k.startsWith("L")) return null
        return Target(g.slot, k)
    }
}

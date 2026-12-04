package com.osmaicoach.collector

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/**
 * Cenários da PRÓXIMA rodada (ajuda do usuário, 04/12): a tabela lida na Classificação + os confrontos da rodada seguinte lidos em Resultados (jogos sem placar).
 * Só faixa CONFIRMADA por aritmética (melhor e pior posição possíveis; empate de pontos conta contra, desempate desconhecido). Clube sem confronto lido = pode ganhar 0 a 3.
 */
object NextRound {
    class Range(val best: Int, val worst: Int)
    class Scen(val win: Range, val draw: Range, val loss: Range, val known: Int, val clubs: Int)

    fun scenarios(rows: List<League.Row>, me: League.Row, pending: List<Pair<String, String>>, rival: String?): Scen? {
        val mp = me.pts ?: return null
        if (rows.any { it.pts == null }) return null
        val pairs = pending.mapNotNull { (h, a) -> val rh = League.find(rows, h); val ra = League.find(rows, a); if (rh != null && ra != null && rh !== ra) Pair(rh, ra) else null }
        val mine = pairs.firstOrNull { it.first === me || it.second === me }
        val opp: League.Row? = mine?.let { if (it.first === me) it.second else it.first } ?: League.find(rows, rival)?.takeIf { it !== me }
        val others = pairs.filter { it !== mine && it.first !== me && it.second !== me }
        val covered = HashSet<League.Row>().apply { others.forEach { add(it.first); add(it.second) }; opp?.let { add(it) } }
        val free = rows.filter { it !== me && it !in covered }
        fun range(myGain: Int): Range {
            val m = mp + myGain
            fun strict(r: League.Row, g: Int) = if ((r.pts ?: 0) + g > m) 1 else 0
            fun tie(r: League.Row, g: Int) = if ((r.pts ?: 0) + g >= m) 1 else 0
            var best = 0; var worst = 0
            if (opp != null) { val g = when (myGain) { 3 -> 0; 1 -> 1; else -> 3 }; best += strict(opp, g); worst += tie(opp, g) }
            val outs = listOf(Pair(3, 0), Pair(1, 1), Pair(0, 3))
            for ((a, b) in others) {
                best += outs.minOf { (x, y) -> strict(a, x) + strict(b, y) }
                worst += outs.maxOf { (x, y) -> tie(a, x) + tie(b, y) }
            }
            for (r in free) { best += strict(r, 0); worst += tie(r, 3) }
            return Range(1 + best, 1 + worst)
        }
        return Scen(range(3), range(1), range(0), covered.size + 1, rows.size)
    }

    /** Dados da próxima rodada para a aba: a rodada é a seguinte à do seu clube na tabela lida (jogos + 1). */
    class View(val round: Int?, val pending: List<Pair<String, String>>, val scen: Scen?, val missing: Boolean, val partial: Boolean, val readAt: Long?)

    fun build(lfix: JSONObject?, lres: JSONObject?, comp: String?, v: Standings.View?, rival: String?, hasNext: Boolean): View? {
        val me = v?.me ?: return null
        val j = me.j ?: return null
        if (comp == null || !hasNext) return null
        val round = j + 1
        val played = LeagueResults.games(lres, comp)
        val pend = LeagueResults.pending(lfix, comp, round, played)
        if (pend.isEmpty()) return View(round, emptyList(), null, true, false, null)
        val at = lfix?.optJSONObject(comp)?.optJSONObject(round.toString())?.let { r -> r.keys().asSequence().maxOfOrNull { r.optJSONObject(it)?.optLong("at") ?: 0L } }
        val scen = scenarios(v.rows, me, pend, rival)
        return View(round, pend, scen, false, pend.size * 2 < v.rows.size, at)
    }
}

internal suspend fun loadNextRound(repo: Repo, slot: Int, matches: List<MatchEntity>): Pair<Standings.View?, NextRound.View?> {
    val v = loadStandings(repo, slot, matches)
    val f = repo.fieldMap(slot)
    if (f[K.COMP_TYPE]?.value == "Batalha") return Pair(v, null)
    val lfix = repo.dao.plan(slot, "lfix")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
    val lres = repo.dao.plan(slot, "lres2")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
    val hasNext = f[K.MATCH_AT]?.value?.toLongOrNull()?.let { it > System.currentTimeMillis() } == true
    val rival = f[K.RIVAL_TEAM]?.value?.takeIf { FieldMerge.known(it) }
    return Pair(v, NextRound.build(lfix, lres, LeagueResults.compKey(f), v, rival, hasNext))
}

/** Aba "Classificação" (logo depois do Calendário): tabela lida + próxima rodada + chaveamento da copa. Tudo do que o app LEU; nada é inventado. */
@Composable
internal fun SlotStandingsTab(slot: Int, d: SlotData) {
    val ctx = LocalContext.current
    val res = rememberLoaded<Pair<Standings.View?, NextRound.View?>?>(null, UiBus.version, "stnext$slot") { runCatching { loadNextRound(Repo(ctx), slot, d.matches) }.getOrNull() }
    val v = res?.first
    val next = res?.second
    StandingsCard(slot, d)
    if (v != null && !v.stale && System.currentTimeMillis() - v.readAt > 6 * 3600_000L)
        Text("🔄 Leia a Classificação de novo depois de cada jogo (OSM → Classificação, role a tabela inteira) para a posição e as contas ficarem em dia.", fontSize = 12.5.sp, color = C.MUTED, modifier = Modifier.padding(top = 8.dp))
    else if (v != null) Text("🔄 Depois de cada jogo, leia a Classificação de novo (OSM → Classificação, role até o fim).", fontSize = 12.5.sp, color = C.MUTED, modifier = Modifier.padding(top = 8.dp))
    if (v != null && next != null) NextRoundBlock(v, next)
    CupBracket(slot, d)
}

@Composable
private fun NextRoundBlock(v: Standings.View, n: NextRound.View) {
    DsSection("Próxima rodada", n.round?.let { "rodada $it" })
    if (n.missing) {
        Panel {
            Text("Falta ler a próxima rodada", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = C.WARN)
            Text("OSM → Resultados → toque na bolinha da rodada ${n.round} (\"Jornada ${n.round}\") e role a lista inteira. O app lê todos os confrontos e calcula o que pode acontecer com cada resultado do seu jogo.", fontSize = 13.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp))
        }
        return
    }
    val me = v.me
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(DS.RADIUS_CARD)).background(DS.SURFACE).border(1.dp, C.BORDER, RoundedCornerShape(DS.RADIUS_CARD)).padding(12.dp)) {
        for ((h, a) in n.pending) {
            val mineGame = me != null && (League.find(v.rows, h) === me || League.find(v.rows, a) === me)
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).then(if (mineGame) Modifier.clip(RoundedCornerShape(10.dp)).background(C.GOLD.copy(alpha = 0.14f)) else Modifier).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RivalShield(h, 22.dp); Spacer(Modifier.width(6.dp))
                Text(h, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (mineGame) FontWeight.ExtraBold else FontWeight.Normal)
                Text("×", color = C.MUTED, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
                Text(a, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, fontWeight = if (mineGame) FontWeight.ExtraBold else FontWeight.Normal)
                Spacer(Modifier.width(6.dp)); RivalShield(a, 22.dp)
            }
        }
        if (n.partial) Text("⚠ Só ${n.pending.size} confrontos lidos de ~${v.rows.size / 2}: role a lista de Resultados até o fim. Clubes sem confronto lido podem ganhar de 0 a 3 pontos nas contas abaixo.", fontSize = 12.sp, color = C.WARN, modifier = Modifier.padding(top = 6.dp))
        n.readAt?.let { Text("lido ${ago(it)}", fontSize = 11.5.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp)) }
    }
    val s = n.scen
    if (s != null && v.me != null) {
        Text("Se no próximo jogo você… (melhor e pior posição possíveis)", fontSize = 13.sp, color = C.MUTED, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((lab, r, col) in listOf(Triple("vencer", s.win, C.OK), Triple("empatar", s.draw, C.GOLD), Triple("perder", s.loss, C.BAD))) Column(
                Modifier.weight(1f).clip(RoundedCornerShape(DS.RADIUS_CARD)).background(DS.SURFACE).border(1.dp, col.copy(alpha = 0.5f), RoundedCornerShape(DS.RADIUS_CARD)).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(if (r.best == r.worst) "${r.best}º" else "${r.best}º–${r.worst}º", fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, color = col)
                Text(lab, fontSize = 12.sp, color = C.MUTED)
            }
        }
        Text("Conta feita com os pontos da Classificação lida + os outros jogos desta rodada (todos os resultados possíveis). Empate de pontos conta contra (desempate desconhecido). Não troco a tática por isso.", fontSize = 11.5.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Fase da copa (1 preliminar … 5 final) do cartão do calendário. */
internal fun cupPhaseOf(m: MatchEntity, inferred: Map<String, String>): Int? {
    val lab = Fixtures.stageLabel(m) ?: inferred[m.mkey]?.removePrefix("Copa • ")
    return lab?.let { LeagueResults.phaseOf(it) }
}

internal class CupSlot(val home: String?, val away: String?, val gh: Int?, val ga: Int?, val mine: Boolean)

/** Chaveamento da copa: o que o Calendário (meus jogos) e os Resultados (jogos de todos) mostram; fase sem leitura fica "a definir". */
internal fun cupBracket(matches: List<MatchEntity>, lres: JSONObject?, lfix: JSONObject?, comp: String?, myTeam: String?): Map<Int, List<CupSlot>> {
    val out = sortedMapOf<Int, MutableList<CupSlot>>()
    val inferred = Fixtures.inferStages(matches)
    val key = comp?.let { "copa|$it" }
    val played = key?.let { LeagueResults.games(lres, it) } ?: emptyList()
    for (g in played) out.getOrPut(g.round) { ArrayList() }.add(CupSlot(g.home, g.away, g.gh, g.ga, myTeam != null && (Txt.key(g.home) == Txt.key(myTeam) || Txt.key(g.away) == Txt.key(myTeam))))
    if (key != null) for (ph in 1..5) for ((h, a) in LeagueResults.pending(lfix, key, ph, played)) out.getOrPut(ph) { ArrayList() }.add(CupSlot(h, a, null, null, myTeam != null && (Txt.key(h) == Txt.key(myTeam) || Txt.key(a) == Txt.key(myTeam))))
    for (m in matches.filter { Fixtures.isCup(it) }) {
        val ph = cupPhaseOf(m, inferred) ?: continue
        val opp = Fixtures.opponent(m)
        val list = out.getOrPut(ph) { ArrayList() }
        // o meu jogo do calendário entra só se a leitura de Resultados ainda não trouxe esse confronto
        if (opp != null && list.any { it.mine && (Txt.key(it.home ?: "") == Txt.key(opp) || Txt.key(it.away ?: "") == Txt.key(opp)) }) continue
        val mineHome = m.home != false
        val me = myTeam ?: "Meu time"
        val gh = if (mineHome) m.scoreMine else m.scoreOpp; val ga = if (mineHome) m.scoreOpp else m.scoreMine
        list.add(CupSlot(if (mineHome) me else opp, if (mineHome) opp else me, gh.takeIf { m.result != null }, ga.takeIf { m.result != null }, true))
    }
    return out
}

@Composable
private fun CupBracket(slot: Int, d: SlotData) {
    val ctx = LocalContext.current
    val br = rememberLoaded<Map<Int, List<CupSlot>>>(emptyMap(), UiBus.version, "cup$slot") {
        runCatching {
            val repo = Repo(ctx); val f = repo.fieldMap(slot)
            val lres = repo.dao.plan(slot, "lres2")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            val lfix = repo.dao.plan(slot, "lfix")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            cupBracket(d.matches, lres, lfix, LeagueResults.compKey(f), f[K.TEAM]?.value?.takeIf { FieldMerge.known(it) } ?: f[K.HUB_TITLE]?.value)
        }.getOrDefault(emptyMap())
    }
    if (br.isEmpty()) return
    val names = mapOf(1 to "Fase preliminar", 2 to "Oitavos de final", 3 to "Quartos de final", 4 to "Meias finais", 5 to "Final")
    DsSection("Copa • chaveamento", "do Calendário e dos Resultados")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (ph in 1..5) {
            val games = br[ph]
            if (games == null && br.keys.none { it > ph }) continue   // fase futura ainda sem nenhum dado: só mostra até a mais adiantada lida (+ as vazias entre elas)
            Column(Modifier.width(206.dp).clip(RoundedCornerShape(DS.RADIUS_CARD)).background(DS.SURFACE).border(1.dp, if (ph == 5) C.GOLD.copy(alpha = 0.7f) else C.BORDER, RoundedCornerShape(DS.RADIUS_CARD)).padding(10.dp)) {
                Text((if (ph == 5) "🏆 " else "") + names.getValue(ph), fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp, color = if (ph == 5) C.GOLD else C.TEXT)
                Spacer(Modifier.height(6.dp))
                if (games == null) Text("a definir (ainda não lido)", fontSize = 12.sp, color = C.MUTED)
                else for (g in games) CupCard(g)
            }
        }
    }
}

@Composable
private fun CupCard(g: CupSlot) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(if (g.mine) C.GOLD.copy(alpha = 0.14f) else DS.ELEVATED).border(1.dp, if (g.mine) C.GOLD.copy(alpha = 0.6f) else C.BORDER, RoundedCornerShape(12.dp)).padding(8.dp)) {
        for ((name, sc) in listOf(Pair(g.home, g.gh), Pair(g.away, g.ga))) Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (name != null) RivalShield(name, 20.dp) else Spacer(Modifier.width(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(name ?: "a definir", Modifier.weight(1f), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (name == null) C.MUTED else C.TEXT, fontWeight = if (g.mine) FontWeight.Bold else FontWeight.Normal)
            Text(sc?.toString() ?: "–", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, color = if (sc == null) C.MUTED else C.TEXT)
        }
    }
}

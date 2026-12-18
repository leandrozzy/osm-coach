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
            val cur = me.rank ?: (1 + rows.count { it !== me && (it.pts ?: 0) > mp })
            // perder nunca melhora a posição e ganhar nunca piora a pior hipótese (desempates de pontos desconhecidos)
            val lo = if (myGain == 0) maxOf(1 + best, cur) else 1 + best
            val hi = if (myGain == 0) maxOf(1 + worst, lo) else if (myGain == 3) minOf(1 + worst, maxOf(cur, lo)) else maxOf(1 + worst, lo)
            return Range(lo, hi)
        }
        return Scen(range(3), range(1), range(0), covered.size + 1, rows.size)
    }

    /**
     * Dados da próxima rodada. O número da rodada é o do OSM (bolinha): a ÚLTIMA rodada com resultado (meu calendário + resultados lidos) + 1; as rodadas de copa
     * ocupam números da mesma sequência, então a próxima pode ser da COPA (e eu nem jogar: eliminado ou fora da fase). Liga: confrontos da "Jornada N" lida;
     * copa: confrontos sem placar da fase lida. Sem leitura = [missing].
     */
    class View(
        val round: Int?, val pending: List<Pair<String, String>>, val scen: Scen?, val missing: Boolean, val partial: Boolean, val readAt: Long?,
        val cupPhase: Int? = null, val iPlay: Boolean = true, val note: String? = null
    )

    fun lastRound(matches: List<MatchEntity>, games: List<LeagueResults.Stored>): Int? =
        listOfNotNull(matches.filter { it.result != null }.mapNotNull { it.round }.maxOrNull(), games.maxOfOrNull { it.round }).maxOrNull()

    fun build(lfix: JSONObject?, lres: JSONObject?, comp: String?, v: Standings.View?, rival: String?, hasNext: Boolean, matches: List<MatchEntity> = emptyList(), myTeam: String? = null, roundDone: Int? = null): View? {
        val me = v?.me ?: return null
        if (comp == null) return null
        val played = LeagueResults.games(lres, comp)
        // o Hub do OSM diz até que rodada já passou ("22/43"): rodada de copa em que eu não jogo não aparece no calendário nem na liga, mas já passou
        val last = listOfNotNull(lastRound(matches, played), roundDone).maxOrNull() ?: me.j ?: return null
        val next = last + 1
        val calNext = matches.firstOrNull { it.round == next }
        val calCup = calNext?.let { Fixtures.isCup(it) }
        fun at(key: String, r: Int): Long? = LeagueResults.unified(lfix, key)?.optJSONObject(r.toString())?.let { o -> o.keys().asSequence().maxOfOrNull { o.optJSONObject(it)?.optLong("at") ?: 0L } }
        // liga: "Jornada <próxima>" lida
        if (calCup != true) {
            val pend = LeagueResults.pending(lfix, comp, next, played)
            if (pend.isNotEmpty()) return View(next, pend, scenarios(v.rows, me, pend, rival), false, pend.size * 2 < v.rows.size, at(comp, next))
        }
        // copa: fase lida com confrontos a jogar (a do meu cartão do calendário, ou a mais baixa ainda por jogar)
        val cupKey = "copa|$comp"
        val cupPlayed = LeagueResults.games(lres, cupKey)
        val inferred = Fixtures.inferStages(matches)
        val wanted = calNext?.takeIf { calCup == true }?.let { cupPhaseOf(it, inferred) }
        val phase = wanted?.takeIf { LeagueResults.pending(lfix, cupKey, it, cupPlayed).isNotEmpty() }
            ?: (1..5).firstOrNull { LeagueResults.pending(lfix, cupKey, it, cupPlayed).isNotEmpty() }?.takeIf { calCup != false }
        if (phase != null) {
            val pend = LeagueResults.pending(lfix, cupKey, phase, cupPlayed)
            val mine = myTeam != null && pend.any { LeagueResults.sameClub(it.first, myTeam) || LeagueResults.sameClub(it.second, myTeam) }
            val out = Fixtures.cupOutRound(matches)
            val note = if (mine) "Você joga esta fase da copa." else if (out != null) "Você não joga esta fase: já foi eliminado da copa." else "Você não joga esta fase da copa."
            return View(next, pend, null, false, false, at(cupKey, phase), phase, mine, note)
        }
        val hint = if (calCup == true) "A rodada $next é da COPA${calNext?.let { cupPhaseOf(it, inferred) }?.let { " (" + ResultsIngest.phaseLabel(it) + ")" } ?: ""}."
        else if (calNext == null) "A rodada $next pode ser da liga ou da copa (se você não joga, o calendário não mostra)." else null
        return View(next, emptyList(), null, true, false, null, note = hint)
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
    val my = f[K.TEAM]?.value?.takeIf { FieldMerge.known(it) } ?: f[K.HUB_TITLE]?.value
    return Pair(v, NextRound.build(lfix, lres, LeagueResults.compKey(f), v, rival, hasNext, matches, my, f[K.ROUND_DONE]?.value?.filter { it.isDigit() }?.toIntOrNull()))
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
    val title = if (n.cupPhase != null) "Copa • " + ResultsIngest.phaseLabel(n.cupPhase) else n.round?.let { "rodada $it" }
    DsSection("Próxima rodada", title)
    if (n.missing) {
        Panel {
            Text("Falta ler a rodada ${n.round}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = C.WARN)
            Text("OSM → Resultados → toque na bolinha ${n.round} e role a lista inteira. " + (n.note?.let { "$it " } ?: "") + "O app reconhece sozinho se é liga ou copa pelo título (\"Jornada N\" ou a fase) e calcula o que pode acontecer.", fontSize = 13.sp, color = C.MUTED, modifier = Modifier.padding(top = 4.dp))
        }
        return
    }
    val me = v.me
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(DS.RADIUS_CARD)).background(DS.SURFACE).border(1.dp, C.BORDER, RoundedCornerShape(DS.RADIUS_CARD)).padding(12.dp)) {
        n.note?.let { Text(it, fontSize = 12.5.sp, color = if (n.iPlay) C.GOLD else C.MUTED, modifier = Modifier.padding(bottom = 6.dp)) }
        for ((h, a) in n.pending) {
            val mineGame = n.cupPhase == null && me != null && (League.find(v.rows, h) === me || League.find(v.rows, a) === me) || n.cupPhase != null && n.iPlay && me != null && (LeagueResults.sameClub(h, me.club) || LeagueResults.sameClub(a, me.club))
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

internal class CupSlot(val home: String?, val away: String?, val gh: Int?, val ga: Int?, val mine: Boolean, val n: Int = 0, val at: Long = 0L)

/** Jogos por fase de um mata-mata (16 clubes: oitavos 8, quartos 4, meias 2, final 1). A preliminar varia com o sorteio. */
internal val CUP_SIZE = mapOf(2 to 8, 3 to 4, 4 to 2, 5 to 1)

/**
 * Chaveamento da copa com as regras do futebol: só clubes da temporada (nome conhecido), um jogo por clube em cada fase, quem perdeu não aparece nas fases seguintes,
 * nunca mais jogos que a fase comporta, e MEU time só entra onde ainda estou vivo (nada de me pôr em todas as fases).
 */
internal fun cupBracket(matches: List<MatchEntity>, lres: JSONObject?, lfix: JSONObject?, comp: String?, myTeam: String?, canon: List<String> = emptyList()): Map<Int, List<CupSlot>> {
    val key = comp?.let { "copa|$it" } ?: return emptyMap()
    val strict = canon.size >= 8
    fun nm(n: String?): String? {
        if (n == null || LeagueResults.junkName(n)) return null
        val k = LeagueResults.knownClub(n, canon)
        return k ?: if (strict) null else n.trim()
    }
    fun isMe(n: String?) = myTeam != null && n != null && LeagueResults.sameClub(n, myTeam)
    val played = LeagueResults.games(lres, key)
    val phases = (1..5)
    val byPhase = HashMap<Int, MutableList<CupSlot>>()
    for (g in played) {
        val h = nm(g.home); val a = nm(g.away)
        if (h == null || a == null || h == a) continue
        byPhase.getOrPut(g.round) { ArrayList() }.add(CupSlot(h, a, g.gh, g.ga, isMe(h) || isMe(a), g.n, g.at))
    }
    for (ph in phases) for ((h0, a0) in LeagueResults.pending(lfix, key, ph, played)) {
        val h = nm(h0); val a = nm(a0)
        if (h == null || a == null || h == a) continue
        byPhase.getOrPut(ph) { ArrayList() }.add(CupSlot(h, a, null, null, isMe(h) || isMe(a), 1, 0L))
    }
    // regras por fase, da primeira à última: quem perdeu antes não joga depois; um jogo por clube; no máximo o que a fase comporta
    val losers = HashSet<String>()
    val out = sortedMapOf<Int, MutableList<CupSlot>>()
    for (ph in phases) {
        val all = byPhase[ph] ?: continue
        val valid = all.filter { g -> losers.none { l -> LeagueResults.sameClub(l, g.home!!) || LeagueResults.sameClub(l, g.away!!) } }
            .sortedWith(compareByDescending<CupSlot> { it.gh != null }.thenByDescending { it.n }.thenByDescending { it.at })
        val used = ArrayList<String>(); val keep = ArrayList<CupSlot>()
        val cap = LeagueResults.cupCap(ph, canon.size.takeIf { strict })
        for (g in valid) {
            if (cap != null && keep.size >= cap) break
            if (used.any { LeagueResults.sameClub(it, g.home!!) || LeagueResults.sameClub(it, g.away!!) }) continue
            used.add(g.home!!); used.add(g.away!!); keep.add(g)
        }
        if (keep.isEmpty()) continue
        out[ph] = keep
        for (g in keep) if (g.gh != null && g.ga != null && g.gh != g.ga) losers.add(if (g.gh > g.ga) g.away!! else g.home!!)
    }
    // meus jogos do calendário: só onde estou vivo e o jogo ainda não está na lista (fase certa, nunca chutada)
    val me = myTeam ?: "Meu time"
    val inferred = Fixtures.inferStages(matches)
    val myOut = Fixtures.cupOutRound(matches)
    val myPlayed = out.filter { (_, l) -> l.any { it.mine && it.gh != null } }.keys
    val lastMine = myPlayed.maxOrNull() ?: 0
    val lostMine = out.entries.any { (_, l) -> l.any { it.mine && it.gh != null && it.ga != null && ((isMe(it.home) && it.gh < it.ga) || (isMe(it.away) && it.ga < it.gh)) } }
    var prevPh = 0
    for (m in matches.filter { Fixtures.isCup(it) }.sortedBy { it.round ?: Int.MAX_VALUE }) {
        val ph = cupPhaseOf(m, inferred) ?: continue
        if (ph < prevPh) continue                                       // fase tem que subir com o número da rodada (a Final não vem antes das Meias)
        if (myOut != null && (m.round ?: Int.MAX_VALUE) > myOut) continue
        if (lostMine && ph > lastMine) continue
        val opp = nm(Fixtures.opponent(m))
        val list = out.getOrPut(ph) { ArrayList() }
        if (list.any { it.mine }) continue                               // já tenho jogo nesta fase
        if (opp != null && out.values.any { l -> l.any { it.mine && (LeagueResults.sameClub(it.home ?: "", opp) || LeagueResults.sameClub(it.away ?: "", opp)) } }) continue
        if (m.result == null && ph <= lastMine) continue                 // jogo sem placar numa fase que já passei
        if (LeagueResults.cupCap(ph, canon.size.takeIf { strict })?.let { list.size >= it } == true) continue
        // meu time só entra onde há rival conhecido ou placar lido: nunca chuta que avancei (fases futuras sem rival = fora)
        if (opp == null && m.result == null) continue
        val mineHome = m.home != false
        val gh = if (mineHome) m.scoreMine else m.scoreOpp; val ga = if (mineHome) m.scoreOpp else m.scoreMine
        prevPh = maxOf(prevPh, ph)
        list.add(CupSlot(if (mineHome) me else opp, if (mineHome) opp else me, gh.takeIf { m.result != null }, ga.takeIf { m.result != null }, true, 1, 0L))
    }
    out.entries.removeAll { it.value.isEmpty() }
    return out
}

@Composable
private fun CupBracket(slot: Int, d: SlotData) {
    val ctx = LocalContext.current
    val brc = rememberLoaded<Pair<Map<Int, List<CupSlot>>, Int?>>(Pair(emptyMap(), null), UiBus.version, "cup$slot") {
        runCatching {
            val repo = Repo(ctx); val f = repo.fieldMap(slot)
            val lres = repo.dao.plan(slot, "lres2")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            val lfix = repo.dao.plan(slot, "lfix")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            val kc = ResultsIngest.knownClubs(repo, slot, f)
            Pair(cupBracket(d.matches, lres, lfix, LeagueResults.compKey(f), f[K.TEAM]?.value?.takeIf { FieldMerge.known(it) } ?: f[K.HUB_TITLE]?.value, kc), kc.size.takeIf { kc.size >= 8 })
        }.getOrDefault(Pair(emptyMap(), null))
    }
    val br = brc.first
    if (br.isEmpty()) return
    val names = mapOf(1 to "Fase preliminar", 2 to "Oitavos de final", 3 to "Quartos de final", 4 to "Meias finais", 5 to "Final")
    DsSection("Copa • chaveamento", "do Calendário e dos Resultados")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (ph in 1..5) {
            val games = br[ph]
            if (games == null && br.keys.none { it > ph }) continue   // fase futura ainda sem nenhum dado: só mostra até a mais adiantada lida (+ as vazias entre elas)
            Column(Modifier.width(206.dp).clip(RoundedCornerShape(DS.RADIUS_CARD)).background(DS.SURFACE).border(1.dp, if (ph == 5) C.GOLD.copy(alpha = 0.7f) else C.BORDER, RoundedCornerShape(DS.RADIUS_CARD)).padding(10.dp)) {
                Text((if (ph == 5) "🏆 " else "") + names.getValue(ph), fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp, color = if (ph == 5) C.GOLD else C.TEXT)
                Text("campo neutro", fontSize = 11.sp, color = C.MUTED)
                Spacer(Modifier.height(6.dp))
                if (games == null) Text("a definir (ainda não lido)", fontSize = 12.sp, color = C.MUTED)
                else {
                    for (g in games) CupCard(g)
                    LeagueResults.cupCap(ph, brc.second)?.let { cap -> if (games.size < cap) Text("${games.size} de $cap jogos lidos", fontSize = 11.5.sp, color = C.WARN, modifier = Modifier.padding(top = 4.dp)) }
                }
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

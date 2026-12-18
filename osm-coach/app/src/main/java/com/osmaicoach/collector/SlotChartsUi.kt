package com.osmaicoach.collector

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Ordem de exibição das abas do slot: "Gráficos" (id 9) fica ao lado de Histórico e os ids antigos (7 Diretor, 8 Aprendizado) não mudam. */
object SlotNav {
    const val CHARTS = 9
    const val STANDINGS = 10
    val ORDER = listOf(0, 1, 2, 3, STANDINGS, 4, 5, 6, CHARTS, 7, 8)
}

/** Aba "Gráficos" (estilo BI, automática): o app escolhe o que mostrar; só dá para alternar "Este slot / Todos os slots" e, havendo mais de um tipo de competição, qual deles. */
@Composable
internal fun SlotChartsTab(slot: Int, onOpenResult: (SlotCharts.Game) -> Unit) {
    val ctx = LocalContext.current
    var filter by remember(slot) { mutableStateOf(if (Route.chartSlot == slot) SlotCharts.Filter.fromJson(Route.chartFilter) else null) }
    LaunchedEffect(slot) { if (Route.chartSlot == slot) { Route.chartFilter = null } }
    var all by remember(slot) { mutableStateOf(false) }
    var modeSel by remember(slot, all) { mutableStateOf<String?>(null) }
    val data = rememberLoaded<List<SlotCharts.Game>?>(null, UiBus.version, "bi$slot$all") {
        runCatching {
            val repo = Repo(ctx)
            if (all) (1..4).flatMap { s -> SlotCharts.load(repo, s).second } else SlotCharts.load(repo, slot).second
        }.getOrNull()
    }
    Title(if (all) "Gráficos — todos os slots" else "Gráficos — slot $slot")
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterPill("Este slot", !all) { all = false }
        FilterPill("Todos os slots", all) { all = true; filter = null }
    }
    if (data == null) { Text("Carregando…", color = C.MUTED); return }
    val current0 = data.filter { !it.archived }
    // filtro vindo da bolha/aba Tática: vale só para este slot, abre na edição atual e NUNCA amplia sozinho
    val active = filter
    if (active != null) {
        Panel {
            PanelTitle("Filtro ativo (jogos parecidos)")
            Text(active.active().joinToString(" • "), fontSize = 12.5.sp)
            Text("Limpar filtro", color = C.INFO, modifier = Modifier.padding(top = 6.dp).clickable { filter = null })
        }
    }
    val current = if (active != null) SlotCharts.apply(current0, active) else current0
    if (active != null && current.none { it.result != null }) {
        EmptyState("🔎", "Sem jogos com estes filtros", "Nenhum jogo lido bate com: " + active.active().joinToString(", ") + ". Não ampliei o recorte. Toque em \"Limpar filtro\" para ver tudo.")
        return
    }
    val modes = current.filter { it.result != null }.map { it.mode }.distinct()
    val mode = modeSel?.takeIf { it in modes } ?: SlotBi.mainMode(current)
    if (mode == null) { EmptyState("📈", "Ainda sem partidas lidas", "Os gráficos aparecem sozinhos quando o app lê o Calendário/Resultados dos jogos. Nada precisa ser configurado."); return }
    if (modes.size > 1) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (m in modes) FilterPill("$m (${current.count { it.mode == m && it.result != null }})", m == mode) { modeSel = m }
    }
    val g = current.filter { it.mode == mode }
    val k = SlotBi.kpi(g)
    Text("Temporada atual • $mode" + (if (modes.size > 1) " (Liga, Copa e Batalha nunca são somadas)" else ""), color = C.MUTED, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))

    // KPIs
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Kpi("Aproveitamento", "${k.rate}%", "${k.pts} pts em ${k.n} jogos", Modifier.weight(1f), if (k.rate >= 60) C.OK else if (k.rate >= 40) C.GOLD else C.BAD)
        Kpi("Campanha", "${k.w}V ${k.e}E ${k.d}D", SlotBi.streak(g) ?: "", Modifier.weight(1f), C.INFO)
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Kpi("Pts por jogo", "%.2f".format(k.ppg).replace('.', ','), "máximo 3,00", Modifier.weight(1f), C.PRIMARY)
        Kpi("Gols", if (k.goalGames > 0) "${k.gf}–${k.ga}" else "sem leitura", if (k.goalGames > 0) "saldo ${if (k.gf - k.ga > 0) "+" else ""}${k.gf - k.ga} (${k.goalGames} jogos com placar)" else "", Modifier.weight(1f), C.INFO)
    }

    // distribuição V/E/D (barra única)
    val (dw, de, dd) = SlotBi.distribution(g)
    if (dw + de + dd > 0) Panel {
        PanelTitle("Vitórias, empates e derrotas")
        Row(Modifier.fillMaxWidth().height(22.dp).clip(RoundedCornerShape(11.dp))) {
            if (dw > 0) Box(Modifier.weight(dw.toFloat()).height(22.dp).background(C.OK), contentAlignment = Alignment.Center) { Text("$dw", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color(0xFF081A3C)) }
            if (de > 0) Box(Modifier.weight(de.toFloat()).height(22.dp).background(C.GOLD), contentAlignment = Alignment.Center) { Text("$de", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color(0xFF081A3C)) }
            if (dd > 0) Box(Modifier.weight(dd.toFloat()).height(22.dp).background(C.BAD), contentAlignment = Alignment.Center) { Text("$dd", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color(0xFF081A3C)) }
        }
        Text("Verde = vitórias • amarelo = empates • vermelho = derrotas (${dw + de + dd} jogos)", color = C.MUTED, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }

    // gols por rodada + saldo acumulado (só jogos com placar lido)
    val gr = SlotBi.goalsByRound(g)
    if (gr.size >= 2) Panel {
        PanelTitle("Gols por rodada")
        GoalsBars(gr)
        Text("Saldo de gols acumulado", color = C.MUTED, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
        LineChart(SlotBi.cumulativeGoalDiff(gr).map { it.toFloat() }, C.INFO, signed = true)
        Text("Só os ${gr.size} jogos com placar lido (jogo sem placar não vira 0×0).", color = C.MUTED, fontSize = 11.sp)
    }
    val rt = SlotBi.goalRates(g)
    val sa = SlotBi.shotAverages(g)
    if (rt != null || sa != null) Panel {
        PanelTitle("Ataque e defesa")
        rt?.let {
            Bar("Marcou gol em ${it.scored} de ${it.n} jogos", it.scored.toDouble() / it.n, C.PRIMARY, "média ${"%.1f".format(it.avgFor).replace('.', ',')} gols marcados por jogo") { }
            Bar("Não sofreu gol em ${it.cleanSheets} de ${it.n} jogos", it.cleanSheets.toDouble() / it.n, C.OK, "média ${"%.1f".format(it.avgAgainst).replace('.', ',')} gols sofridos por jogo") { }
        }
        sa?.let {
            val mx = maxOf(it.forAvg, it.againstAvg, 1.0).toFloat()
            ShotBar("remates a favor", Math.round(it.forAvg).toInt(), (it.forAvg / mx).toFloat(), C.PRIMARY)
            ShotBar("remates contra", Math.round(it.againstAvg).toInt(), (it.againstAvg / mx).toFloat(), C.INFO)
            Text("Média de remates por jogo em ${it.n} jogo(s) com os dois lados lidos" + (it.goalsPerShot?.let { x -> " • ${"%.0f".format(x * 100)}% dos remates viraram gol" } ?: ""), color = C.MUTED, fontSize = 11.sp)
        }
    }

    // achados automáticos
    val ins = SlotBi.insights(g)
    if (ins.isNotEmpty()) Panel {
        PanelTitle("O que o app percebeu")
        for (i in ins) Text((when (i.kind) { "good" -> "✅ "; "warn" -> "⚠ "; else -> "ℹ " }) + i.text, fontSize = 13.sp, color = if (i.kind == "warn") C.GOLD else C.TEXT, modifier = Modifier.padding(vertical = 2.dp))
    }

    // evolução
    val ev = SlotBi.evolution(g)
    if (ev.rounds.size >= 2) Panel {
        PanelTitle("Evolução na temporada")
        Text("Pontos acumulados (linha) e resultado de cada rodada (quadrados; toque abre o jogo)", color = C.MUTED, fontSize = 11.5.sp)
        LineChart(ev.cumulative.map { it.toFloat() }, C.PRIMARY)
        Text("Aproveitamento nos últimos 5 jogos (%)", color = C.MUTED, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
        LineChart(ev.rolling.map { it.toFloat() }, C.INFO, maxFixed = 100f)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in ev.rounds.indices) {
                val r = ev.results[i]
                Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(when (r) { "V" -> C.OK; "E" -> C.GOLD; else -> C.BAD }).clickable { ev.games.getOrNull(i)?.let { onOpenResult(it) } }, contentAlignment = Alignment.Center) {
                    Text(r, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = androidx.compose.ui.graphics.Color(0xFF081A3C))
                }
            }
        }
        Text("Rodadas: " + ev.rounds.joinToString(" ") { "J$it" }, color = C.MUTED, fontSize = 10.5.sp)
    }

    // o que funciona
    val (conf, sug) = SlotBi.tactics(g)
    Panel {
        PanelTitle("Qual tática está funcionando")
        if (conf.isEmpty() && sug.isEmpty()) Text("Ainda sem táticas registradas neste período.", color = C.MUTED, fontSize = 12.sp)
        if (conf.isNotEmpty()) { Text("Jogada e confirmada (tela Tática lida)", color = C.OK, fontSize = 12.sp, fontWeight = FontWeight.SemiBold); for (r in conf) RowBar(r) }
        if (sug.isNotEmpty()) {
            Text("Sugerida pelo app — aplicação NÃO confirmada (pode ter sido outra)", color = C.GOLD, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            for (r in sug) RowBar(r)
        }
        Text("Verde = funcionando (≥2,0 pts/jogo com 3+ jogos); vermelho = atenção (≤1,0). Amostra pequena não conclui nada.", color = C.MUTED, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }

    // casa/fora e humano/cpu
    val ha = SlotBi.homeAway(g); val hb = SlotBi.humanBot(g)
    if (ha.isNotEmpty() || hb.isNotEmpty()) Panel {
        PanelTitle("Onde rende mais")
        for (r in ha + hb) RowBar(r)
    }
    val st = SlotBi.rivalStyles(g)
    if (st.isNotEmpty()) Panel {
        PanelTitle("Contra o estilo do rival")
        for (r in st) RowBar(r)
        Text("Só estilos realmente lidos; jogos sem estilo lido ficam de fora.", color = C.MUTED, fontSize = 11.sp)
    }
    val bsr = SlotBi.byStrength(g)
    if (bsr.size >= 2) Panel { PanelTitle("Contra rival mais forte × mais fraco"); for (r in bsr) RowBar(r); Text("Pela diferença de força lida no Pré-jogo; jogo sem força lida fica de fora.", color = C.MUTED, fontSize = 11.sp) }
    val brf = SlotBi.byRivalFormation(g)
    if (brf.size >= 2) Panel { PanelTitle("Contra a formação do rival"); for (r in brf) RowBar(r); Text("Só formação lida do rival.", color = C.MUTED, fontSize = 11.sp) }
    val bmf = SlotBi.byMyFormation(g)
    if (bmf.size >= 2) Panel { PanelTitle("Minha formação (jogada confirmada)"); for (r in bmf) RowBar(r); Text("Só jogos em que a tática jogada foi confirmada; a sugerida não entra.", color = C.MUTED, fontSize = 11.sp) }
    if (all) {
        val bs = SlotBi.bySlot(g)
        if (bs.size > 1) Panel { PanelTitle("Comparação entre slots"); for (r in bs) RowBar(r) }
    }

    // placar e finalizações por jogo: o placar é texto à parte; a barra e a escala usam SÓ finalizações lidas (nunca gols)
    val withR = g.filter { it.result != null && it.round != null && !all }.sortedBy { it.round }
    if (withR.isNotEmpty()) Panel {
        PanelTitle("Placar e finalizações por jogo")
        val maxS = ShotsView.scale(withR)
        for (x in withR) {
            val v = ShotsView.of(x, maxS)
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onOpenResult(x) }) {
                Text("J${x.round} vs ${x.rival ?: "?"} • placar ${v.scoreText} (${x.result})", fontSize = 12.sp, maxLines = 2)
                v.forVal?.let { ShotBar("a favor", it, v.forFrac ?: 0f, C.PRIMARY) }
                v.againstVal?.let { ShotBar("contra", it, v.againstFrac ?: 0f, C.INFO) }
                v.missingLabel?.let { Text(it, fontSize = 11.5.sp, color = C.MUTED) }
            }
        }
        Text("Só \"remates\" totais são lidos. Sem leitura nunca vira barra nem zero; 0 só quando o 0 foi lido.", color = C.MUTED, fontSize = 11.sp)
    }

    // cobertura
    val cv = SlotCharts.coverage(g)
    Text("Base dos gráficos: ${cv.total} jogos com resultado • ${cv.withScore} com placar • ${cv.withStats} com remates • ${cv.withApplied} com tática jogada confirmada.", color = C.MUTED, fontSize = 11.5.sp, modifier = Modifier.padding(top = 8.dp))

    // contra humanos: quantos jogos têm a tática jogada confirmada (é o que o aprendizado consegue usar)
    run {
        val hum = g.filter { it.result != null && it.human == true }
        if (hum.isNotEmpty()) {
            val ok = hum.count { it.applied }
            Text("Contra humanos: $ok de ${hum.size} jogos com a tática jogada confirmada" + if (ok < hum.size) " — confirme com 1 toque no aviso do jogo (\"Joguei a sugerida inteira\") para o aprendizado usar mais jogos." else ".",
                color = if (ok * 2 >= hum.size) C.OK else C.WARN, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }

    // por último: o que decide a próxima partida (os gráficos vêm primeiro)
    DecisionPanel(g, mode, onOpenResult)
}

@Composable
private fun Kpi(title: String, value: String, sub: String, modifier: Modifier, color: androidx.compose.ui.graphics.Color) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(C.SURFACE).padding(12.dp)) {
        Text(title, fontSize = 11.5.sp, color = C.MUTED)
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = color)
        if (sub.isNotBlank()) Text(sub, fontSize = 11.sp, color = C.MUTED)
    }
}

@Composable
private fun RowBar(r: SlotBi.Row) {
    val col = when (r.verdict) { "funcionando" -> C.OK; "atenção" -> C.BAD; "poucos jogos" -> C.MUTED; else -> C.INFO }
    Bar(r.label, r.ppg / 3.0, if (r.confirmed) col else col.copy(alpha = 0.55f), "%.2f pts/jogo • ${r.w}V ${r.e}E ${r.d}D • ${r.n} jogo(s) • ${r.verdict}".format(r.ppg).replace('.', ',')) { }
}

@Composable
private fun LineChart(values: List<Float>, color: androidx.compose.ui.graphics.Color, maxFixed: Float? = null, signed: Boolean = false) {
    if (values.size < 2) return
    val minV = if (signed) minOf(values.min(), 0f) else 0f
    val maxV = (maxFixed ?: maxOf(values.max(), if (signed) 0f else 1f)).let { if (it - minV < 1f) minV + 1f else it }
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(90.dp).padding(vertical = 4.dp)) {
        val w = size.width; val h = size.height
        val step = w / (values.size - 1)
        val path = androidx.compose.ui.graphics.Path()
        values.forEachIndexed { i, v ->
            val x = i * step; val y = h - ((v - minV) / (maxV - minV)) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawLine(color.copy(alpha = 0.25f), androidx.compose.ui.geometry.Offset(0f, h), androidx.compose.ui.geometry.Offset(w, h), strokeWidth = 2f)
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 5f))
        values.forEachIndexed { i, v -> drawCircle(color, 6f, androidx.compose.ui.geometry.Offset(i * step, h - ((v - minV) / (maxV - minV)) * h)) }
    }
    Text("de ${values.first().toInt()} a ${values.last().toInt()} (pico ${values.max().toInt()}" + (if (signed) ", pior ${values.min().toInt()}" else "") + ")", color = C.MUTED, fontSize = 10.5.sp)
}

@Composable
private fun Bar(label: String, fraction: Double, color: androidx.compose.ui.graphics.Color, value: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { onClick() }) {
        Text(label, fontSize = 12.sp, maxLines = 3)
        Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(C.BORDER)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0.02, 1.0).toFloat()).height(10.dp).clip(RoundedCornerShape(5.dp)).background(color))
        }
        Text(value, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = C.MUTED)
    }
}


@Composable
private fun ShotBar(label: String, value: Int, frac: Float, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        Text(label, fontSize = 11.sp, color = C.MUTED, modifier = Modifier.width(52.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(C.BORDER)) {
            if (frac > 0f) Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
        }
        Text("$value", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
    }
}


/** Abertura da aba: o que decide a próxima partida (só humanos, só o lido). */
@Composable
private fun DecisionPanel(g: List<SlotCharts.Game>, mode: String, onOpenResult: (SlotCharts.Game) -> Unit) {
    val hp = SlotDecision.humanPpg(g)
    val sh = SlotDecision.shots(g)
    Panel {
        PanelTitle("Para decidir a próxima partida")
        if (hp.n == 0) Text("Pontos por jogo contra humanos: sem jogos com humano confirmado neste recorte.", color = C.MUTED, fontSize = 12.5.sp)
        else Text("Contra humanos: ${"%.2f".format(hp.ppg).replace('.', ',')} pts/jogo • ${hp.w}V ${hp.e}E ${hp.d}D • ${hp.n} jogo(s) • ${hp.period} • $mode, edição atual" +
            if (hp.n < SlotDecision.MIN_EACH) " — amostra pequena, não conclui nada" else "", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (sh.n == 0) Text("Saldo de finalizações: Sem leitura dos dois lados" + (if (sh.missing > 0) " (${sh.missing} jogo(s))" else "") + ". Gols não substituem finalizações.", color = C.MUTED, fontSize = 12.5.sp, modifier = Modifier.padding(top = 4.dp))
        else Text("Saldo de finalizações: ${if (sh.balance > 0) "+" else ""}${sh.balance} (${sh.forSum}×${sh.againstSum}) em ${sh.n} jogo(s) com os dois lados lidos" + (if (sh.missing > 0) "; ${sh.missing} sem leitura" else "") + ".", fontSize = 12.5.sp, modifier = Modifier.padding(top = 4.dp))
        val ev = SlotDecision.sliderEvidence(g)
        if (ev.isNotEmpty()) for (e in ev.take(3)) Text("📊 " + e.text(), fontSize = 12.sp, color = C.GOLD, modifier = Modifier.padding(top = 4.dp))
        else Text("Ajuste de slider: dados insuficientes (precisa de 3+ jogos humanos confirmados de cada lado, mudando só um slider). Nenhuma mudança sugerida.", color = C.MUTED, fontSize = 11.5.sp, modifier = Modifier.padding(top = 4.dp))
        val last = g.filter { it.result != null && it.round != null }.maxByOrNull { it.round!! }
        val cc = SlotDecision.conclusion(g, last)
        Text("Depois do último jogo", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        for (l in cc.lines) Text(l, fontSize = 12.5.sp)
        if (cc.missing.isNotEmpty()) Text("Não lido: " + cc.missing.joinToString("; "), color = C.GOLD, fontSize = 12.sp)
        val cmp = SlotDecision.comparable(g)
        Text("Jogos comparáveis (${cmp.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        for (x in cmp.take(8)) Text("J${x.round ?: "?"} vs ${x.rival ?: "?"} • ${x.result}" + (if (x.gf != null && x.ga != null) " ${x.gf}×${x.ga}" else "") + (if (x.human == true) " • humano" else "") + (x.tactic?.let { " • $it" } ?: ""),
            fontSize = 12.sp, modifier = Modifier.fillMaxWidth().clickable { onOpenResult(x) }.padding(vertical = 3.dp))
    }
}


/** Gols marcados (azul) e sofridos (laranja) por rodada, lado a lado. */
@Composable
private fun GoalsBars(l: List<SlotBi.GoalsRound>) {
    val mx = (l.maxOf { maxOf(it.gf, it.ga) }).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        for (x in l) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.height(70.dp)) {
                Box(Modifier.width(10.dp).height((4 + 62 * x.gf / mx).dp).clip(RoundedCornerShape(3.dp)).background(C.PRIMARY))
                Box(Modifier.width(10.dp).height((4 + 62 * x.ga / mx).dp).clip(RoundedCornerShape(3.dp)).background(C.WARN))
            }
            Text("${x.gf}-${x.ga}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            Text("J${x.round}", fontSize = 9.5.sp, color = C.MUTED)
        }
    }
    Text("Azul = gols marcados • laranja = gols sofridos", color = C.MUTED, fontSize = 10.5.sp)
}

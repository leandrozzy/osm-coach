package com.osmaicoach.collector

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Ação principal de UM card de slot no Hoje: só três rótulos (Ver ajuste, Falta ler, Ver resultado) e a aba para onde leva. */
internal class TodayAction(val label: String, val tab: Int, val pending: Boolean)

internal object TodayCards {
    const val AJUSTE = "Ver ajuste"; const val LER = "Falta ler"; const val RESULTADO = "Ver resultado"

    /** Uma regra só: jogo passado sem placar → resultado; falta leitura do rival/tela → falta ler; senão ajuste (tática). `pending` = há decisão/ação em aberto. */
    fun actionFor(s: SlotSummary, top: TodoItem?, now: Long): TodayAction = when {
        s.needsResult -> TodayAction(RESULTADO, 5, true)
        top != null && (top.title.startsWith("Reler") || top.title.startsWith("Atualizar")) -> TodayAction(LER, top.tab, true)
        top != null && top.title == "Tática pronta" -> TodayAction(AJUSTE, 4, false)
        top != null && (top.tab == 4) -> TodayAction(AJUSTE, 4, true)
        s.rivalGaps || s.tacticStale -> TodayAction(LER, 1, true)
        else -> TodayAction(AJUSTE, 4, false)
    }

    fun isBattle(s: SlotSummary) = s.compType?.contains("atalha", true) == true
}

/** Os 4 cards de slot do Hoje: adversário, competição, horário e UMA ação. Batalha com decisão pendente ganha destaque (borda dourada + chip). Nada se repete em outra seção. */
@Composable
internal fun SlotTodayCards(data: TodayData, onOpenSlot: (Int, Int) -> Unit) {
    val now = System.currentTimeMillis()
    val items = todoItems(data, now)
    DsSection("Meus slots")
    for (s in data.slots.sortedBy { it.slot }) {
        val top = items.firstOrNull { it.slot == s.slot }
        val battle = TodayCards.isBattle(s)
        val act = TodayCards.actionFor(s, top, now)
        val tone = if (battle && act.pending) C.GOLD else if (act.pending) C.INFO else C.OK
        val shape = RoundedCornerShape(DS.RADIUS_CARD)
        val idle = s.ended || s.state != null || !s.known
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(shape).background(tone.copy(alpha = 0.07f))
            .border(if (battle && act.pending) 2.dp else 1.dp, tone.copy(alpha = if (battle && act.pending) 0.9f else 0.4f), shape)
            .clickable { onOpenSlot(s.slot, if (idle) 0 else act.tab) }.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Crest(s.slot, 40.dp, s.title.takeIf { s.known })
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (s.known) s.title else "Slot ${s.slot} ainda não lido", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!idle) Text("vs " + (s.rival ?: "adversário não lido"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(s.competition ?: if (s.known) "competição não lida" else null, if (idle) (s.state ?: if (s.ended) "temporada encerrada" else null) else null).joinToString(" • "),
                        fontSize = 12.5.sp, color = C.MUTED, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    val at = s.nextAt
                    if (!idle) Text(if (at != null) (fmtTime(at) + if (at > now) " • em ${countdownShort(at - now)}" else " • já passou") else "horário não lido", fontSize = 12.5.sp, color = if (at != null && at > now && at - now <= 3_600_000L) C.BAD else C.MUTED)
                }
                if (battle) { DsChip("⚔ Batalha", C.GOLD); Spacer(Modifier.width(6.dp)) }
                DsChip("S${s.slot}", C.GOLD)
            }
            if (!idle) {
                if (battle && act.pending) Text("Decisão pendente na Batalha", fontSize = 12.5.sp, color = C.GOLD, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                Box(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(DS.RADIUS_CONTROL)).background(DS.ELEVATED).border(1.dp, tone.copy(alpha = 0.6f), RoundedCornerShape(DS.RADIUS_CONTROL)), contentAlignment = Alignment.Center) {
                    Text(act.label + " →", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = tone)
                }
            }
        }
    }
    // o que não coube na ação principal fica aqui (sem repetir o card)
    val rest = items.filter { t -> data.slots.any { it.slot == t.slot && !it.ended && it.state == null } }.groupBy { it.slot }.flatMap { (_, l) -> l.drop(1) }
    if (rest.isNotEmpty()) Fold("📋", "Outras pendências", "${rest.size}") {
        for (t in rest) Text("S${t.slot} · ${t.title} — ${t.sub}", fontSize = 13.sp, color = C.MUTED, modifier = Modifier.padding(vertical = 3.dp).clickable { onOpenSlot(t.slot, t.tab) })
    }
}

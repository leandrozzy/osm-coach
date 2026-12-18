package com.osmaicoach.collector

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


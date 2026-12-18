package com.osmaicoach.collector

/**
 * Gol lido SEM minuto ("?' (casa) gol de X") e depois (ou antes) o mesmo gol COM minuto: é o mesmo lance lido duas vezes — mas só quando a conta fecha.
 * Dois gols legítimos do mesmo jogador (um com minuto, outro sem) ficam: um gol sem minuto só sai se, sem sair, o lado teria MAIS gols que o placar confirmado.
 * Sem placar conhecido nada é apagado. Nunca inventa minuto ou autor e não mexe no placar.
 */
object GoalDedupe {
    private val RX = Regex("^(\\S+)' \\((casa|visitante)\\) gol de (.+?)(?: \\(|$)")

    fun clean(events: List<String>, scoreHome: Int?, scoreAway: Int?): List<String> {
        var out = events
        for ((side, allowed) in listOf("casa" to scoreHome, "visitante" to scoreAway)) {
            if (allowed == null) continue
            var total = out.count { RX.find(it)?.groupValues?.get(2) == side }
            if (total <= allowed) continue
            val cur = out.toMutableList()
            // do último para o primeiro: o "?'" lido depois é o repetido
            var i = cur.size - 1
            while (i >= 0 && total > allowed) {
                val m = RX.find(cur[i])
                if (m != null && m.groupValues[2] == side && m.groupValues[1] == "?") {
                    val who = Txt.key(m.groupValues[3])
                    val hasMinute = cur.any { o -> val n = RX.find(o); n != null && n.groupValues[2] == side && n.groupValues[1] != "?" && Txt.sim(Txt.key(n.groupValues[3]), who) >= 0.7 }
                    if (hasMinute) { cur.removeAt(i); total-- }
                }
                i--
            }
            out = cur
        }
        return out
    }
}

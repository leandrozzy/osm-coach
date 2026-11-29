package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Gráficos: abrir a partida EXATA em Resultados e finalizações sem misturar com gols. */
class Round11Test {
    private fun match(slot: Int, mkey: String, label: String, round: Int, mine: Int?, opp: Int?, res: String?, rival: String = "Rival") =
        MatchEntity(slot, mkey, label, round, null, null, true, mine, opp, res, rival, null, 0L)

    private fun games(slot: Int, vararg m: MatchEntity, logs: List<SlotCharts.RawLog> = emptyList()) = SlotCharts.build("Liga", m.toList(), logs, slot)
    private fun row(m: MatchEntity) = PlayedRow(m.round!!, null, null, m.opponent ?: "?", m.result, m.home, null, m)

    // ------------------------------------------------------------------ navegação
    @Test fun sameRoundInTwoSlotsOpensExactlyTheTappedSlotAndMatch() {
        val m1 = match(1, "L7", "J7", 7, 1, 0, "V", "Alfa"); val m2 = match(2, "L7", "J7", 7, 0, 3, "D", "Beta")
        val g1 = games(1, m1).single(); val g2 = games(2, m2).single()
        val t = ResultLink.target(g2)!!
        assertEquals(2, t.slot); assertEquals("L7", t.matchKey)               // o jogo do OUTRO slot, não o do slot aberto
        assertEquals(1, ResultLink.target(g1)!!.slot)
        // em Resultados do slot 2 a linha escolhida é a do jogo do slot 2
        val rows2 = listOf(row(m2))
        assertEquals("Beta", rows2.first { it.match?.mkey == t.matchKey }.rival)
    }

    @Test fun leagueAndCupSameRoundSameSlotNeverCrossOver() {
        val liga = match(3, "L7", "J7", 7, 2, 0, "V", "Alfa")
        val copa = match(3, "C7", "Copa • Oitavos", 7, 0, 1, "D", "Alfa")
        val g = games(3, liga, copa)
        val gLiga = g.first { it.mode == "Liga" }; val gCopa = g.first { it.mode == "Copa" }
        assertEquals("L7", ResultLink.target(gLiga)!!.matchKey)
        assertNull(ResultLink.target(gCopa))                                   // Copa não tem linha própria: não cai na rodada 7 da Liga
        val rows = listOf(row(liga))
        assertEquals("V", rows.first { it.match?.mkey == ResultLink.target(gLiga)!!.matchKey }.result)
        assertNull(rows.firstOrNull { it.match?.mkey == "C7" })                // nada de "partida aproximada"
    }

    @Test fun gameWithoutCalendarLinkDoesNotNavigate() {
        val orphan = SlotCharts.build("Liga", emptyList(), listOf(SlotCharts.RawLog("tlog_R9", JSONObject().put("round", 9).put("rival", "X").put("result", "V").put("battle", false), false)), 2).single()
        assertNull(orphan.matchKey); assertNull(ResultLink.target(orphan))
    }

    @Test fun targetNeedsAValidSlot() {
        val g = SlotCharts.Game("m|L1", 1, "R", "Liga", true, true, "V", 1, 0, null, null, null, false, null, null, "x", false, null, 0, "L1")
        assertNull(ResultLink.target(g))                                       // slot desconhecido (0)
    }

    // ------------------------------------------------------------------ finalizações
    private fun g(gf: Int?, ga: Int?, sf: Int?, sa: Int?) = SlotCharts.Game("k", 5, "R", "Liga", true, true, "V", gf, ga, sf, sa, null, false, null, null, "x", false, null, 1, "L5")

    @Test fun scoreWithoutShotsShowsScoreButNoShotBar() {
        val v = ShotsView.of(g(2, 1, null, null), ShotsView.scale(listOf(g(2, 1, null, null))))
        assertEquals("2–1", v.scoreText)
        assertNull(v.forFrac); assertNull(v.againstFrac); assertNull(v.forVal)
        assertEquals("Finalizações sem leitura", v.missingLabel)
    }

    @Test fun goalsNeverEnterTheShotScale() {
        val all = listOf(g(9, 0, null, null), g(2, 1, 6, 3))
        assertEquals(6, ShotsView.scale(all))                                  // o 9 de gols não vira escala
        assertEquals(1, ShotsView.scale(listOf(g(9, 0, null, null))))          // sem nenhuma finalização lida: escala neutra
    }

    @Test fun realZeroIsZeroNullIsMissingAndPartialShowsTheKnownSide() {
        val zero = ShotsView.of(g(0, 0, 0, 4), 4)
        assertEquals(0, zero.forVal); assertEquals(0f, zero.forFrac); assertEquals(1f, zero.againstFrac); assertNull(zero.missingLabel)
        val onlyFor = ShotsView.of(g(1, 0, 4, null), 4)
        assertEquals(1f, onlyFor.forFrac); assertNull(onlyFor.againstFrac); assertEquals("Finalizações contra sem leitura", onlyFor.missingLabel)
        val onlyAgainst = ShotsView.of(g(1, 0, null, 2), 4)
        assertNull(onlyAgainst.forFrac); assertEquals(0.5f, onlyAgainst.againstFrac); assertEquals("Finalizações a favor sem leitura", onlyAgainst.missingLabel)
    }

    @Test fun jsonNullAndAbsentKeyAreNotZero() {
        val nul = JSONObject().put("myShots", JSONObject.NULL).put("oppShots", 0)
        assertNull(SlotCharts.intOrNull(nul, "myShots"))                       // null explícito
        assertEquals(0, SlotCharts.intOrNull(nul, "oppShots"))                 // zero REAL lido
        assertNull(SlotCharts.intOrNull(JSONObject(), "myShots"))              // chave ausente
        val raw = SlotCharts.RawLog("tlog_R5", JSONObject().put("round", 5).put("rival", "Rival").put("result", "V").put("battle", false).put("myShots", JSONObject.NULL).put("oppShots", 0), false)
        val game = SlotCharts.build("Liga", listOf(match(1, "L5", "J5", 5, 1, 0, "V")), listOf(raw), 1).single()
        assertNull(game.shotsFor); assertEquals(0, game.shotsAgainst); assertFalse(game.hasStats)
    }
}

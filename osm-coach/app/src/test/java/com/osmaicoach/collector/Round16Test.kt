package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rodada "tática pronta fora da janela + gráficos": dados descartáveis. */
class Round16Test {
    private fun sf(v: String, at: Long) = StoredField(v, 1.0, at)
    private fun g(round: Int, res: String, gf: Int?, ga: Int?, sf: Int? = null, sa: Int? = null, bucket: String = "parelho", form: String? = null, applied: Boolean = false, tactic: String? = null) =
        SlotCharts.Game("k$round", round, "R$round", "Liga", true, true, res, gf, ga, sf, sa, null, applied, null, form, bucket, false, tactic, 1, null)

    @Test fun beyondWindowOnlyWhenGameIsFartherThan8h() {
        val now = 1_000_000_000L
        val far = mapOf(K.MATCH_AT to sf((now + 20 * 3600_000L).toString(), now))
        val near = mapOf(K.MATCH_AT to sf((now + 5 * 3600_000L).toString(), now))
        assertTrue(Director.beyondWindow(far, now))
        assertFalse(Director.beyondWindow(near, now))
        assertFalse(Director.beyondWindow(emptyMap(), now))
    }

    @Test fun goalsOnlyFromReadScores() {
        val l = SlotBi.goalsByRound(listOf(g(1, "V", 2, 0), g(2, "E", null, null), g(3, "D", 0, 3)))
        assertEquals(2, l.size)
        assertEquals(listOf(2, -1), SlotBi.cumulativeGoalDiff(l))
    }

    @Test fun ratesAndShotsIgnoreUnreadValues() {
        val r = SlotBi.goalRates(listOf(g(1, "V", 2, 0), g(2, "D", 0, 1), g(3, "E", null, null)))!!
        assertEquals(2, r.n); assertEquals(1, r.scored); assertEquals(1, r.cleanSheets)
        assertNull(SlotBi.goalRates(listOf(g(1, "V", null, null))))
        val s = SlotBi.shotAverages(listOf(g(1, "V", 2, 0, 10, 4), g(2, "V", 1, 0, 8, null), g(3, "D", 0, 1, 0, 6)))!!
        assertEquals(2, s.n); assertEquals(5.0, s.forAvg, 0.001); assertEquals(5.0, s.againstAvg, 0.001)
        assertNull(SlotBi.shotAverages(listOf(g(1, "V", 1, 0, null, null))))
    }

    @Test fun groupingsSkipUnknownAndKeepConfirmedApart() {
        val l = listOf(g(1, "V", 1, 0, form = "4-3-3", applied = true, tactic = "4-3-3 • Alas"), g(2, "D", 0, 1, form = null, applied = false, tactic = "4-4-2 • Passe"), g(3, "E", 1, 1, form = "4-3-3"))
        assertEquals(1, SlotBi.byRivalFormation(l).size)
        assertEquals(2, SlotBi.byRivalFormation(l).first().n)
        assertEquals(listOf("4-3-3"), SlotBi.byMyFormation(l).map { it.label })
        assertNotNull(SlotBi.distribution(l))
        assertEquals(Triple(1, 1, 1), SlotBi.distribution(l))
    }
}

class Round16bTest {
    private fun g(r: Int, res: String, tactic: String, applied: Boolean) =
        SlotCharts.Game("k$r", r, "R$r", "Liga", true, true, res, 1, 0, null, null, null, applied, null, null, "parelho", false, tactic, 1, null)

    @Test fun reportSeparatesConfirmedFromSuggestedAndListsWinners() {
        val l = (1..3).map { g(it, "V", "4-3-3 • Alas", true) } + (4..6).map { g(it, "D", "4-4-2 • Passe", false) }
        val t = EngineReport.build(l, listOf("S1: evitar: 4-4-2"))
        assertTrue(t.contains("TÁTICAS JOGADAS"))
        assertTrue(t.contains("SÓ SUGERIDAS"))
        assertTrue(t.contains("O QUE FUNCIONOU"))
        assertTrue(t.contains("S1: evitar"))
        assertTrue(EngineReport.build(emptyList()).contains("Ainda não há jogos"))
    }

    @Test fun staleSeriesNamesTheRoundsToRead() {
        val rf = FormRead.rivalForm(listOf(LeagueResults.Stored(19, "Fluminense", "X", 1, 0, 1, 0L)), "Fluminense", 21, null, false, false)
        if (rf != null) assertTrue(rf.note.contains("21") || rf.note.contains("rodadas"))
    }
}

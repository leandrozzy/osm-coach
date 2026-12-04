package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Round18Test {
    private fun row(rank: Int, club: String, j: Int, pts: Int) = League.Row(club, null, rank, j = j, v = pts / 3, e = 0, d = j - pts / 3, pts = pts, gf = 10, ga = 8)

    private fun listPage(header: String, rows: List<Triple<String, String, String?>>) = Fx.ocr(*(
        listOf(Fx.line(header, 0.5f, 0.15f, 0.30f)) + rows.flatMapIndexed { i, (h, a, sc) ->
            val y = 0.25f + i * 0.10f
            listOfNotNull(Fx.line(h, 0.25f, y, 0.22f), Fx.line("coach$i", 0.25f, y + 0.03f, 0.10f), Fx.line(a, 0.75f, y, 0.22f), Fx.line("coachb$i", 0.75f, y + 0.03f, 0.10f),
                if (sc != null) Fx.line(sc, 0.5f, y, 0.06f) else Fx.line("Referee X", 0.5f, y, 0.16f))
        }).toTypedArray())

    @Test fun cupHeaderIsStageNotLeagueRound() {
        val p = LeagueResults.parse(listPage("Oitavos-de-final", listOf(Triple("Liefering", "Graz II", "2-3"), Triple("Austria", "Kapfenberger", "1-0"), Triple("Wacker", "Amstetten", "0-0"))))!!
        assertEquals(2, p.stage); assertNull(p.round); assertEquals(3, p.games.size)
        assertEquals(4, LeagueResults.parse(listPage("Meias finais", listOf(Triple("Liefering", "Graz II", "2-3"), Triple("Austria", "Kapfenberger", "1-0"))))!!.stage)
        val lg = LeagueResults.parse(listPage("Jornada 34", listOf(Triple("Liefering", "Graz II", "2-3"), Triple("Austria", "Kapfenberger", "1-0"))))!!
        assertEquals(34, lg.round); assertNull(lg.stage)
    }

    @Test fun pendingFixturesWithoutScoreAreRead() {
        val p = LeagueResults.parse(listPage("Jornada 23", listOf(Triple("Liefering", "Graz II", null), Triple("Austria Salzburg", "Kapfenberger SV", null), Triple("Wacker", "Amstetten", null))))!!
        assertEquals(23, p.round); assertTrue(p.games.isEmpty()); assertEquals(3, p.pending.size)
        assertEquals("Liefering", p.pending[0].first); assertEquals("Graz II", p.pending[0].second)
    }

    @Test fun pendingStoreAndPlayedPrune() {
        val j = LeagueResults.storePending(null, "liga|34", 23, listOf(Pair("A", "B"), Pair("C", "D")), 1L)
        assertEquals(2, LeagueResults.pending(j, "liga|34", 23).size)
        val played = listOf(LeagueResults.Stored(23, "A", "B", 1, 0, 1, 1L))
        assertEquals(listOf(Pair("C", "D")), LeagueResults.pending(j, "liga|34", 23, played))
    }

    @Test fun scenariosBestAndWorst() {
        val rows = listOf(row(1, "Alfa", 22, 60), row(2, "Beta", 22, 51), row(3, "Meu", 22, 48), row(4, "Gama", 22, 47), row(5, "Delta", 22, 40))
        val me = rows[2]
        // Meu × Gama; Alfa × Beta; Delta sem confronto lido
        val s = NextRound.scenarios(rows, me, listOf(Pair("Meu", "Gama"), Pair("Alfa", "Beta")), null)!!
        // vencendo (51): Alfa e Beta ficam acima no pior caso (Beta ≥ 51 empata/passa); melhor: só Alfa fica acima (Alfa perde p/ Beta? Alfa 60 ainda acima) → 2º; Delta pode chegar a 43 <51
        assertEquals(2, s.win.best); assertEquals(3, s.win.worst)
        // perdendo (48): Gama vai a 50 (acima); melhor: Alfa e Gama acima, Beta pode ficar 51 (acima) → 4º; pior: todos → 5º? Delta 40+3=43 <48 → 4º
        assertEquals(4, s.loss.best); assertEquals(4, s.loss.worst)
        assertTrue(s.draw.best <= s.draw.worst)
    }

    @Test fun unknownClubsCanGainThreePoints() {
        val rows = listOf(row(1, "Alfa", 22, 60), row(2, "Meu", 22, 50), row(3, "Delta", 22, 49))
        val s = NextRound.scenarios(rows, rows[1], listOf(Pair("Meu", "Alfa")), null)!!
        // Delta sem confronto lido: pode chegar a 52 > 53? vencendo (53): não passa; empatando (51): passa
        assertEquals(2, s.win.worst); assertEquals(3, s.draw.worst)
    }

    @Test fun nextRoundMissingWhenNotRead() {
        val st = Standings.build(listOf("Alfa", "Bravo", "Cruzeiro", "Dínamo").mapIndexed { i, n -> row(i + 1, n, 22, 40 - i) }.map { it.copy(at = 1000L) }, 1000L, "Bravo", 22, true)!!
        val v = NextRound.build(null, null, "liga|34", st, null, true)!!
        assertTrue(v.missing); assertEquals(23, v.round)
        val fx = LeagueResults.storePending(null, "liga|34", 23, listOf(Pair("Alfa", "Bravo"), Pair("Cruzeiro", "Dínamo")), 5L)
        val v2 = NextRound.build(fx, null, "liga|34", st, null, true)!!
        assertFalse(v2.missing); assertNotNull(v2.scen)
    }

    @Test fun cupBracketFromResultsAndPending() {
        val res = LeagueResults.store(null, "copa|liga|34", 2, listOf(LeagueResults.Game("Liefering", "Graz II", 2, 3)), emptyList(), 1L).first
        val fx = LeagueResults.storePending(null, "copa|liga|34", 3, listOf(Pair("Liefering", "X")), 2L)
        val br = cupBracket(emptyList(), res, fx, "liga|34", "Liefering")
        assertEquals(listOf(2, 3), br.keys.toList())
        assertEquals(3, br.getValue(2)[0].ga); assertTrue(br.getValue(2)[0].mine); assertNull(br.getValue(3)[0].gh)
    }

    @Test fun standingsTabRightAfterCalendar() {
        assertEquals(listOf(0, 1, 2, 3, 10), SlotNav.ORDER.take(5))
        assertEquals(10, SlotTabsLayout.PRIMARY[SlotTabsLayout.PRIMARY.indexOf(3) + 1])
    }
}

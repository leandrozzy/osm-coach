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

    private fun cupRes(vararg g: Triple<Int, LeagueResults.Game, Int>): JSONObject {
        var root: JSONObject? = null
        for ((ph, game, n) in g) repeat(n) { root = LeagueResults.store(root, "copa|liga|34", ph, listOf(game), emptyList(), 1L).first }
        return root!!
    }
    private fun gm(h: String, a: String, x: Int, y: Int) = LeagueResults.Game(h, a, x, y)

    @Test fun cupBracketDropsEliminatedClubFromLaterPhases() {
        val res = cupRes(Triple(2, gm("Liefering", "Graz II", 2, 3), 1))
        val fx = LeagueResults.storePending(null, "copa|liga|34", 3, listOf(Pair("Liefering", "X"), Pair("Graz II", "Y")), 2L)
        val br = cupBracket(emptyList(), res, fx, "liga|34", "Liefering")
        assertEquals(listOf(2, 3), br.keys.toList())
        assertEquals(1, br.getValue(3).size); assertEquals("Graz II", br.getValue(3)[0].home)   // quem perdeu não joga a fase seguinte
    }

    @Test fun cupBracketKeepsOnlyKnownClubsAndOneGamePerClub() {
        val canon = listOf("Alfa", "Bravo", "Cruzeiro", "Dínamo", "Eco", "Foco", "Gama", "Hotel", "Meu")
        val res = cupRes(Triple(2, gm("Alfa", "Bravo", 1, 0), 2), Triple(2, gm("Casa", "Fora", 0, 0), 1), Triple(2, gm("35/45 PONTOS", "Eco", 0, 0), 1),
            Triple(2, gm("Alfa", "Dinamo", 3, 3), 1), Triple(2, gm("Cruzeiro", "Dínamo", 1, 2), 1))
        val g = cupBracket(emptyList(), res, null, "liga|34", "Meu", canon).getValue(2)
        assertEquals(2, g.size)                                                                  // Casa/Fora e PONTOS fora; Alfa só uma vez
        assertTrue(g.any { it.home == "Alfa" && it.away == "Bravo" })
    }

    @Test fun cupPhaseNeverHoldsMoreGamesThanFootballAllows() {
        val names = listOf("A1", "B2", "C3", "D4", "E5", "F6", "G7")
        val res = cupRes(*(0 until 3).map { Triple(5, gm("Cl${it}x", "Cl${it}y", 1, 0), 1) }.toTypedArray())
        assertEquals(1, cupBracket(emptyList(), res, null, "liga|34", null).getValue(5).size)    // só 1 final
        assertEquals(7, names.size)
    }

    @Test fun nextRoundIsCupWhenCalendarSaysSo() {
        val st = Standings.build(listOf("Alfa", "Bravo", "Cruzeiro", "Dínamo").mapIndexed { i, n -> row(i + 1, n, 22, 40 - i).copy(at = 1000L) }, 1000L, "Bravo", 22, true)!!
        val fx = LeagueResults.storePending(null, "copa|liga|34", 3, listOf(Pair("Alfa", "Cruzeiro"), Pair("Dínamo", "Eco")), 5L)
        // sem calendário: a rodada pode ser liga ou copa → lê a copa pendente e avisa que não jogo
        val v = NextRound.build(fx, null, "liga|34", st, null, true, emptyList(), "Bravo")!!
        assertEquals(3, v.cupPhase); assertFalse(v.iPlay); assertFalse(v.missing); assertNull(v.scen)
    }

    @Test fun lastRoundComesFromCalendarAndResults() {
        val res = LeagueResults.store(null, "liga|34", 28, listOf(gm("A", "B", 1, 0)), emptyList(), 1L).first
        assertEquals(28, NextRound.lastRound(emptyList(), LeagueResults.games(res, "liga|34")))
    }

    @Test fun standingsTabRightAfterCalendar() {
        assertEquals(listOf(0, 1, 2, 3, 10), SlotNav.ORDER.take(5))
        assertEquals(10, SlotTabsLayout.PRIMARY[SlotTabsLayout.PRIMARY.indexOf(3) + 1])
    }
}

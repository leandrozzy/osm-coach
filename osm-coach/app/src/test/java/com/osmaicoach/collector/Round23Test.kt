package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 56ª rodada (diagnóstico 19:11): jogo de uma seção da lista era gravado na jornada da barra do topo; leitura nova tira o mesmo confronto de outra jornada. */
class Round23Test {
    private fun row(h: String, sc: String, a: String, y: Float) = listOf(Fx.line(h, 0.2f, y, 0.2f), Fx.line(sc, 0.5f, y, 0.1f), Fx.line(a, 0.8f, y, 0.2f))

    @Test fun inlineSectionHeaderSplitsRowsByRound() {
        val o = Fx.ocr(*(listOf(Fx.line("Casa Jornada 5 Fora", 0.5f, 0.2f, 0.3f)) +
            row("Atlas Norte", "2 - 0", "Borussia Leste", 0.3f) + row("Cruzeiro Sul", "1 - 1", "Dinamo Oeste", 0.36f) +
            listOf(Fx.line("Jornada 4", 0.5f, 0.50f, 0.2f)) +
            row("Estrela Alta", "3 - 2", "Falcao Verde", 0.6f) + row("Gremio Sul", "0 - 0", "Hamburgo Sul", 0.66f)).toTypedArray())
        val s = LeagueResults.sections(o)
        assertEquals(2, s.size)
        assertEquals(5, s[0].round); assertEquals(2, s[0].games.size)
        assertEquals(4, s[1].round); assertEquals(2, s[1].games.size)
        assertTrue(s[1].games.any { it.home == "Estrela Alta" })
    }

    @Test fun singleHeaderStillOneSection() {
        val o = Fx.ocr(*(listOf(Fx.line("Jornada 5", 0.5f, 0.2f, 0.2f)) + row("Atlas Norte", "2 - 0", "Borussia Leste", 0.3f) + row("Cruzeiro Sul", "1 - 1", "Dinamo Oeste", 0.36f)).toTypedArray())
        val s = LeagueResults.sections(o)
        assertEquals(1, s.size); assertEquals(5, s[0].round)
    }

    @Test fun currentReadEvictsSameGameFromOtherRound() {
        val canon = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste")
        var root = LeagueResults.store(null, "c|38", 7, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 1L).first
        root = LeagueResults.store(root, "c|38", 7, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 2L).first
        val ev = LeagueResults.evictElsewhere(root, "c|38", 5, listOf(Pair("Atlas Norte", "Borussia Leste")))
        assertEquals(1, ev)
        assertTrue(LeagueResults.games(root, "c|38").isEmpty())
        root = LeagueResults.store(root, "c|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 3L).first
        assertEquals(0, LeagueResults.evictElsewhere(root, "c|38", 5, listOf(Pair("Atlas Norte", "Borussia Leste"))))
    }

    @Test fun nickOfKnownClubNeverBecomesClubFromAnySource() {
        val l = ArrayList<Clubs.Club>()
        Clubs.learn(l, "Fortuna Dusseldorf", "calendario", true, 1L, "Suplexcity")
        assertNull(Clubs.learn(l, "Suplexcity", "classificacao", false, 2L))
        assertEquals(1, l.size)
    }
}

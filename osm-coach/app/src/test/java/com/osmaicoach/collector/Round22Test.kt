package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 55ª rodada (diagnóstico 18:39 + vídeo, slot 1): a bolha apagava os clubes que ela mesma citava; jogo confirmado não é derrubado. */
class Round22Test {
    @Test fun bubbleMessageDoesNotMakeClubNamesJunk() {
        Overlay.remember("● Jornada 5: 4 de 10 jogos — role mais: faltam Alemannia Aachen, SV Meppen, TSG 1899 Hoffenheim II, Preußen Münster e mais 8")
        assertFalse(Overlay.own("Alemannia Aachen"))
        assertFalse(Overlay.own("SV Meppen"))
        assertFalse(Clubs.junk("Preußen Münster"))
        assertTrue(Overlay.own("Jornada 5 4 de 10 jogos role mais faltam Alemannia Aachen SV Meppen TSG 1899 Hoffenheim II Preu"))
    }

    @Test fun confirmedClubsSurvivePruneEvenIfTheirNameLooksLikeBubbleText() {
        val l = ArrayList<Clubs.Club>()
        listOf("Alemannia Aachen", "SV Meppen").forEach { Clubs.learn(l, it, "calendario", true, 1L); Clubs.learn(l, it, "classificacao", false, 1L) }
        Overlay.remember("faltam Alemannia Aachen, SV Meppen e mais 8 clubes")
        assertTrue(Clubs.prune(l, null).isEmpty())
        assertEquals(2, l.size)
    }

    @Test fun gameConfirmedTwiceIsNotDroppedByANewClashingRead() {
        val canon = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste")
        var root = LeagueResults.store(null, "comp|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 1L).first
        // 1 leitura só: a leitura nova pode trocar
        val one = LeagueResults.dropClashes(root, "comp|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Cruzeiro Sul", 1, 1)))
        assertEquals(1, one)
        root = LeagueResults.store(null, "comp|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 1L).first
        root = LeagueResults.store(root, "comp|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 2, 0)), canon, 2L).first   // confirmado (n=2)
        val two = LeagueResults.dropClashes(root, "comp|38", 5, listOf(LeagueResults.Game("Atlas Norte", "Cruzeiro Sul", 1, 1)))
        assertEquals(0, two)
        val kept = LeagueResults.fitRound(LeagueResults.games(root, "comp|38").filter { it.round == 5 }, listOf(LeagueResults.Game("Atlas Norte", "Cruzeiro Sul", 1, 1)), 2)
        assertTrue(kept.isEmpty())
    }
}

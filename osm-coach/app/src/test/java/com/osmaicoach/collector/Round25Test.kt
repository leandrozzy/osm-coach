package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 58ª rodada (diagnóstico 22:03): numeral "||" do time reserva (SK Sturm Graz II) era cortado e o jogo sumia de todas as rodadas. */
class Round25Test {
    private val canon = listOf("SK Sturm Graz II", "FC Wacker Innsbruck", "Liefering", "St Pölten")

    @Test fun doublePipeIsNumeralTwo() {
        assertEquals("SK Sturm Graz II", Clubs.clean("SK Sturm Graz Il"))
        assertEquals("SK Sturm Graz II", Clubs.clean("SK Sturm Graz I|"))
        assertEquals("Liefering", Clubs.clean("Liefering |"))   // uma barra só = borda
        val l = ArrayList<Clubs.Club>()
        val a = Clubs.learn(l, "SK Sturm Graz II", "calendario", true, 1L)!!
        assertSame(a, Clubs.learn(l, "SK Sturm Graz ||", "classificacao", false, 2L)); assertEquals(1, l.size)
        assertEquals("SK Sturm Graz II", League.fixNumeral("SK Sturm Graz ||"))
    }

    @Test fun resultGameWithNoisyNumeralKeepsKnownClub() {
        val g = ResultsIngest.clean(LeagueResults.Game("SK Sturm Graz ||", "FC Wacker Innsbruck", 1, 0), canon, true)
        assertNotNull(g); assertEquals("SK Sturm Graz II", g!!.home)
        val g2 = ResultsIngest.clean(LeagueResults.Game("SK Sturm Graz I|", "Liefering", 0, 2), canon, true)
        assertNotNull(g2)
    }

    @Test fun reserveNumeralsStayDifferent() {
        assertFalse(LeagueResults.sameClub("VfB Stuttgart II", "VfB Stuttgart III"))
        assertTrue(LeagueResults.sameClub("VfB Stuttgart II", "VfB Stuttgart Il"))
    }
}

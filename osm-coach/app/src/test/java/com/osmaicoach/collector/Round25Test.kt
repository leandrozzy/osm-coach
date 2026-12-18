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

/** 59ª rodada: lista de Batalhas (placares em linhas separadas, "Jornada N" por confronto) e próxima rodada pelo contador do Hub. */
class Round26Test {
    private fun l(t: String, x: Float, y: Float, w: Float = 0.1f) = Fx.line(t, x, y, w)

    @Test fun battleListWithSeparateScoresIsRead() {
        val o = Fx.ocr(l("Jornada 9", 0.58f, 0.31f), l("UzMitaofc", 0.29f, 0.40f, 0.1f), l("57", 0.52f, 0.40f, 0.03f), l("VS", 0.58f, 0.40f, 0.03f), l("72", 0.63f, 0.40f, 0.03f), l("IRAN Silent Killers", 0.85f, 0.40f, 0.15f),
            l("Jornada 1", 0.58f, 0.51f), l("Academy Kyiv Ukraine", 0.30f, 0.60f, 0.15f), l("7", 0.52f, 0.60f, 0.03f), l("7", 0.63f, 0.60f, 0.03f), l("UzMitaofc", 0.87f, 0.60f, 0.1f))
        val r = Battle.parseVs(o)
        assertEquals(2, r.size)
        assertEquals(9, r[0].round); assertEquals(57, r[0].aggL); assertEquals(72, r[0].aggR); assertEquals("IRAN Silent Killers", r[0].right)
        assertEquals('L', Battle.mySide("uzMitaofc", r[0].left, r[0].right)); assertEquals('R', Battle.mySide("uzMitaofc", r[1].left, r[1].right))
    }
}

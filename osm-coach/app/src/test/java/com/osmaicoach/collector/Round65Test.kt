package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clube com ano no nome (S2: "College 1975"): leituras "College 75" e "75College" achavam outro clube/lixo. */
class Round65Test {
    private fun reg(): MutableList<Clubs.Club> {
        val l = ArrayList<Clubs.Club>()
        for (n in listOf("Glacis United", "Lions Gibraltar", "College 1975", "Lynx", "Europa Point", "St Joseph's", "Manchester 62", "Lincoln Red Imps")) Clubs.learn(l, n, "carrossel", true, 1L)
        return l
    }
    @Test fun shortYearIsTheSameClub() {
        assertTrue(Clubs.same("College 1975", "College 75"))
        assertEquals("College 1975", Clubs.find(reg(), "College 75")?.name)
        assertEquals("College 1975", Clubs.find(reg(), "College '75")?.name)
    }
    @Test fun otherNumbersAreNotMerged() {
        assertFalse(Clubs.same("Team 5", "Team 15"))
        assertFalse(Clubs.same("College 1975", "Colleges 75"))
        assertNull(Clubs.find(reg(), "College 85"))
    }
    @Test fun gluedCrestNumberFindsKnownClubOnly() {
        assertEquals("College 1975", Clubs.find(reg(), "75College 1975")?.name)
        assertNull(Clubs.find(reg(), "75Unknown"))
        val row = League.Row("75College 1975", null, 3, 8, 3, 1, 4, 10, 11, 16, at = 1L)
        assertEquals(listOf("College 1975"), Clubs.fixRows(reg(), listOf(row)).map { it.club })
    }
}

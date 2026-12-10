package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round42Test {
    // liga de 11 clubes: o rival folgou na rodada 4 (rodada completa sem ele); as bolinhas lidas (3) valem e a série não é "desatualizada"
    @Test fun restRoundDoesNotMakeFormStale() {
        assertEquals("EVV", FormRead.cap("EVV", emptyList(), 4, complete = true, rests = 1))
        assertEquals("", FormRead.cap("EVV", emptyList(), 4, complete = true, rests = 0))
        val g = listOf(LeagueResults.Stored(3, "Lynx", "Lions Gibraltar", 1, 2, 6, 0L))
        val rf = FormRead.rivalForm(g, "Lions Gibraltar", 4, "EVV", true, false, setOf(4))
        assertEquals("EVV", rf!!.dots)
        assertFalse(rf.stale)
        // sem as bolinhas, com a folga conhecida, a série de placares até a rodada 3 já é a atual
        val rf2 = FormRead.rivalForm(g, "Lions Gibraltar", 4, null, false, false, setOf(4))
        assertFalse(rf2!!.stale)
    }

    // cronômetro e apelido de treinador gravados como "jogo" saem do plano
    @Test fun junkGamesArePurged() {
        val j = JSONObject("""{"liga|26":{"5":{"a":{"h":"C Salih91","a":"5leandrozzy","gh":0,"ga":2,"n":1},"b":{"h":"FC Hound Dogs","a":"2h 44m 32s","gh":1,"ga":0,"n":1},"c":{"h":"Lynx","a":"Glacis United","gh":0,"ga":6,"n":3}}}}""")
        assertEquals(2, LeagueResults.purgeJunk(j, listOf("Salih91", "leandrozzy")))
        assertEquals(1, j.getJSONObject("liga|26").getJSONObject("5").length())
    }
}

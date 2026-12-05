package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class Round28Test {
    @Test fun decisivePromptCarriesPlanLimitsAndNoBc() {
        val p = Decisive.prompt(JSONObject().put("campos", JSONObject().put("rival.team", "X")), JSONObject().put("formation", "4-3-3 A"), Osm.allowedTackles("Rigoroso"), "Rigoroso")
        assertTrue(p.contains("4-3-3 A")); assertTrue(p.contains("[Cuidadoso]")); assertTrue(p.contains("Boss Coins"))
        assertTrue(p.contains("Pressão, Estilo e Temporização")); assertTrue(p.contains("rival.team"))
    }
    @Test fun decisivePromptWithoutPlanSaysSo() {
        assertTrue(Decisive.prompt(JSONObject(), null, listOf("Normal"), null).contains("ainda não gerada"))
    }
}

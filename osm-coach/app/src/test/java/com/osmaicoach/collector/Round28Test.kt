package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round28Test {
    private val plan = JSONObject().put("formation", "4-3-3 B").put("playStyle", "Jogo de passe").put("pressure", 58).put("mentality", 58).put("tempo", 65).put("marking", "À zona").put("offside", "Não").put("tackle", "Normal")
    private fun ev(raw: String?, allowed: List<String> = Osm.allowedTackles("Normal"), playable: (String) -> Boolean = { true }) =
        Decisive.evaluate(raw, plan, allowed, "Rival FC", 1, "teste") { c, v -> Decisive.validValue(c, v, allowed, playable) }

    @Test fun promptHasPlanLimitsAndNoBc() {
        val p = Decisive.prompt(JSONObject().put("campos", JSONObject().put("rival.team", "X")), plan, Osm.allowedTackles("Rigoroso"), "Rigoroso")
        assertTrue(p.contains("4-3-3 B")); assertTrue(p.contains("[Cuidadoso]")); assertTrue(p.contains("Boss Coins")); assertTrue(p.contains("Pressão, Estilo, Temporização"))
        assertTrue(Decisive.prompt(JSONObject(), null, listOf("Normal"), null).contains("NI"))
    }
    @Test fun slimDropsAgesMarketAndNicks() {
        val c = JSONObject().put("campos", JSONObject().put("rival.nick", "joao").put("rival.team", "X")).put("mercado_lido", org.json.JSONArray().put(1))
            .put("meu_elenco", org.json.JSONArray().put(JSONObject().put("nome", "A").put("pos", "GL").put("idade", 30).put("forca", 70).put("valor", "5M").put("treinando", "Não")))
        val s = Decisive.slim(c)
        assertFalse(s.has("mercado_lido")); assertFalse(s.getJSONObject("campos").has("rival.nick")); assertFalse(s.getJSONArray("meu_elenco").getJSONObject(0).has("idade"))
    }
    @Test fun invalidResponsesNeverBecomeRecommendation() {
        assertEquals(Decisive.Kind.INVALIDA, ev("texto solto sem json").kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"pressao","valor":180,"motivo":"x"}]}""").kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"formacao","valor":"9-1-0","motivo":"x"}]}""").kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"desarme","valor":"Extremo","motivo":"agressivo"}]}""", Osm.allowedTackles("Rigoroso")).kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"formacao","valor":"5-4-1 A","motivo":"x"}]}""", playable = { false }).kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"estilo","valor":30,"motivo":"faça um amistoso"}]}""").kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"xpto","valor":1,"motivo":"x"}]}""").kind)
        assertEquals(Decisive.Kind.INVALIDA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"pressao","valor":10,"motivo":"a"},{"campo":"estilo","valor":10,"motivo":"b"},{"campo":"temporizacao","valor":10,"motivo":"c"}]}""").kind)
    }
    @Test fun keepAndTechnicalTieAndValidAdjust() {
        assertEquals(Decisive.Kind.MANTENHA, ev("""{"veredito":"MANTER","motivo_geral":"ok","ajustes":[],"risco":"r"}""").kind)
        assertEquals(Decisive.Kind.MANTENHA, ev("""{"veredito":"AJUSTAR","ajustes":[{"campo":"pressao","valor":58,"motivo":"igual"}]}""").kind)   // sem mudança real
        val r = ev("""{"veredito":"AJUSTAR","motivo_geral":"rival forte no meio","ajustes":[{"campo":"pressao","valor":"65","motivo":"meio 78×88"},{"campo":"desarme","valor":"Agressivo","motivo":"árbitro permite"}],"risco":"cartões"}""", Osm.allowedTackles("Brando"))
        assertEquals(Decisive.Kind.AJUSTE, r.kind); assertEquals(2, r.changes.size)
        assertEquals("58", r.changes[0].atual); assertEquals("65", r.changes[0].sugerido)    // "atual" vem do plano do app, não da IA
        assertEquals("Normal", r.changes[1].atual)
    }
}

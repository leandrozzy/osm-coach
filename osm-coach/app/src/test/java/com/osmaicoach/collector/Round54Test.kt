package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Diagnóstico 12/12 13:40 (build 569): J30 do S3 sem Cruzeiro × Flamengo; 5 brasileiros do elenco não contados. */
class Round54Test {
    private fun row(l: String, r: String, y: Float, ln: String? = null, rn: String? = null) = listOfNotNull(
        Fx.line(l, 0.25f, y), Fx.line(r, 0.75f, y), ln?.let { Fx.line(it, 0.25f, y + 0.04f) }, rn?.let { Fx.line(it, 0.75f, y + 0.04f) })

    private fun screen(missingLeftName: Boolean): OcrResult {
        val lines = row("Vasco da Gama", "Chapecoense", 0.30f, "natan", "pebas") +
            (if (missingLeftName) listOf(Fx.line("Flamengo", 0.75f, 0.46f), Fx.line("UzMSasuke7", 0.25f, 0.50f))
             else row("EC Cruzeiro Belo Horizonte", "Flamengo", 0.46f, "UzMSasuke7", null)) +
            row("São Paulo", "Palmeiras", 0.62f, "jose", "reg")
        return Fx.ocr(*lines.toTypedArray())
    }

    @Test fun pendingRowWithLostNameUsesKnownNickname() {
        LeagueResults.nickHint = setOf(Txt.key("UzMSasuke7"))
        try {
            val withHint = LeagueResults.pendingPairs(screen(true), emptyList()).map { it.first to it.second }
            assertTrue(withHint.toString(), withHint.any { it.first == "UzMSasuke7" && it.second == "Flamengo" })
            LeagueResults.nickHint = emptySet()
            val without = LeagueResults.pendingPairs(screen(true), emptyList())
            assertTrue(without.none { it.second == "Flamengo" })      // sem apelido conhecido nada é inventado
        } finally { LeagueResults.nickHint = emptySet() }
    }

    @Test fun normalRowStillPairsByName() {
        LeagueResults.nickHint = setOf(Txt.key("UzMSasuke7"))
        try {
            val p = LeagueResults.pendingPairs(screen(false), emptyList())
            assertTrue(p.toString(), p.any { it.first == "EC Cruzeiro Belo Horizonte" && it.second == "Flamengo" })
            assertTrue(p.none { it.first == "UzMSasuke7" })
        } finally { LeagueResults.nickHint = emptySet() }
    }

    @Test fun leagueCountryFromNameOrFlagGroup() {
        assertEquals("br", SlotRules.leagueIso("Brasileirāo Uzm", null, emptyList(), null, null))
        assertNull(SlotRules.leagueIso("Liga dos Amigos", null, emptyList(), null, null))
        val nat = org.json.JSONObject().put("a", "WGGWYBWGG").put("b", "WGGWYBWGG").put("c", "GGGGBYGGG")
        val iso = org.json.JSONObject().put("a", "br").put("b", "br").put("c", "br")
        assertEquals("br", SlotRules.leagueIso("Copa X", "WGGWYBWGG", listOf("a", "b", "c"), nat, iso))
    }
}

class Round54bTest {
    @Test fun clubNameInsideBubbleMessageIsNotBubbleText() {
        Overlay.remember("● Jornada 30: 9 de 10 jogos — role mais: faltam Flamengo, EC Cruzeiro Belo Horizonte")
        assertFalse(Overlay.own("EC Cruzeiro Belo Horizonte"))
        assertFalse(Overlay.own("Flamengo"))
        assertTrue(Overlay.own("Jornada 30: 9 de 10 jogos — role mais: faltam Flamengo, EC Cruzeiro Belo Horizonte"))
    }
}

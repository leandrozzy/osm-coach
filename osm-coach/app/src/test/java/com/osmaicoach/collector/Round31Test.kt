package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class Round31Test {
    @Test fun cmpLabels() {
        assertEquals("MELHOR NO MODELO", Decisive.Cmp(30, 30, 40, 1.2, 40, 30, 30, 1.5).label)
        assertEquals("PIOR NO MODELO", Decisive.Cmp(40, 30, 30, 1.5, 30, 30, 40, 1.2).label)
        assertEquals("PRATICAMENTE IGUAL", Decisive.Cmp(40, 30, 30, 1.50, 40, 30, 30, 1.52).label)
    }

    @Test fun sourcesDefaultsAndRoundTrip() {
        val d = TipsSources.parse(null)
        assertEquals(listOf("oficial", "forum", "reddit"), d.map { it.id })
        val edited = d.filter { it.id != "reddit" }.map { if (it.id == "forum") TipsSources.Item(it.id, it.label, it.url, false, false) else it } +
            TipsSources.Item("c1", "", "https://exemplo.com/busca?q={q}", true, true)
        val back = TipsSources.parse(TipsSources.toJson(edited))
        assertEquals(listOf("oficial", "forum", "c1"), back.map { it.id })
        assertFalse(back.first { it.id == "forum" }.on)
        assertTrue(back.first { it.id == "oficial" }.on)
        assertEquals("exemplo.com", back.first { it.id == "c1" }.label)
        assertTrue(back.first { it.id == "c1" }.custom)
    }

    @Test fun sourceUrlValidation() {
        assertTrue(TipsSources.valid("https://osmcoach.com/tacticas?q={q}"))
        assertFalse(TipsSources.valid("http://osmcoach.com"))
        assertFalse(TipsSources.valid("https://a b.com/x"))
        assertFalse(TipsSources.valid("javascript:alert(1)"))
    }

    @Test fun customPageParse() {
        val html = "<html><head><title>Guia 4-3-3</title></head><body>" + "Contra 4-3-3 use Jogar pelas alas. ".repeat(10) + "</body></html>"
        val f = TipsSources.parsePage("https://x.com/g?q=1#a", "X", html)
        assertEquals(1, f.size)
        assertEquals("https://x.com/g", f[0].url)
        assertEquals("Guia 4-3-3", f[0].title)
        assertTrue(TipsSources.parsePage("https://x.com", "X", "<p>curto</p>").isEmpty())
    }

    @Test fun battleHeaderBoxNeedsVs() {
        val ok = Fx.ocr(Fx.line("vs", 0.5f, 0.2f), Fx.line("57", 0.4f, 0.2f), Fx.line("72", 0.6f, 0.2f))
        val b = BattleCrops.headerBoxes(ok)
        assertNotNull(b)
        assertTrue(b!!.first[1] < 0.2f && b.first[3] > 0.2f)
        assertNull(BattleCrops.headerBoxes(Fx.ocr(Fx.line("Plantel", 0.5f, 0.2f))))
    }
}

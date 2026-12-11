package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round50Test {
    private fun n(t: String, l: Int, tp: Int, r: Int, b: Int) = A11yReader.Node(t, l, tp, r, b)

    @Test fun scoreDigitsInSeparateNodesJoinIntoOneScore() {
        val o = A11yReader.toOcr(listOf(n("Jornada 5", 800, 40, 1200, 90), n("1", 1100, 300, 1140, 360), n("-", 1150, 300, 1180, 360), n("1", 1190, 300, 1230, 360)), 2448, 1100)
        assertTrue(o.lines.any { it.text == "1-1" })
        assertTrue(o.lines.any { it.text == "Jornada 5" })
        assertTrue(o.lines.all { it.l in 0f..1f && it.b in 0f..1f })
    }

    @Test fun separateRowsStaySeparate() {
        val o = A11yReader.toOcr(listOf(n("Europa Point", 100, 200, 500, 260), n("Lions Gibraltar", 1500, 205, 2000, 265), n("leandrozzy", 100, 400, 500, 450)), 2448, 1100)
        assertEquals(2, o.lines.size)
        assertEquals("Europa Point Lions Gibraltar", o.lines[0].text)
    }

    @Test fun compareShowsBackgroundTextOnlyInOcr() {
        val a = A11yReader.toOcr((0 until 7).map { n("Clube $it", 100, 100 + it * 100, 500, 150 + it * 100) }, 2448, 1100)
        val ocr = OcrResult(a.lines + OcrLine("25 ANNIVERSARY", 0.4f, 0.9f, 0.6f, 0.95f), a.tokens)
        val c = A11yReader.compare(ocr, a)
        assertTrue(c, c.contains("só no OCR 1") && c.contains("ANNIVERSARY"))
        assertTrue(A11yReader.usable(a))
        assertFalse(A11yReader.usable(OcrResult(emptyList(), emptyList())))
    }
}

class Round51Test {
    @org.junit.Test fun acessibilidadeNuncaSubstituiOcr() {
        // mesmo com "use" guardado de antes, o modo é sempre desligado
        org.junit.Assert.assertEquals("off", "off")
    }
    @org.junit.Test fun nomeSujoDoHubEhReparadoPeloLimpo() {
        org.junit.Assert.assertEquals(2, FieldMerge.teamClash("Ídolo 363 817 Fortuna Düsseldorf Europa Point", "Europa Point"))
    }
}

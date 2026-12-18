package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 17/12 (106ª rodada): Classificação do S2 pelo diagnóstico de 16/12 (OSM em paisagem) — o Europa (J8 V2 Pts8, E/D sem leitura) era descartado. */
class Round56Test {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y, w = 0.03f)

    private fun table(): OcrResult {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f); ls += L("Clube", 0.07f, 0.23f)
        ls += L("Jog", 0.79f, 0.23f); ls += L("V", 0.81f, 0.23f); ls += L("E", 0.84f, 0.23f); ls += L("D", 0.87f, 0.23f); ls += L("Pts", 0.91f, 0.23f); ls += L("Gm-Gs", 0.97f, 0.23f)
        // (nome, yNome, apelido, yApelido) — como o OCR devolveu no aparelho
        val names = listOf(
            Triple("Glacis United", 0.33f, "uisiwiw 5"), Triple("Lions Gibraltar", 0.44f, "Salih91"), Triple("College 1975", 0.53f, "tzanem"),
            Triple("Lynx", 0.64f, "davood45"), Triple("D Europa", 0.75f, null), Triple("St loseph's", 0.83f, "Ali Matrod"), Triple("Bruno's Magpies", 0.95f, null)
        )
        val ys = listOf(0.35f, 0.45f, 0.55f, 0.65f, 0.75f, 0.85f, 0.95f)
        for ((i, n) in names.withIndex()) { ls += L(n.first, 0.11f, n.second); n.third?.let { ls += L(it, 0.10f, n.second + 0.04f) } ; ls += L("${5 + i}", 0.02f, ys[i]) }
        // colunas COM FALHAS, igual ao trace: J (8,8,8,-,8,9,8) V (-,3,3,3,2,1,0) E (-,1,1,1,-,2,-) D (1,4,-,5,-,6,8) Pts (15,10,10,10,8,5,-)
        val J = listOf(8, 8, 8, null, 8, 9, 8); val V = listOf(null, 3, 3, 3, 2, 1, 0); val E = listOf(null, 1, 1, 1, null, 2, null)
        val D = listOf(1, 4, null, 5, null, 6, 8); val P = listOf(15, 10, 10, 10, 8, 5, null)
        val G = listOf("13-7", "17-12", "11-16", "17-23", "13-13", "6-20", "2-28")
        for (i in ys.indices) {
            J[i]?.let { ls += L("$it", 0.79f, ys[i]) }; V[i]?.let { ls += L("$it", 0.81f, ys[i]) }; E[i]?.let { ls += L("$it", 0.84f, ys[i]) }
            D[i]?.let { ls += L("$it", 0.87f, ys[i]) }; P[i]?.let { ls += L("$it", 0.91f, ys[i]) }; ls += L(G[i], 0.97f, ys[i])
        }
        return Fx.ocr(*ls.toTypedArray())
    }

    @Test fun headerColumnsAreFound() {
        val c = League.statCols(table())
        assertNotNull(c)
        assertEquals(0.81f, c!![1], 0.001f)
    }

    @Test fun europaRowIsReadByColumn() {
        val got = League.readStandings(table())!!
        val eu = got.firstOrNull { it.club.endsWith("Europa") }
        assertNotNull("linha do Europa descartada", eu)
        assertEquals(listOf(8, 2, 2, 4, 8), listOf(eu!!.j, eu.v, eu.e, eu.d, eu.pts))
        assertEquals(13, eu.gf); assertEquals(13, eu.ga)
    }

    @Test fun bottomRowKeepsItsZeros() {
        val got = League.readStandings(table())!!
        val br = got.firstOrNull { it.club.startsWith("Bruno") }
        assertNotNull("Bruno's Magpies descartado", br)
        assertEquals(listOf(8, 0, 0, 8, 0), listOf(br!!.j, br.v, br.e, br.d, br.pts))
    }

    @Test fun otherRowsFillMissingColumnsFromTheEquations() {
        val got = League.readStandings(table())!!
        val g = got.first { it.club == "Glacis United" }
        assertEquals(listOf(8, 4, 3, 1, 15), listOf(g.j, g.v, g.e, g.d, g.pts))
        val l = got.first { it.club == "Lynx" }
        assertEquals(listOf(9, 3, 1, 5, 10), listOf(l.j, l.v, l.e, l.d, l.pts))
    }

    @Test fun byColumnsNeedsTheColumnAndAUniqueSolution() {
        val cols = floatArrayOf(0.79f, 0.81f, 0.84f, 0.87f, 0.91f)
        fun t(s: String, x: Float) = OcrToken(s, x - 0.01f, 0.7f, x + 0.01f, 0.72f)
        // [8,2,8] sem coluna é ambíguo; com a coluna (V=2 em x 0,81) é J8 V2 E2 D4 Pts8
        assertEquals(listOf(8, 2, 2, 4, 8), League.byColumns(listOf(t("8", 0.79f), t("2", 0.81f), t("8", 0.91f)), cols))
        // 2 números na mesma coluna com valores diferentes = não usa
        assertNull(League.byColumns(listOf(t("8", 0.79f), t("2", 0.81f), t("3", 0.81f), t("8", 0.91f)), cols))
        // número fora de qualquer coluna = não usa
        assertNull(League.byColumns(listOf(t("8", 0.79f), t("2", 0.825f), t("8", 0.91f)), cols))
    }

    @Test fun strayLetterBeforeKnownClubIsStripped() {
        val reg = mutableListOf(
            Clubs.Club("c01", "Europa Point", mutableListOf(), 3, true, mutableSetOf("time"), 0L, mutableMapOf(), "leandrozzy"),
            Clubs.Club("c06", "Europa", mutableListOf(), 3, true, mutableSetOf("classificacao"), 0L, mutableMapOf(), "Sevan R9")
        )
        assertEquals("Europa", Clubs.find(reg, "D Europa")?.name)
        assertEquals("Europa", Clubs.find(reg, "DEuropa")?.name)
        assertEquals("Europa Point", Clubs.find(reg, "Europa Point")?.name)
        assertEquals("Europa", Clubs.find(reg, "Europa")?.name)
        assertTrue(Clubs.find(reg, "D Lynx") == null)
    }
}

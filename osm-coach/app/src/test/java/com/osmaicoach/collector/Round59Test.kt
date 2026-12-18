package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Lote 18/12 — Classificação: colunas contraditórias não caem no método antigo; controle positivo J8/V2/Pts8 continua completando. */
class Round59Test {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y, w = 0.03f)

    private fun table(europa: List<String?>): OcrResult {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Clube", 0.07f, 0.23f)
        ls += L("Jog", 0.79f, 0.23f); ls += L("V", 0.81f, 0.23f); ls += L("E", 0.84f, 0.23f); ls += L("D", 0.87f, 0.23f); ls += L("Pts", 0.91f, 0.23f)
        ls += L("Glacis United", 0.11f, 0.33f); ls += L("uisiwiw 5", 0.10f, 0.37f); ls += L("5", 0.02f, 0.35f)
        listOf("8", "4", "3", "1", "15").forEachIndexed { i, s -> ls += L(s, listOf(0.79f, 0.81f, 0.84f, 0.87f, 0.91f)[i], 0.35f) }
        ls += L("13-7", 0.97f, 0.35f)
        ls += L("Europa", 0.11f, 0.75f); ls += L("6", 0.02f, 0.75f)
        europa.forEachIndexed { i, s -> if (s != null) ls += L(s, listOf(0.79f, 0.81f, 0.84f, 0.87f, 0.91f)[i], 0.75f) }
        ls += L("13-13", 0.97f, 0.75f)
        return Fx.ocr(*ls.toTypedArray())
    }

    @Test fun contradictoryColumnsAreNotWrittenAsPts8() {
        // J8 V2 E2 D4 e Pts 9 (o certo seria 8): colunas se contradizem → linha descartada, nunca "J8…Pts8" gravado como leitura atual
        val got = League.readStandings(table(listOf("8", "2", "2", "4", "9")))!!
        assertNull(got.firstOrNull { it.club == "Europa" })
        assertNotNull(got.firstOrNull { it.club == "Glacis United" })   // outras linhas intactas
    }

    @Test fun positiveControlStillCompletesEandD() {
        val got = League.readStandings(table(listOf("8", "2", null, null, "8")))!!
        val eu = got.first { it.club == "Europa" }
        assertEquals(listOf(8, 2, 2, 4, 8), listOf(eu.j, eu.v, eu.e, eu.d, eu.pts))
    }

    @Test fun fullConsistentRowIsKept() {
        val got = League.readStandings(table(listOf("8", "2", "2", "4", "8")))!!
        assertEquals(8, got.first { it.club == "Europa" }.pts)
    }
}

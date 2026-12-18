package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Round43Test {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y)

    // última linha cortada no rodapé: "0V 4E 0D" com gols 2×11 não existe (sem derrota não se sofre mais gols que se marca) — desde a 95ª rodada a linha é CONSERTADA pelos gols (0V 0E 4D), as outras ficam
    @Test fun lastRowWithImpossibleGoalsIsRepaired() {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f); ls += L("Valor do plantel", 0.21f, 0.13f)
        val rows = listOf(listOf(4, 3, 0, 1, 9), listOf(4, 1, 1, 2, 4), listOf(4, 0, 4, 0, 4))
        val goals = listOf("9-3", "5-6", "2-11")
        val names = listOf("FC Hound Dogs", "Lynx", "Bruno's Magpies")
        for (i in rows.indices) { val y = 0.35f + i * 0.1f
            ls += L("${1 + i}", 0.02f, y); ls += L(names[i], 0.12f, y)
            rows[i].forEachIndexed { k, n -> ls += L("$n", 0.70f + k * 0.034f, y) }
            ls += L(goals[i], 0.97f, y) }
        val got = League.readStandings(Fx.ocr(*ls.toTypedArray()))!!
        // auditoria 544–566: pontos NUNCA são inventados pelos gols; a linha contraditória é descartada (a tabela fica incompleta)
        assertTrue(got.none { it.club.startsWith("Bruno") })
        assertEquals(2, got.size)
    }

    // rolagem viva herda o contexto; sem cabeçalho recente não herda
    @Test fun sessionInheritanceWindow() {
        val s = LeagueResults.Session()
        s.slot = 1; s.at = 1_000L; s.hdrAt = 1_000L; s.eid = "e"
        assertTrue(s.fresh(1, 30_000L, "e"))
        assertEquals(false, s.fresh(2, 30_000L, "e"))
        assertEquals(false, s.fresh(1, 200_000L, "e"))
    }
}

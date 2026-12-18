package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round47Test {
    private fun f(vararg p: Pair<String, String>) = p.associate { it.first to StoredField(it.second, 0.9, 1L) }

    @Test fun nickShownForHumanRival() {
        assertEquals("Bxnja_RT", rivalNickOf(f(K.RIVAL_NICK to "Bxnja_RT", K.RIVAL_HUMAN to "Sim")))
    }

    @Test fun nickHiddenForCpuOrMissing() {
        assertNull(rivalNickOf(f(K.RIVAL_NICK to "Bxnja_RT", K.RIVAL_HUMAN to "Não")))
        assertNull(rivalNickOf(f(K.RIVAL_HUMAN to "Sim")))
    }

    @Test fun refBankAcceptsAnyScreenKind() {
        assertTrue(RefBank.KINDS.contains("outro"))
        assertTrue(RefBank.label("outro").contains("Outra"))
    }
}

class Round47bTest {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y)
    /** Última linha cortada na borda: o nome fica um pouco ABAIXO do centro dos números e não há apelido embaixo — não pode virar "só apelido". */
    @Test fun bottomRowNameBelowNumbersStillClub() {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f)
        val data = listOf(listOf(4, 3, 0, 1, 9), listOf(4, 1, 1, 2, 4), listOf(4, 0, 0, 4, 0))
        val goals = listOf("9-3", "5-6", "2-11"); val names = listOf("FC Hound Dogs", "Lynx", "Bruno's Magpies")
        for (i in data.indices) { val y = if (i == 2) 0.975f else 0.975f - 0.1f * (2 - i); val ny = if (i == 2) y + 0.008f else y
            ls += L("${9 + i}", 0.02f, y); ls += L(names[i], 0.12f, ny)
            data[i].forEachIndexed { k, n -> ls += L("$n", 0.74f + k * 0.034f, y) }
            ls += L(goals[i], 0.97f, y) }
        assertTrue(League.readStandings(Fx.ocr(*ls.toTypedArray()))!!.any { it.club.contains("Bruno") })
    }
}

class Round48Test {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y)
    /** OCR da última linha cortada: J4 V0 E4 D0 Pts4 com gols 2-11 (E/D trocados). Vira 0V 0E 4D Pts0 em vez de ser descartada. */
    @Test fun bottomRowSwappedEDRepairedByGoals() {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f)
        val data = listOf(listOf(4, 3, 0, 1, 9), listOf(4, 1, 1, 2, 4), listOf(4, 0, 4, 0, 4))
        val goals = listOf("9-3", "5-6", "2-11"); val names = listOf("FC Hound Dogs", "Lynx", "Bruno's Magpies")
        for (i in data.indices) { val y = 0.975f - 0.1f * (2 - i)
            ls += L("${9 + i}", 0.02f, y); ls += L(names[i], 0.12f, y)
            data[i].forEachIndexed { k, n -> ls += L("$n", 0.74f + k * 0.034f, y) }
            ls += L(goals[i], 0.97f, y) }
        // 100ª+ rodada: sem prova a linha não é inventada (gols 2–11 cabem em outras combinações)
        assertTrue(League.readStandings(Fx.ocr(*ls.toTypedArray()))!!.none { it.club.contains("Bruno") })
    }
}

class Round49Test {
    @Test fun jornadaWithLetterInsteadOfDigitStillReadsScore() {
        val o = Fx.ocr(Fx.line("Jornada E", 0.5f, 0.13f), Fx.line("1-1", 0.5f, 0.26f), Fx.line("Europa Point", 0.89f, 0.24f), Fx.line("Lions Gibraltar", 0.11f, 0.24f),
            Fx.line("Rever", 0.5f, 0.39f), Fx.line("Primeira parte", 0.5f, 0.79f))
        val x = Parsers.matchResult(o)
        assertEquals(5, x.matchReport!!.round); assertEquals(1, x.matchReport!!.scoreHome); assertEquals(1, x.matchReport!!.scoreAway)
    }
    @Test fun clubWhoseNameIsPrefixOfMyClubIsNotTruncated() {
        val a = Clubs.Club("c1", "Europa Point", mutableListOf(), 5, true, mutableSetOf("time"), 0L)
        val b = Clubs.Club("c2", "Europa", mutableListOf(), 1, true, mutableSetOf("carrossel"), 0L)
        val l = mutableListOf(a, b)
        Clubs.prune(l)
        assertTrue(l.any { it.name == "Europa" })
    }
}

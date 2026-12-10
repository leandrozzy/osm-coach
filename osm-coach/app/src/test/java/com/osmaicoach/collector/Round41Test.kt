package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round41Test {
    // tela de campo/tática (cartões lado a lado) não tem a barra "Casa … Fora": não é Resultados
    @Test fun fieldScreenIsNotResults() {
        val o = Fx.ocr(Fx.line("4-3-3 A", 0.06f, 0.15f), Fx.line("9 TREZEGUET", 0.34f, 0.28f), Fx.line("19 SAINT-MAXIMIN", 0.66f, 0.28f), Fx.line("Condição", 0.05f, 0.94f))
        assertFalse(ResultsIngest.hasResultsBar(o))
    }

    @Test fun resultsBarIsRecognized() {
        val o = Fx.ocr(Fx.line("Casa", 0.03f, 0.10f), Fx.line("Jornada 5", 0.50f, 0.10f), Fx.line("Fora", 0.97f, 0.10f))
        assertTrue(ResultsIngest.hasResultsBar(o))
    }

    // cronômetro do treino com dígito lido como letra ("5ls" = 51s)
    @Test fun trainingTimerWithGarbledDigit() {
        assertEquals(31 * 60 + 51L, Parsers.timerSecs("31m 51s"))
        assertEquals(31 * 60 + 51L, Parsers.timerSecs("31m 5ls"))
        assertEquals(31 * 60 + 51L, Parsers.timerSecs("3lm 51s"))
    }
}

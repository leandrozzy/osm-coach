package com.osmaicoach.collector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Diagnóstico 15/12 (S3, J33, RB Bragantino 2×0 Flamengo): minuto sem apóstrofo e nome do autor sob o cabeçalho. */
class Round55Test {
    @Test fun page1MinutesWithoutApostropheAreRead() {
        val o = Fx.ocr(
            Fx.line("Jornada 33", 0.5f, 0.13f, 0.1f), Fx.line("2-0", 0.5f, 0.26f, 0.05f), Fx.line("Rever", 0.5f, 0.39f, 0.06f),
            Fx.line("Red Bull Bragantino", 0.13f, 0.24f, 0.2f), Fx.line("Flamengo", 0.90f, 0.26f, 0.1f),
            Fx.line("Primeira parte", 0.5f, 0.79f, 0.1f),
            Fx.line("29", 0.5f, 0.87f, 0.02f), Fx.line("3. Cresswel", 0.07f, 0.85f, 0.08f), Fx.line("Assistência.:..", 0.08f, 0.90f, 0.08f),
            Fx.line("40", 0.5f, 0.97f, 0.02f), Fx.line("9. Pedro", 0.94f, 0.95f, 0.06f), Fx.line("Tíhia n", 0.93f, 0.99f, 0.06f)
        )
        val ev = Parsers.matchResult(o).matchReport!!.events
        assertTrue(ev.toString(), ev.any { it.startsWith("29' (casa) gol de Cresswel") })
        assertFalse(ev.toString(), ev.any { it.startsWith("?'") })
    }

    @Test fun page2HiddenAuthorIsNotTheAssistLine() {
        val o = Fx.ocr(
            Fx.line("10", 0.02f, 0.99f, 0.02f), Fx.line("Assistência...", 0.08f, 0.12f, 0.08f), Fx.line("8. Comesaña", 0.07f, 0.44f, 0.08f), Fx.line("Assistênci..", 0.08f, 0.49f, 0.08f),
            Fx.line("29'", 0.5f, 0.10f, 0.02f), Fx.line("40", 0.5f, 0.20f, 0.02f), Fx.line("40'", 0.5f, 0.30f, 0.02f),
            Fx.line("Segunda parte", 0.5f, 0.38f, 0.1f), Fx.line("54", 0.5f, 0.46f, 0.02f), Fx.line("81'", 0.5f, 0.56f, 0.02f),
            Fx.line("Homem do jogo", 0.5f, 0.65f, 0.1f), Fx.line("Comesaña", 0.5f, 0.73f, 0.08f)
        )
        val ev = Parsers.matchResult(o).matchReport!!.events
        assertTrue(ev.toString(), ev.any { it.startsWith("54' (casa) gol de Comesaña") })
        assertFalse(ev.toString(), ev.any { it.contains("gol de Assist") })
        assertTrue(ev.toString(), ev.any { it.startsWith("29' (casa) gol (autor não lido)") })
    }

    @Test fun plainNumbersOnNotesPageAreNotMinutes() {
        val o = Fx.ocr(
            Fx.line("Segunda parte", 0.5f, 0.05f, 0.1f),
            Fx.line("7", 0.5f, 0.30f, 0.02f), Fx.line("6", 0.5f, 0.40f, 0.02f),
            Fx.line("Estatísticas do jogo", 0.5f, 0.50f, 0.1f), Fx.line("8", 0.5f, 0.70f, 0.02f)
        )
        val ev = Parsers.matchResult(o).matchReport?.events ?: emptyList()
        assertTrue(ev.toString(), ev.none { it.startsWith("8'") })
    }
}

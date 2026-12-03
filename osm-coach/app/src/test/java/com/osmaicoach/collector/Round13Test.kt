package com.osmaicoach.collector

import org.junit.Assert.assertTrue
import org.junit.Test

/** Print real (RB Bragantino 5×1 Corinthians, 02/12): todos os gols dos dois lados precisam sair dos eventos. */
class Round13Test {
    private fun y(px: Int) = px / 880f
    @Test fun allGoalsAreReadFromScrolledEventPages() {
        val o = Fx.ocr(
            Fx.line("Primeira parte", 0.5f, y(697) - 0.9f + 0.9f, 0.1f),
            Fx.line("17'", 0.5f, y(160), 0.02f), Fx.line("61. Dieguinho", 0.93f, y(139), 0.08f), Fx.line("Assistênci...", 0.93f, y(182), 0.1f),
            Fx.line("22'", 0.5f, y(248), 0.02f), Fx.line("10. Andrés", 0.94f, y(228), 0.06f), Fx.line("Entorse do...", 0.93f, y(270), 0.08f),
            Fx.line("24'", 0.5f, y(425), 0.02f), Fx.line("3. Bartesaghi", 0.94f, y(404), 0.08f), Fx.line("Tirar a bola de um apanha-bolas", 0.89f, y(447), 0.2f),
            Fx.line("37'", 0.5f, y(513), 0.02f), Fx.line("26. Christie", 0.06f, y(492), 0.07f), Fx.line("Assistênci...", 0.055f, y(535), 0.06f),
            Fx.line("42'", 0.5f, y(601), 0.02f), Fx.line("27. Luis Henrique", 0.08f, y(601), 0.09f),
            Fx.line("Segunda parte", 0.5f, y(673), 0.1f),
            Fx.line("59'", 0.5f, y(745), 0.02f), Fx.line("10. Demirovic", 0.07f, y(724), 0.07f), Fx.line("Assistência...", 0.06f, y(767), 0.08f),
            Fx.line("78'", 0.5f, y(833), 0.02f), Fx.line("4. João Pedro Tchoca", 0.9f, y(812), 0.1f), Fx.line("24....", 0.94f, y(855), 0.03f)
        )
        val ev = Parsers.matchResult(o).matchReport!!.events
        println(ev)
        assertTrue(ev.toString(), ev.any { it.startsWith("37' (casa) gol de Christie") })
        assertTrue(ev.toString(), ev.any { it.startsWith("17' (visitante) gol de Dieguinho") })
        assertTrue(ev.toString(), ev.any { it.startsWith("59' (casa) gol de Demirovic") })
    }

    @Test fun ballParenthesisPrefixIsNotPartOfTheName() {
        val o = Fx.ocr(
            Fx.line("Primeira parte", 0.5f, 0.02f, 0.1f),
            Fx.line("42'", 0.5f, y(601), 0.02f), Fx.line("( 27. Luis Henrique", 0.08f, y(601), 0.09f)
        )
        val ev = Parsers.matchResult(o).matchReport!!.events
        assertTrue(ev.toString(), ev.any { it.contains("Luis Henrique") && !it.contains("(  ") && !it.contains("27.") })
    }
}

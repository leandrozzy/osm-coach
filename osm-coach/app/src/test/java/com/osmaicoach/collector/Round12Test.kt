package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Mesma liga e mesmo clube recomeçando: só a rodada volta ao começo. */
class Round12Test {
    @Test fun restartDetectedWhenRoundsGoBackToTheStart() {
        assertTrue(Fixtures.seasonRestarted(2, 41))      // print do usuário: nova liga do Fortuna Düsseldorf, indo para a jornada 3
        assertTrue(Fixtures.seasonRestarted(0, 5))
        assertTrue(Fixtures.seasonRestarted(6, 11))
    }

    @Test fun normalProgressOrReadingGlitchesDoNotRestart() {
        assertFalse(Fixtures.seasonRestarted(15, 14))    // rodada avançando
        assertFalse(Fixtures.seasonRestarted(14, 41))    // leitura trocada ("41" lido como "14"): não é começo de temporada
        assertFalse(Fixtures.seasonRestarted(3, 5))      // diferença pequena: não arquiva por 1-2 jogos
        assertFalse(Fixtures.seasonRestarted(7, 30))     // acima do início da temporada
    }
}

package com.osmaicoach.collector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round40Test {
    // o nome real errado da Base ("CE Europa") não pode dar o escudo de "Europa Point"
    @Test fun wrongRealNameIsNotAcceptedForCrest() {
        assertFalse(CrestWeb.sameClub("Europa Point", "CE Europa"))
        assertFalse(CrestWeb.coversTokens("Europa Point", "CE Europa"))
    }

    // OCR trocou letra, mas nenhuma palavra sumiu: o nome real da Base ainda serve
    @Test fun garbledLettersStillCovered() {
        assertTrue(CrestWeb.coversTokens("Wyersar Point", "Weyersar Point FC"))
        assertTrue(CrestWeb.coversTokens("Esporte Clube Bahia", "Bahia"))
    }

    // "Dia de descanso" (folga da rodada, liga com nº ímpar de clubes) nunca é clube
    @Test fun restDayIsNotAClub() {
        assertTrue(LeagueResults.junkName("Dia de descanso"))
    }
}

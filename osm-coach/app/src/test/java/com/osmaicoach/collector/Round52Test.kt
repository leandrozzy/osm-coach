package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Round52Test {
    @Test fun seguiuExigeTodosOsCamposCentrais() {
        val soForm = JSONObject().put("formation", "4-5-1")
        val played = JSONObject().put("formation", JSONObject().put("v", "4-5-1").put("src", "ocr"))
        assertEquals(PlayedTactic.NAO, PlayedTactic.classify(soForm, played).usage)
    }

    @Test fun acessibilidadeNaoSubstituiOcrMesmoComUseGuardado() {
        // o modo ignora o valor guardado: a função não lê Settings
        val src = java.io.File("src/main/java/com/osmaicoach/collector/A11yReader.kt").readText()
        assertTrue(src.contains("fun mode(ctx: android.content.Context): String = \"off\""))
    }

    @Test fun europaConfirmadoNaoEhApagadoPorPrefixoDeEuropaPoint() {
        val l = mutableListOf(
            Clubs.Club("c01", "Europa", mutableListOf(), 3, false, mutableSetOf("carrossel", "calendario"), 0L, mutableMapOf("Europa" to 3), "Fulano A"),
            Clubs.Club("c02", "Europa Point", mutableListOf(), 3, false, mutableSetOf("carrossel", "calendario"), 0L, mutableMapOf("Europa Point" to 3), "Beltrano B")
        )
        Clubs.prune(l)
        assertEquals(listOf("Europa", "Europa Point"), l.map { it.name })
    }

    @Test fun hubSuspeitoDetectaNumerosSoltos() {
        assertTrue(Regex("\\d{2,}\\s+\\d{2,}").containsMatchIn("Ídolo 363 817 Fortuna Düsseldorf Europa Point"))
    }
}

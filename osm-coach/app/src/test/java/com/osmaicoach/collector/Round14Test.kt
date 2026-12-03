package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prompt de vídeo do Flow: estrutura aprovada, 15 s, narração exata e regras de segurança do vídeo. */
class Round14Test {
    private val narr = "Batalha de Grupos! Pela oitava rodada da liga, o KF Laçi visita o Egnatia. Vice-líder e com vantagem no meio-campo, o Laçi vai com garra em busca da vitória!"
    private fun piece() = ArtsVideo.Piece(
        "uma partida fictícia simulada",
        listOf("BATALHA DE GRUPOS\nLIGA — RODADA 8", "EGNATIA × KF LAÇI", "Força geral: 81 × 75."),
        Triple("abertura no estádio.", "gráficos animados.", "destaque e encerramento."), listOf(narr), "bandeiras genéricas e luzes nas cores do clube"
    )

    @Test fun promptKeepsApprovedStructureAndRules() {
        val p = ArtsVideo.render(piece(), narr)
        assertTrue(p.startsWith("Crie um vídeo cinematográfico de 15 segundos"))
        assertTrue(p.contains("NARRAÇÃO EXATA EM PORTUGUÊS DO BRASIL:\n\"$narr\""))
        assertTrue(p.contains("00–04 segundos:") && p.contains("04–10 segundos:") && p.contains("10–15 segundos:"))
        assertTrue(p.contains("Formato vertical 9:16. Duração máxima de 15 segundos"))
        assertTrue(p.contains("sem escudos, logotipos ou uniformes oficiais"))
        assertTrue(p.contains("jogo de gerenciamento de futebol"))
        assertNull(ArtsVideo.validate(p, narr))
    }

    @Test fun validatorRejectsLongNarrationBannedWordsAndLongDuration() {
        val p = ArtsVideo.render(piece(), narr)
        assertEquals("narração longa", ArtsVideo.validate(p, (1..40).joinToString(" ") { "palavra" }))
        assertNotNull(ArtsVideo.validate(p, "O time é o favorito."))
        assertNotNull(ArtsVideo.validate(p.replace("15 segundos", "30 segundos"), narr))
        assertNotNull(ArtsVideo.validate("sem seção", narr))
    }

    @Test fun narrationOfApprovedExampleFitsInFifteenSeconds() {
        assertTrue(ArtsVideo.words(narr) in 20..35)
    }
}

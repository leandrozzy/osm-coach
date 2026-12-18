package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 18/12 (107ª rodada): rebaixamento UZM só na liga Uzm; lição de 1 jogo da IA não tira formação boa; mensagem de erro do GitHub legível. */
class Round57Test {
    private fun prior(form: Map<String, HumanPrior.G>, style: Map<String, HumanPrior.G> = emptyMap()) =
        HumanPrior.Prior(1.3, 40, "t", form, style, emptyMap())

    @Test fun rebaixamentoSoNaLigaUzm() {
        assertTrue(Relegation.appliesTo("Brasileirāão Uzm"))
        assertTrue(Relegation.appliesTo("Brasileirão UZM"))
        assertFalse(Relegation.appliesTo("Gibraltar"))
        assertFalse(Relegation.appliesTo("Alemanha, 3° Divisão"))
        assertFalse(Relegation.appliesTo("Batalha De Grupos"))
        assertFalse(Relegation.appliesTo(null))
    }

    @Test fun licaoDeUmJogoNaoTiraFormacaoQueOsNumerosAprovam() {
        // S4 de 18/12: lição "evite 4-3-3" (qualquer estilo) depois de 1 vitória de 4-5-1; 4-3-3 tem 27 jogos acima do esperado
        val p = prior(mapOf("4-3-3" to HumanPrior.G(27, 2.2, 0.35), "4-5-1" to HumanPrior.G(3, 2.0, -0.5)))
            .withLesson(HumanPrior.Lesson(5, listOf(Pair("4-3-3", null)), listOf(Pair("4-5-1", "Jogo de passe")), "Mantenha 4-5-1"))
        assertFalse("4-3-3 não pode ser filtrado pela lição", HumanPrior.avoidsFormation(p, "4-3-3 A"))
        assertTrue("lição contradita é descartada", p.lessonAvoid.isEmpty())
        assertTrue(p.lessonText.contains("ignorada"))
        // formação que os números condenam continua evitada
        val q = HumanPrior.Prior(1.3, 40, "t", mapOf("4-5-1" to HumanPrior.G(5, 0.4, -0.8)), emptyMap(), emptyMap(), avoidForm = setOf("4-5-1"))
        assertTrue(HumanPrior.avoidsFormation(q, "4-5-1"))
    }

    @Test fun licaoSemDadoContrarioContinuaComoPesoMasNuncaFiltra() {
        val p = prior(mapOf("4-3-3" to HumanPrior.G(1, 1.0, 0.0)))
            .withLesson(HumanPrior.Lesson(5, listOf(Pair("4-3-3", null)), emptyList(), "evite"))
        assertFalse(HumanPrior.avoidsFormation(p, "4-3-3 A"))   // filtro duro só pelos números
        assertTrue(HumanPrior.bonus(p, "4-3-3 A", "Jogo de passe", 50) < 0.0)   // mas pesa na nota
    }

    @Test fun erroHtmlDoGitHubViraTextoCurto() {
        val html = "<html>\n <head>\n  <meta content=\"origin\" name=\"referrer\">\n  <title>Bad request &middot; GitHub</title>\n  <me"
        val m = DiagGit.shortMsg(html)
        assertTrue(m, m.contains("Bad request · GitHub"))
        assertFalse(m.contains("<"))
        assertEquals("File too large", DiagGit.shortMsg("{\"message\":\"File too large\"}"))
    }
}

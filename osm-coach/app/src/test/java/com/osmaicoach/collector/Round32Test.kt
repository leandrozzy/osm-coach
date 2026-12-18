package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Round32Test {
    private val allowed = Osm.TACKLES
    private fun v(campo: String, x: Any?) = Decisive.validValue(campo, x, allowed) { true }

    @Test fun validacaoRecusaFormacaoForaDoCatalogoENumeroGigante() {
        assertNull(v("formacao", "4-3-3 D"))
        assertNotNull(v("formacao", "4-3-3 A"))
        assertNull(v("pressao", 4294967346L))   // 2^32 + 50 não pode virar 50
        assertEquals("50", v("pressao", 50))
        assertNull(v("pressao", 50.5))
        assertNull(v("pressao", 101))
    }

    @Test fun medidasSeparadasNaoDeclaramVencedorEmConflito() {
        // 40V 40E 20D = 1,60 pts × 45V 15E 40D = 1,50 pts: vence mais, mas perde mais e rende menos pontos
        val c = Decisive.Cmp(40, 40, 20, 1.60, 45, 15, 40, 1.50)
        assertFalse(c.better); assertFalse(c.worse); assertTrue(c.mixed)
        assertEquals("DEPENDE DO OBJETIVO", c.label)
        assertEquals("MELHOR NO MODELO", Decisive.Cmp(30, 30, 40, 1.2, 40, 30, 30, 1.5).label)
        assertEquals("PIOR NO MODELO", Decisive.Cmp(40, 30, 30, 1.5, 30, 30, 40, 1.2).label)
    }

    @Test fun impressaoDaTaticaMudaComQualquerCampoDaConsulta() {
        val p = JSONObject().put("formation", "4-3-3 A").put("pressure", 60).put("rival", "Rival A").put("matchAt", 1000L)
        val q = JSONObject(p.toString()).put("pressure", 50)
        val r = JSONObject(p.toString()).put("rival", "Rival B")
        assertNotEquals(Decisive.stamp(p), Decisive.stamp(q))
        assertNotEquals(Decisive.stamp(p), Decisive.stamp(r))
        assertEquals(Decisive.stamp(p), Decisive.stamp(JSONObject(p.toString())))
    }

    @Test fun jogoConfirmadoNaCopaNaoSaiPorCoincidirComALiga() {
        val e = { n: Int -> JSONObject().put("h", "Alfa FC").put("a", "Beta FC").put("gh", 1).put("ga", 0).put("n", n).put("at", 1L) }
        val lres = JSONObject()
            .put("liga", JSONObject().put("3", JSONObject().put("a", e(1))))
            .put("copa|liga", JSONObject().put("2", JSONObject().put("a", e(3)).put("b", e(1).put("h", "X").put("a", "Y")).put("c", e(1).put("h", "Z").put("a", "W"))
                .put("d", e(1).put("h", "P").put("a", "Q")).put("e", e(1).put("h", "R").put("a", "S"))))
        LeagueResults.reconcile(lres, JSONObject(), "liga", 20)
        assertTrue(lres.getJSONObject("copa|liga").getJSONObject("2").has("a"))
    }
}

class Round32bTest {
    private val names = listOf("Alfa FC", "Beta FC")
    private val g = { gh: Int, ga: Int -> LeagueResults.Game("Alfa FC", "Beta FC", gh, ga) }

    @Test fun placarErradoComMuitosQuadrosDaMesmaCapturaEhCorrigidoPorTresCapturasIndependentes() {
        var r: JSONObject? = null
        val t0 = 1_000_000_000L
        repeat(20) { r = LeagueResults.store(r, "c|38", 4, listOf(g(1, 0)), names, t0 + it * 1000L).first }      // 20 quadros da MESMA captura (placar lido errado)
        for (i in 1..3) r = LeagueResults.store(r, "c|38", 4, listOf(g(2, 1)), names, t0 + i * 3_600_000L).first   // 3 capturas independentes com o certo
        val e = LeagueResults.games(r, "c|38").single()
        assertEquals(2, e.gh); assertEquals(1, e.ga)
    }

    @Test fun placarCertoLidoEmVariasCapturasNaoEhTrocadoPorUmaLeituraErrada() {
        var r: JSONObject? = null
        val t0 = 1_000_000_000L
        for (i in 0..3) r = LeagueResults.store(r, "c|38", 4, listOf(g(1, 0)), names, t0 + i * 3_600_000L).first
        r = LeagueResults.store(r, "c|38", 4, listOf(g(3, 3)), names, t0 + 9 * 3_600_000L).first
        assertEquals(1, LeagueResults.games(r, "c|38").single().gh)
    }

    @Test fun pendenciaLidaDuasVezesNaRodadaDelaNaoSaiPorUmaLeituraDeOutraRodada() {
        var fix: JSONObject? = null
        fix = LeagueResults.storePending(fix, "c|38", 9, listOf(Pair("Alfa FC", "Beta FC")), 1L)
        fix = LeagueResults.storePending(fix, "c|38", 9, listOf(Pair("Alfa FC", "Beta FC")), 2L)
        val n = LeagueResults.evictElsewhere(fix, "c|38", 7, listOf(Pair("Alfa FC", "Beta FC")), maxN = 1)
        assertEquals(0, n)
        assertEquals(1, LeagueResults.pending(fix, "c|38", 9).size)
    }

    @Test fun chaveDoRelatorioSeparaLigaECopa() {
        assertEquals("mr_R5", ReportKey.key(5, false))
        assertEquals("mr_R5_copa", ReportKey.key(5, true))
        assertEquals(5, ReportKey.round("mr_R5")); assertEquals(5, ReportKey.round("mr_R5_copa"))
        assertTrue(ReportKey.isCupKind("mr_R5_copa")); assertFalse(ReportKey.isCupKind("mr_R5"))
        assertNull(ReportKey.round("mr_Q1")); assertFalse(ReportKey.isReport("mr_R5x"))
    }
}

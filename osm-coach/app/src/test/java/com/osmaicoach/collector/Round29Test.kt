package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auditoria do build 527 (itens 01–06): regressões que falhavam na baseline. */
class Round29Test {
    private fun g(h: String, a: String, gh: Int, ga: Int) = LeagueResults.Game(h, a, gh, ga)
    private val names = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Alfa", "Futebol Beta", "Gama FC", "Delta SC", "Omega United", "Sigma City")

    @Test fun item01_rejectedReadingDoesNotEvictOriginal() {
        var lres: JSONObject? = null
        repeat(8) { lres = LeagueResults.store(lres, "c|38", 5, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), names, 10L + it).first }
        lres = LeagueResults.store(lres, "c|38", 7, listOf(g("Atlas Norte", "Cruzeiro Sul", 2, 2)), names, 50L).first
        // leitura sob a J7 repete J5; fitRound a rejeita (Atlas já joga na J7) → nada aceito, nada é movido
        val kept = LeagueResults.fitRound(LeagueResults.games(lres, "c|38").filter { it.round == 7 }, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), 10)
        assertTrue(kept.isEmpty())
        // e mesmo se aceito, o guardado com 8 leituras (>2) NÃO sai de lá
        assertEquals(0, LeagueResults.evictElsewhere(lres, "c|38", 7, listOf(Pair("Atlas Norte", "Borussia Leste")), maxN = 2))
        assertEquals(1, LeagueResults.games(lres, "c|38").count { it.round == 5 })
        // já um registro fraco (n=1) em outra jornada sai quando a leitura nova foi aceita
        val weak = LeagueResults.store(null, "c|38", 4, listOf(g("Dinamo Oeste", "Esporte Alfa", 0, 0)), names, 1L).first
        assertEquals(1, LeagueResults.evictElsewhere(weak, "c|38", 6, listOf(Pair("Dinamo Oeste", "Esporte Alfa")), maxN = 2))
    }

    @Test fun item02_resultAndPendingOfSameRoundCoexistInBothOrders() {
        val lres = LeagueResults.store(null, "c|38", 7, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), names, 10L).first
        val lfix = LeagueResults.storePending(null, "c|38", 7, listOf(Pair("Cruzeiro Sul", "Dinamo Oeste")), 99L)   // pendente MAIS recente
        LeagueResults.reconcile(lres, lfix, "c|38", 20)
        assertEquals(1, LeagueResults.games(lres, "c|38").size); assertEquals(1, LeagueResults.pending(lfix, "c|38", 7).size)
        val lres2 = LeagueResults.store(null, "c|38", 7, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), names, 100L).first      // resultado mais recente
        val lfix2 = LeagueResults.storePending(null, "c|38", 7, listOf(Pair("Cruzeiro Sul", "Dinamo Oeste")), 10L)
        LeagueResults.reconcile(lres2, lfix2, "c|38", 20)
        assertEquals(1, LeagueResults.games(lres2, "c|38").size); assertEquals(1, LeagueResults.pending(lfix2, "c|38", 7).size)
        // o MESMO jogo que já tem resultado sai dos pendentes
        val lfix3 = LeagueResults.storePending(null, "c|38", 7, listOf(Pair("Atlas Norte", "Borussia Leste")), 10L)
        LeagueResults.reconcile(lres2, lfix3, "c|38", 20)
        assertEquals(0, LeagueResults.pending(lfix3, "c|38", 7).size); assertEquals(1, LeagueResults.games(lres2, "c|38").size)
    }

    @Test fun item03_sameConfrontAndScoreInLeagueAndCupAreBothKept() {
        var lres: JSONObject? = null
        repeat(8) { lres = LeagueResults.store(lres, "c|38", 12, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), names, 10L + it).first }
        lres = LeagueResults.store(lres, "copa|c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 1, 0)), names, 99L).first
        LeagueResults.reconcile(lres, JSONObject(), "c|38", 20)
        assertEquals(1, LeagueResults.games(lres, "c|38").size); assertEquals(1, LeagueResults.games(lres, "copa|c|38").size)
    }

    @Test fun item04_purgeWithoutMaxRoundKeepsFutureRounds() {
        val lfix = LeagueResults.storePending(null, "c|38", 9, listOf(Pair("Atlas Norte", "Borussia Leste")), 10L)
        val j = LeagueResults.storePending(lfix, "c|38", 10, listOf(Pair("Cruzeiro Sul", "Dinamo Oeste")), 11L)
        assertEquals(null, LeagueResults.purge(j, names, null, 5))          // nada a limpar: J9/J10 continuam
        assertEquals(1, LeagueResults.pending(j, "c|38", 9).size); assertEquals(1, LeagueResults.pending(j, "c|38", 10).size)
    }

    @Test fun item05_wrongScoreIsCorrectedOnlyByIndependentEvidence() {
        var a: JSONObject? = LeagueResults.store(null, "c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 2, 1)), names, 1L).first
        repeat(8) { a = LeagueResults.store(a, "c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 1, 1)), names, 100L + it * 3_600_000L).first }   // 8 capturas independentes
        assertEquals(1, LeagueResults.games(a, "c|38").single().ga); assertEquals(1, LeagueResults.games(a, "c|38").single().gh)
        // um OCR ruim contra 2×1 confiável (n=8): não derruba
        var b: JSONObject? = null
        repeat(8) { b = LeagueResults.store(b, "c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 2, 1)), names, 10L + it * 3_600_000L).first }
        b = LeagueResults.store(b, "c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 0, 0)), names, 500L + 40 * 3_600_000L).first
        assertEquals(2, LeagueResults.games(b, "c|38").single().gh)
        // oito quadros DUPLICADOS (mesma captura) do 1×1 também não derrubam
        repeat(8) { b = LeagueResults.store(b, "c|38", 3, listOf(g("Atlas Norte", "Borussia Leste", 1, 1)), names, 600L).first }
        assertEquals(2, LeagueResults.games(b, "c|38").single().gh)
        assertTrue(b!!.getJSONObject("c|38").getJSONObject("3").getJSONObject("atlasnorte|borussialeste").optBoolean("conf"))
        // zero observado (0×0) é leitura válida, não ausência
        assertEquals(0, LeagueResults.games(LeagueResults.store(null, "c|38", 1, listOf(g("Atlas Norte", "Borussia Leste", 0, 0)), names, 1L).first, "c|38").single().gh)
    }

    @Test fun item06_stuttgartIIAndIIIStayDistinctInCanonicalize() {
        val all = listOf(LeagueResults.Stored(1, "VfB Stuttgart II", "Atlas Norte", 1, 0, 3, 1L), LeagueResults.Stored(2, "VfB Stuttgart III", "Atlas Norte", 0, 2, 3, 1L),
            LeagueResults.Stored(3, "VfB Stuttgart ll", "Cruzeiro Sul", 1, 1, 1, 1L))
        val (out, clubs) = LeagueResults.canonicalize(all)
        assertTrue(out.any { it.home.endsWith("III") }); assertTrue(out.any { it.home == "VfB Stuttgart II" })
        assertEquals(out.first { it.round == 3 }.home, "VfB Stuttgart II")      // "ll" (OCR) = II do mesmo clube
        assertFalse(out.first { it.round == 2 }.home == out.first { it.round == 1 }.home)
        assertEquals(4, clubs)
    }
}

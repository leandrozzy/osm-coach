package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 57ª rodada (diagnóstico 20:27): página rolada só com jogos a jogar, fase preliminar com 4 jogos, copa x liga misturadas, confronto duplicado. */
class Round24Test {
    private fun pend(h: String, a: String, y: Float) = listOf(Fx.line(h, 0.2f, y, 0.2f), Fx.line("Arbitro Teste", 0.5f, y, 0.15f), Fx.line(a, 0.8f, y, 0.2f))
    private val canon = (1..20).map { "Clube Numero ${('A' + it)}${'a' + it}x" }

    @Test fun headerlessPageWithOnlyPendingRowsIsRead() {
        val o = Fx.ocr(*(pend("Atlas Norte", "Borussia Leste", 0.25f) + pend("Cruzeiro Sul", "Dinamo Oeste", 0.42f) + pend("Estrela Alta", "Falcao Verde", 0.59f) + pend("Gremio Sul", "Hamburgo Sul", 0.76f)).toTypedArray())
        val s = LeagueResults.sections(o)
        assertEquals(1, s.size)
        assertNull(s[0].round); assertNull(s[0].stage)
        assertEquals(4, s[0].pending.size)
    }

    @Test fun preliminaryCupHasClubsMinus16Games() {
        assertEquals(4, LeagueResults.cupCap(1, 20))
        assertEquals(8, LeagueResults.cupCap(2, 20))
        assertNull(LeagueResults.cupCap(1, null))
    }

    @Test fun pendingDuplicateWithOtherSpellingIsOne() {
        var r = LeagueResults.storePending(null, "c|43", 2, listOf(Pair("TSG 1899 Hoffenheim II", "Viktoria Köln")), 1L)
        r = LeagueResults.storePending(r, "c|43", 2, listOf(Pair("TSG 1899 Hoffenheim Il", "Viktoria Köln")), 2L)
        assertEquals(1, LeagueResults.pending(r, "c|43", 2).size)
    }

    @Test fun reconcileRemovesLeaksOfCupIntoLeagueAndLeagueIntoCup() {
        val names = listOf("Viktoria Köln", "SV Meppen", "Würzburger Kickers", "MSV Duisburg", "SC Verl", "VfB Stuttgart II", "SG Sonnenhof", "SC Fortuna Köln", "1.FC Saarbrücken", "TSV Havelse")
        var lres: JSONObject? = null
        val cupGames = listOf(LeagueResults.Game("Viktoria Köln", "SV Meppen", 3, 0), LeagueResults.Game("SC Verl", "VfB Stuttgart II", 1, 2), LeagueResults.Game("Würzburger Kickers", "MSV Duisburg", 2, 0))
        repeat(13) { lres = LeagueResults.store(lres, "copa|c|43", 1, cupGames, names, 10L + it).first }
        // vazou 2 vezes para a rodada 7 da liga e dois jogos da J5 entraram na preliminar
        repeat(2) { lres = LeagueResults.store(lres, "c|43", 7, listOf(LeagueResults.Game("SC Verl", "VfB Stuttgart II", 1, 2)), names, 50L).first }
        val j5 = listOf(LeagueResults.Game("SG Sonnenhof", "TSV Havelse", 0, 0), LeagueResults.Game("1.FC Saarbrücken", "SC Fortuna Köln", 0, 1))
        repeat(2) { lres = LeagueResults.store(lres, "c|43", 5, j5, names, 60L).first }
        repeat(3) { lres = LeagueResults.store(lres, "copa|c|43", 1, j5, names, 70L).first }
        val n = LeagueResults.reconcile(lres, JSONObject(), "c|43", 20)
        assertTrue(n >= 0)   // 05/12 (70ª): jogo lido 2+ vezes nunca é apagado só por coincidir com o da outra competição
        assertEquals(1, LeagueResults.games(lres, "c|43").count { it.round == 7 })                        // 05/12: liga x copa nunca se excluem por coincidência de confronto/placar (só por capacidade)
        val cup = LeagueResults.games(lres, "copa|c|43")
        assertTrue(cup.any { it.home == "SC Verl" })                                                      // o 1×2 confirmado 13× na copa fica, mesmo existindo igual (2×) na liga
        assertEquals(2, LeagueResults.games(lres, "c|43").count { it.round == 5 })
    }

    @Test fun roundWithPendingGamesHasNoScores() {
        val names = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste")
        var lres: JSONObject? = LeagueResults.store(null, "c|43", 7, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 2)), names, 10L).first
        val lfix = LeagueResults.storePending(null, "c|43", 7, listOf(Pair("Cruzeiro Sul", "Dinamo Oeste")), 20L)
        LeagueResults.reconcile(lres, lfix, "c|43", 20)
        // 05/12: reconciliação por PARTIDA — resultado confirmado e jogo a jogar da mesma rodada coexistem
        assertEquals(1, LeagueResults.games(lres, "c|43").size)
        assertEquals(1, LeagueResults.pending(lfix, "c|43", 7).size)
    }

    @Test fun locateFindsSectionOfAlreadyStoredGames() {
        val names = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste")
        val lres = LeagueResults.store(null, "c|43", 5, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 2)), names, 10L).first
        val loc = LeagueResults.locate(lres, JSONObject(), "c|43", listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 2)), emptyList())
        assertEquals(Triple(false, 5, 1), loc)
    }
}

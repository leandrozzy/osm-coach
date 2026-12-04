package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 51ª rodada: carrossel de clubes, Classificação sem cabeçalho, chave estável da competição, regras de rodada, limpeza. */
class Round20Test {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y)

    @Test fun carouselReadsNamesAndNicksAndIgnoresCards() {
        val o = Fx.ocr(
            L("FC Wacker Innsbruck", 0.07f, 0.30f), L("emir1905 2005", 0.07f, 0.34f),
            L("ASK Voitsberg", 0.21f, 0.30f), L("SK Sturm Graz Il", 0.35f, 0.30f), L("Abass kaleed11", 0.35f, 0.34f),
            L("Kapfenberger SV", 0.50f, 0.30f), L("Tahsin0101", 0.50f, 0.34f),
            L("Jornada 1", 0.09f, 0.60f), L("03-11-26", 0.09f, 0.69f), L("SK Rapid Wien I|", 0.09f, 0.89f),
            L("27,2M", 0.18f, 0.04f), L("FREE", 0.33f, 0.05f), L("Liefering", 0.50f, 0.50f)
        )
        val e = Clubs.readCarousel(o)
        assertEquals(listOf("FC Wacker Innsbruck", "ASK Voitsberg", "SK Sturm Graz II", "Kapfenberger SV"), e.map { it.name })
        assertEquals("emir1905 2005", e[0].nick); assertNull(e[1].nick)
    }

    @Test fun carouselIsOnlySourceAndPrunesJunk() {
        val l = ArrayList<Clubs.Club>()
        Clubs.learn(l, "ARY", "classificacao", false, 1L)   // lixo de banner: nem entra
        assertTrue(l.isEmpty())
        // lixo que já estava gravado e passou por 3 leituras
        l.add(Clubs.Club("c90", "OGO1ɔ7 Uzm", ArrayList(), 5, false, linkedSetOf("classificacao"), 1L))
        l.add(Clubs.Club("c91", "Uzm Vs Iri", ArrayList(), 3, false, linkedSetOf("classificacao"), 1L))
        val nomes = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro")
        nomes.forEach { Clubs.learn(l, it, "carrossel", true, 2L); Clubs.learn(l, it, "carrossel", true, 3L) }
        val gone = Clubs.prune(l, 8)
        assertEquals(setOf("OGO1ɔ7 Uzm", "Uzm Vs Iri"), gone.toSet())
        assertEquals(8, l.size); assertTrue(Clubs.carouselActive(l, 8))
    }

    @Test fun trustedRelearnDoesNotRewritePlan() {
        val l = ArrayList<Clubs.Club>()
        Clubs.learn(l, "Fortuna Alta", "calendario", true, 1L)
        val a = Clubs.toJson(l).toString()
        Clubs.learn(l, "Fortuna Alta", "calendario", true, 99L)
        assertEquals(a, Clubs.toJson(l).toString())
    }

    @Test fun canonicalNameIsMostFrequentReading() {
        val l = ArrayList<Clubs.Club>()
        Clubs.learn(l, "SK Sturm Graz Il", "carrossel", true, 1L)
        Clubs.learn(l, "SK Sturm Graz II", "carrossel", true, 2L)
        Clubs.learn(l, "SK Sturm Graz II", "carrossel", true, 3L)
        assertEquals(1, l.size); assertEquals("SK Sturm Graz II", l[0].name)
    }

    @Test fun scrolledStandingsWithoutHeaderIsStandings() {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f); ls += L("Valor do plantel", 0.21f, 0.13f)
        for (i in 0 until 4) { val y = 0.30f + i * 0.1f
            ls += L("Clube Letra $i", 0.12f, y); ls += L("${29 - i}", 0.79f, y); ls += L("${20 - i}", 0.81f, y); ls += L("${70 - i}", 0.91f, y); ls += L("70-1$i", 0.97f, y) }
        val o = Fx.ocr(*ls.toTypedArray())
        assertFalse(League.isStandings(o.fullText))
        assertTrue(League.isStandingsScreen(o))
        assertEquals(ScreenType.OTHER_OSM, ScreenClassifier.classify(o, true))
    }

    @Test fun implausibleRowsAreRejected() {
        assertTrue(League.plausible(29, 19, 3, 7, 60))
        assertFalse(League.plausible(361, 8, 5, 9, 29))
        assertFalse(League.plausible(29, 19, 3, 7, 61))
    }

    @Test fun standingsNeverGoBackwards() {
        val base = League.merge(null, "st", listOf(League.Row("Atlas Norte", null, 1, 20, 15, 3, 2, 48, 40, 10, at = 1L)), 1L)
        val back = League.merge(base, "st", listOf(League.Row("Atlas Norte", null, 1, 2, 1, 0, 1, 3, 4, 1, at = 2L)), 2L)
        val row = League.table(back, "st").first()
        assertEquals(20, row.j); assertEquals(48, row.pts)
    }

    @Test fun competitionNameVariantsShareOneKey() {
        assertTrue(LeagueResults.sameComp("alemanha3divisaoo|38", "alemanha3divisao|38"))
        assertTrue(LeagueResults.sameComp("copa|alemanhapdivisao|38", "copa|alemanha3divisao|38"))
        assertFalse(LeagueResults.sameComp("copa|alemanha3divisao|38", "alemanha3divisao|38"))
        assertFalse(LeagueResults.sameComp("alemanha3divisao|38", "alemanha3divisao|34"))
        val canon = listOf("Atlas Norte", "Borussia Leste")
        var root = LeagueResults.store(null, "alemanha3divisaoo|38", 1, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 0)), canon, 1L).first
        root = LeagueResults.store(root, "alemanha3divisao|38", 2, listOf(LeagueResults.Game("Borussia Leste", "Atlas Norte", 2, 2)), canon, 2L).first
        assertEquals(1, root.keys().asSequence().count { it.contains("alemanha") })
        assertEquals(2, LeagueResults.games(root, "alemanhapdivisao|38").size)
    }

    @Test fun oneGamePerClubPerRoundAndCap() {
        val have = listOf(LeagueResults.Stored(5, "Atlas Norte", "Borussia Leste", 1, 0, 1, 1L))
        val news = listOf(
            LeagueResults.Game("Atlas Norte", "Cruzeiro Sul", 2, 2),      // Atlas já jogou a rodada
            LeagueResults.Game("Cruzeiro Sul", "Dinamo Oeste", 1, 1),
            LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 0),    // releitura do mesmo jogo
            LeagueResults.Game("Esporte Vale", "Fortuna Alta", 0, 0)      // rodada cheia (cap 2)
        )
        val kept = LeagueResults.fitRound(have, news, 2)
        assertEquals(listOf("Cruzeiro Sul", "Atlas Norte"), kept.map { it.home })
    }

    @Test fun purgeRemovesJunkAndDuplicatesButKeepsValid() {
        val canon = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro")
        val root = JSONObject()
        val r = JSONObject().put("a|b", JSONObject().put("h", "Atlas Norte").put("a", "Borussia Leste").put("gh", 1).put("ga", 0).put("n", 1).put("at", 1))
            .put("c|d", JSONObject().put("h", "35/45 PONTOS").put("a", "Cruzeiro Sul").put("gh", 1).put("ga", 0).put("n", 1).put("at", 1))
            .put("e|f", JSONObject().put("h", "Atlas Norte |").put("a", "Borussia Leste").put("gh", 1).put("ga", 0).put("n", 1).put("at", 1))
        root.put("comp|38", JSONObject().put("3", r))
        val res = LeagueResults.purge(root, canon)!!
        assertEquals(2, res.second)
        assertEquals(1, LeagueResults.games(res.first, "comp|38").size)
    }

    @Test fun standingsNotCompleteWhenLastPositionsMissing() {
        val rows = (1..8).map { League.Row("Clube $it", null, it, 10, 5 - it / 3, 2, 3 + it / 3, 17 - it, 10, 8, at = 1L) }
        val v = Standings.build(rows, 1L, null, null, false, true, 10)
        assertNotNull(v); assertFalse(v!!.complete); assertEquals(listOf(9, 10), v.missingRanks)
    }

    @Test fun missingPtsColumnIsSolvedWhenUnique() {
        assertEquals(listOf(5, 1, 1, 3, 4), League.solve(listOf(5, 1, 1, 3), setOf(4, 5, 6)))
        assertEquals(listOf(5, 3, 0, 2, 9), League.solve(listOf(5, 3, 0, 2), setOf(4, 5, 6)))
        assertEquals(listOf(5, 1, 2, 2, 5), League.solve(listOf(1, 2, 2, 5), setOf(4, 5, 6)))   // J não lido
        assertNull(League.solve(listOf(19, 7, 24), setOf(18, 19, 20)))                          // ambíguo: não chuta
    }

    @Test fun grayTableRowsWithoutPtsAreRead() {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f); ls += L("Valor do plantel", 0.21f, 0.13f)
        val rows = listOf(listOf(5, 1, 1, 3), listOf(5, 1, 1, 3), listOf(5, 0, 3, 2), listOf(5, 0, 1, 4))
        val names = listOf("FC Ingolstadt", "SC Verl", "Wehen Wiesbaden", "TSV Havelse")
        for (i in rows.indices) { val y = 0.35f + i * 0.1f
            ls += L("${14 + i}", 0.02f, y); ls += L(names[i], 0.12f, y)
            rows[i].forEachIndexed { k, n -> ls += L("$n", 0.79f + k * 0.034f, y) }
            ls += L("7-8", 0.97f, y) }
        val got = League.readStandings(Fx.ocr(*ls.toTypedArray()))!!
        assertEquals(4, got.size)
        assertEquals(listOf(4, 4, 3, 1), got.map { it.pts })
    }

    @Test fun carouselNickLinesAreNotClubs() {
        val o = Fx.ocr(
            L("Flamengo", 0.07f, 0.30f), L("Palmeiras", 0.21f, 0.30f), L("UzM Raridade", 0.21f, 0.34f), L("Santos", 0.35f, 0.30f), L("Professor Jean Souza", 0.35f, 0.34f),
            L("r Kickers", 0.02f, 0.30f), L("Jornada 1", 0.09f, 0.60f))
        assertEquals(listOf("Flamengo", "Palmeiras", "Santos"), Clubs.readCarousel(o).map { it.name })
    }

    @Test fun pruneKeepsOnlyConfirmedClubsAndCleansNumerals() {
        val l = ArrayList<Clubs.Club>()
        val nomes = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro")
        nomes.forEach { Clubs.learn(l, it, "carrossel", true, 1L); Clubs.learn(l, it, "carrossel", true, 2L) }
        l.add(Clubs.Club("c80", "Waldhof Centro", ArrayList(), 3, false, linkedSetOf("calendario", "classificacao"), 1L))   // 2 fontes: fica
        l.add(Clubs.Club("c81", "Lixo Calendario", ArrayList(), 2, true, linkedSetOf("calendario"), 1L))                    // 1 fonte: sai
        l.add(Clubs.Club("c82", "VfB Stuttgart I|", ArrayList(), 3, false, linkedSetOf("carrossel", "classificacao"), 1L))
        val gone = Clubs.prune(l, 8)
        assertEquals(listOf("Lixo Calendario"), gone)
        assertTrue(l.any { it.name == "VfB Stuttgart II" }); assertTrue(l.any { it.name == "Waldhof Centro" })
        assertEquals("TSG 1899 Hoffenheim II", Clubs.clean("TSG 1899 Hoffenheim l"))
    }

    @Test fun newestReadingWinsAndOldEditionIsTrimmed() {
        val canon = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro")
        var root = LeagueResults.store(null, "comp|38", 7, listOf(LeagueResults.Game("Atlas Norte", "Borussia Leste", 1, 0)), canon, 1L).first       // edição antiga
        root = LeagueResults.store(root, "comp|38", 25, listOf(LeagueResults.Game("Cruzeiro Sul", "Dinamo Oeste", 2, 0)), canon, 1L).first      // rodada que ainda não existe
        val news = listOf(LeagueResults.Game("Atlas Norte", "Cruzeiro Sul", 3, 3))
        assertEquals(1, LeagueResults.dropClashes(root, "comp|38", 7, news))
        val r = LeagueResults.purge(root, canon, 7, 4)!!
        assertEquals(0, LeagueResults.games(r.first, "comp|38").count { it.round == 25 })
    }
}

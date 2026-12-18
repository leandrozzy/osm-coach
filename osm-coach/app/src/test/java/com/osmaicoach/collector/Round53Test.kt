package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Diagnóstico 12/12 11:09 (build 568): Resultados com nome trocado pelo OCR/apelido, regras da liga em amarelo, elenco com Igor Jesus. */
class Round53Test {
    private val s1 = listOf("Fortuna Düsseldorf", "SC Fortuna Köln", "1.FC Saarbrücken", "SG Sonnenhof Großaspach", "SC Verl", "Würzburger Kickers", "Waldhof Mannheim", "VfB Stuttgart II", "TSG 1899 Hoffenheim II")
    private val s3 = listOf("Red Bull Bragantino", "São Paulo", "Grêmio", "Atlético Mineiro", "EC Cruzeiro Belo Horizonte", "Vasco da Gama")
    private val nicks = listOf(Txt.key("UzMSasuke7") to "EC Cruzeiro Belo Horizonte", Txt.key("MrBebe 1") to "1.FC Saarbrücken")

    @Test fun ocrOneCharOffNamesAreTheKnownClub() {
        assertEquals("1.FC Saarbrücken", LeagueResults.knownClub("1LFC Saarbrücken", s1))
        assertEquals("1.FC Saarbrücken", LeagueResults.knownClub("1FC Saarbrücken", s1))
        assertEquals("SG Sonnenhof Großaspach", LeagueResults.knownClub("5G Sonnenhof Großaspach", s1))
        assertEquals("SC Fortuna Köln", LeagueResults.knownClub("5C Fortuna Köln", s1))
    }

    @Test fun differentClubsAreNeverMerged() {
        assertNull(LeagueResults.knownClub("Viktoria Köln", s1))
        assertNull(LeagueResults.knownClub("DO", s1))
        // II ≠ III e Stuttgart II não vira outro clube
        assertEquals("VfB Stuttgart II", LeagueResults.knownClub("VfB Stuttgart II", s1))
        assertNull(LeagueResults.knownClub("VfB Stuttgart III", s1))
    }

    @Test fun coachNicknameStandsForItsClub() {
        assertEquals("EC Cruzeiro Belo Horizonte", LeagueResults.knownClub("UzMSasuke7", s3, nicks))
        assertEquals("EC Cruzeiro Belo Horizonte", LeagueResults.knownClub("UZMSasuke7", s3, nicks))
        assertNull(LeagueResults.knownClub("UzMSasuke7", s3))                    // sem cadastro de apelido nada muda
    }

    @Test fun gameWithNicknameIsKeptWithTheRealClubName() {
        val g = ResultsIngest.clean(LeagueResults.Game("UzMSasuke7", "São Paulo", 1, 0), s3, true, nicks)
        assertNotNull(g); assertEquals("EC Cruzeiro Belo Horizonte", g!!.home); assertEquals("São Paulo", g.away)
        assertNull(ResultsIngest.clean(LeagueResults.Game("UzMSasuke7", "São Paulo", 1, 0), s3, true))
    }

    private fun pl(name: String, s: Int, training: Boolean = false) = PlayerEntity(3, "MY", Txt.key(name), name, 25, "MC", "MEI", s, "1M", training, false, 0L)
    private val rules = SlotRules.parse("🚫 Proibido ultrapassar over de treinamento *95*\n✅ Obrigatório ter *5* jogadores da nacionalidade da liga, e cada jogador entrar em campo *5* vezes no mínimo.")

    @Test fun overAtLimitIsYellowNotRed() {
        val c = SlotRules.checks(rules, listOf(pl("Roefs", 95), pl("Luis Henrique", 95)), 30, 43, null, 0L).first { it.text.startsWith("Treino") }
        assertEquals(SlotRules.St.WARN, c.st)
        val passed = SlotRules.checks(rules, listOf(pl("Roefs", 96)), 30, 43, null, 0L).first { it.text.startsWith("Treino") }
        assertEquals(SlotRules.St.BAD, passed.st)
        val training = SlotRules.checks(rules, listOf(pl("Roefs", 95, training = true)), 30, 43, null, 0L).first { it.text.startsWith("Treino") }
        assertEquals(SlotRules.St.BAD, training.st)
    }

    private fun nat(round: Int, total: Int, dodoGames: Int): SlotRules.Check {
        val info = listOf(SlotRules.NativeP("Lucas", 8, true), SlotRules.NativeP("Alix", 14, true), SlotRules.NativeP("Marques", 19, true), SlotRules.NativeP("Luis Henrique", 16, true), SlotRules.NativeP("Dodô", dodoGames, true))
        return SlotRules.checks(rules, emptyList(), round, total, null, 0L, SlotRules.Extra(natives = info.map { it.name to (it.games ?: 0) }, flagsKnown = true, nativeInfo = info)).first { it.text.contains("nacionalidade") }
    }

    @Test fun nativeGamesStillReachableIsYellowAndTextCountsTheSquad() {
        val c = nat(30, 43, 3)
        assertEquals(SlotRules.St.WARN, c.st)
        assertTrue(c.detail!!.contains("5 da nacionalidade no elenco"))
        assertTrue(c.detail!!.contains("4/5"))
        assertTrue(c.detail!!.contains("faltam 2"))
    }

    @Test fun nativeGamesNoLongerReachableIsRed() {
        assertEquals(SlotRules.St.BAD, nat(40, 43, 3).st)       // faltam 2 jogos e restam 3 rodadas
        assertEquals(SlotRules.St.OK, nat(30, 43, 5).st)
    }
}

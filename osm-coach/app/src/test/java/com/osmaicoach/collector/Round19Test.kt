package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round19Test {
    private fun r(rank: Int, club: String, j: Int, v: Int, e: Int, d: Int, pts: Int, at: Long = 1L) = League.Row(club, null, rank, j, v, e, d, pts, 10, 8, at = at)

    @Test fun overlayTextIsNotAClub() {
        assertTrue(Overlay.own("Nova gerada pela simulação (a IA não foi usada)"))
        assertTrue(Overlay.own("✓ Jornada 32 lida: 5 jogos"))
        assertFalse(Overlay.own("Fortuna Düsseldorf"))
        assertTrue(Clubs.junk("V Nova gerada pela simulação (a IA não"))
        Overlay.remember("Texto exclusivo da bolha de teste")
        assertTrue(Overlay.own("texto exclusivo da bolha de teste"))
    }

    @Test fun registryKeepsOneIdPerClubAndAliasesOcrVariants() {
        val l = ArrayList<Clubs.Club>()
        val a = Clubs.learn(l, "TSG 1899 Hoffenheim", "calendario", true, 1L)!!
        val b = Clubs.learn(l, "TSG 1899 Hoffenheim ||", "classificacao", false, 2L)!!
        assertEquals(a.id, b.id); assertEquals(1, l.size)
        val s2 = Clubs.learn(l, "VfB Stuttgart II", "calendario", true, 3L)!!
        val s3 = Clubs.learn(l, "VfB Stuttgart III", "calendario", true, 3L)!!
        assertNotEquals(s2.id, s3.id)
        assertNull(Clubs.learn(l, "Casa", "x", false, 4L))
        val back = Clubs.parse(Clubs.toJson(l))
        assertEquals(3, back.size); assertEquals(a.id, back[0].id)
    }

    @Test fun closedRegistryDropsInventedClubsAndRenamesVariants() {
        val l = ArrayList<Clubs.Club>()
        val nomes = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro", "Inter Praia")
        nomes.forEach { Clubs.learn(l, it, "calendario", true, 1L); Clubs.learn(l, it, "classificacao", false, 1L) }
        assertTrue(Clubs.active(l, 9))
        val rows = listOf(r(1, "Atlas Norte", 10, 7, 1, 2, 22), r(2, "Borussia Leste |", 10, 6, 1, 3, 19), r(3, "V Nova gerada pela simulação", 10, 5, 0, 5, 15))
        val fixed = Clubs.fixRows(l, rows, 9)
        assertEquals(listOf("Atlas Norte", "Borussia Leste"), fixed.map { it.club })
    }

    @Test fun suspectRowsAreFlaggedAndBlockScenarios() {
        val rows = listOf(r(1, "A", 19, 0, 4, 15, 4), r(2, "B", 19, 13, 3, 3, 42), r(3, "C", 19, 12, 3, 4, 39), r(4, "D", 19, 11, 3, 5, 36), r(5, "E", 19, 10, 3, 6, 33))
        assertEquals(listOf("A"), Standings.suspectRows(rows))
        val v = Standings.build(rows.map { it.copy(at = 1_000_000L) }, 1_000_000L, "D", 19, true)!!
        assertFalse(v.complete); assertNull(v.ifWin)
        val ok = rows.drop(1)
        assertTrue(Standings.suspectRows(ok).isEmpty())
    }

    @Test fun losingNeverImprovesRank() {
        // 12º com os mesmos pontos do 11º: perder não pode dar 11º
        val names = listOf("Alfa Clube", "Bravo Clube", "Charlie Clube", "Delta Clube", "Echo Clube", "Foxtrot Clube", "Golf Clube", "Hotel Clube", "India Clube", "Juliet Clube", "Kilo Clube", "Lima Clube", "Mike Clube", "November Clube")
        val rows = (1..14).map { i -> r(i, names[i - 1], 10, 0, 0, 0, if (i <= 10) 30 - i else if (i == 11) 12 else if (i == 12) 12 else 5) }
        val v = Standings.build(rows.map { it.copy(at = 1_000_000L) }, 1_000_000L, names[11], 10, true)!!
        assertTrue(v.ifLoss!! >= 12)
        assertTrue(v.ifWin!! <= 12)
    }

    @Test fun cupCalendarGameCannotDisplaceFinalReadFromResults() {
        val lfix = LeagueResults.storePending(null, "copa|Copa", 5, listOf(Pair("Schwarz Bregenz", "Liefering")), 1L)
        val b = cupBracket(emptyList(), null, lfix, "Copa", "Liefering", listOf("Schwarz Bregenz", "Liefering"))
        assertEquals(1, b[5]!!.size)
    }
}

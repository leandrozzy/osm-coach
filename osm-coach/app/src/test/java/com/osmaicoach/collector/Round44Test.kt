package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round44Test {
    private fun row(rank: Int, club: String, pts: Int, uzm: Boolean?) = League.Row(club, null, rank, 25, 0, 0, 0, pts, uzm = uzm)

    // tabela real do S3 (prints): sem selo = 12 Coritiba, 17 Palmeiras, 18 Flamengo, 19 Chapecoense; eu = Red Bull Bragantino (15º)
    private fun table(): List<League.Row> {
        val pts = listOf(64, 62, 60, 51, 50, 45, 43, 43, 42, 38, 36, 34, 32, 30, 29, 24, 12, 7, 4, 3)
        val names = listOf("Atlético Mineiro", "Grêmio", "Botafogo", "EC Cruzeiro", "Fluminense", "Internacional", "Santos", "Vasco da Gama", "Esporte Clube Bahia", "São Paulo",
            "Mirassol FC (SP)", "Coritiba", "Atlético Paranaense", "Corinthians", "Red Bull Bragantino", "Esporte Clube Vitória", "Palmeiras", "Flamengo", "Chapecoense", "Clube do Remo (PA)")
        val no = setOf(12, 17, 18, 19)
        return names.indices.map { row(it + 1, names[it], pts[it], (it + 1) !in no) }
    }

    @Test fun relegationCountsOnlyUzmMembers() {
        val st = Relegation.analyze(table(), "Red Bull Bragantino", 38)!!
        assertEquals(16, st.members)
        assertEquals(14, st.myPos)
        assertTrue(st.inZone)                       // 15º na tabela, mas 3º de baixo entre os membros
        assertEquals("Corinthians", st.edgeClub)
        assertEquals(1, st.gap)
        assertEquals(13, st.left)
        assertTrue(Relegation.tip(st).title.contains("🚫"))
    }

    @Test fun noAlertWithoutBadgeOrIncompleteTable() {
        assertNull(Relegation.analyze(table().map { if (it.club == "Red Bull Bragantino") it.copy(uzm = false) else it }, "Red Bull Bragantino", 38))
        assertNull(Relegation.analyze(table().map { if (it.rank == 3) it.copy(uzm = null) else it }, "Red Bull Bragantino", 38))
        assertNull(Relegation.analyze(table().filter { it.rank != 5 }, "Red Bull Bragantino", 38))
    }

    @Test fun safeClubSeesCushion() {
        val st = Relegation.analyze(table(), "Santos", 38)!!
        assertFalse(st.inZone)
        assertEquals("Red Bull Bragantino", st.edgeClub)
    }

    @Test fun badgeJsonRoundTrip() {
        val m = League.merge(null, "st", listOf(row(1, "A Club", 9, true)), 1L)
        val back = League.table(m, "st").single()
        assertEquals(true, back.uzm)
        val m2 = League.merge(m, "st", listOf(row(1, "A Club", 12, null)), 2L)   // leitura sem imagem não apaga o selo
        assertEquals(true, League.table(m2, "st").single().uzm)
    }

    // leitura da tela de Tática gravada com o nome da competição sujo pelo OCR ("Brasileirãão") continua sendo da MESMA partida
    @Test fun playedRecordFoundDespiteNoisyCompetitionName() {
        fun rec(id: String, n: Int) = org.json.JSONObject().put("id", id).put("fields", org.json.JSONObject().also { f -> for (i in 0 until n) f.put("f$i", "x") })
        val others = listOf(
            rec("3|brasileiraouzm|43|20|internacional", 3),
            rec("3|brasileiraaouzm|43|20|internacional", 7),
            rec("3|brasileiraouzmcopa|43|20|internacional", 9),   // Copa: outro tipo
            rec("3|brasileiraouzm|43|21|botafogo", 9))
        val got = PlayedTactic.fuzzyRecord(others, 3, 20, "Internacional", "", "Brasileirão UZM")!!
        assertEquals("3|brasileiraaouzm|43|20|internacional", got.optString("id"))      // mais campos entre os da Liga
        assertEquals("3|brasileiraouzmcopa|43|20|internacional", PlayedTactic.fuzzyRecord(others, 3, 20, "Internacional", "#copa", "Brasileirão UZM")!!.optString("id"))
        assertNull(PlayedTactic.fuzzyRecord(others, 2, 20, "Internacional", "", "x"))   // outro slot nunca
        assertNull(PlayedTactic.fuzzyRecord(others, 3, 22, "Internacional", "", "x"))   // outra rodada nunca
    }
}

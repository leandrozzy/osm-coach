package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 53ª rodada (diagnóstico 04/12 17:33, só o slot 1): o cadastro de clubes não pode encolher por limpeza agressiva. */
class Round21Test {
    private fun reg(vararg n: String): ArrayList<Clubs.Club> {
        val l = ArrayList<Clubs.Club>()
        n.forEach { Clubs.learn(l, it, "calendario", true, 1L); Clubs.learn(l, it, "classificacao", false, 1L) }
        return l
    }

    @Test fun listDoesNotCloseBeforeTheLeagueTotal() {
        val nomes = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro", "Inter Praia", "Juventude Sul", "Karlsruhe Velho")
        val l = reg(*nomes.toTypedArray())
        assertFalse(Clubs.carouselActive(l, 20))      // liga de 38 rodadas = 20 clubes: com 11 a lista NÃO é oficial
        assertTrue(Clubs.prune(l, 20).isEmpty())
        assertEquals(11, l.size)
    }

    @Test fun realClubsWithOneSourceSurviveWhileListIsOpen() {
        val l = reg("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro", "Inter Praia", "Juventude Sul")
        Clubs.learn(l, "Fortuna Düsseldorf", "classificacao", false, 1L)   // só 1 fonte, mas a lista ainda não fechou (20 clubes)
        assertTrue(Clubs.prune(l, 20).isEmpty())
        assertNotNull(Clubs.find(l, "Fortuna Düsseldorf"))
    }

    @Test fun expectedClubsFromRoundTotal() {
        fun f(t: String, type: String? = null): Map<String, StoredField> = buildMap {
            put(K.ROUND_TOTAL, StoredField(t, 1.0, 1L))
            if (type != null) put(K.COMP_TYPE, StoredField(type, 1.0, 1L))
        }
        assertEquals(20, Clubs.expected(f("38")))
        assertNull(Clubs.expected(f("38", "Batalha")))
        assertNull(Clubs.expected(f("7")))
    }

    @Test fun nickOnlyRowTakesClubFromRegistryNick() {
        val l = ArrayList<Clubs.Club>()
        val c = Clubs.learn(l, "Alemannia Aachen", "carrossel", true, 1L, "Mandiolo")!!
        assertEquals("Mandiolo", c.nick)
        val hit = l.firstOrNull { it.nick?.let { k -> Txt.sim(Txt.key(k), Txt.key("Mandiolo")) >= 0.85 } == true }?.name
        assertEquals("Alemannia Aachen", hit)
    }

    @Test fun roundTotalWithCupPhasesNeedsConfirmedRegistry() {
        val f = mapOf(K.ROUND_TOTAL to StoredField("43", 1.0, 1L))
        val nomes = listOf("Atlas Norte", "Borussia Leste", "Cruzeiro Sul", "Dinamo Oeste", "Esporte Vale", "Fortuna Alta", "Gremio Baixo", "Hertha Centro", "Inter Praia", "Juventude Sul",
            "Karlsruhe Velho", "Lazio Baixa", "Mainz Leste", "Nurnberg Sul", "Osnabruck Alto", "Paderborn Verde", "Quilmes Norte", "Rapid Centro", "Schalke Oeste", "Tigre Branco")
        val l = reg(*nomes.take(12).toTypedArray())
        assertNull(Clubs.expected(f, l))                       // faltam clubes: a lista segue aberta
        val full = reg(*nomes.toTypedArray())
        assertEquals(20, Clubs.expected(f, full))              // 43 = 38 + 5 de copa
        assertTrue(Clubs.carouselActive(full, 20))
    }

    @Test fun truncatedNameOfOneSourceIsNotANewClub() {
        val l = reg("VfB Stuttgart II", "Atlas Norte")
        Clubs.learn(l, "VfB Stuttgart", "carrossel", true, 2L)
        val gone = Clubs.prune(l, null)
        assertEquals(listOf("VfB Stuttgart (nome cortado)"), gone)
        assertEquals(2, l.size)
    }
}

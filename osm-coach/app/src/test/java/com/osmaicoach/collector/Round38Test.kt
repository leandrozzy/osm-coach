package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 81ª rodada: "Europa Point" não é "Europa" (escudo/nome real trocados) e a Base não duplica grafias de clube. */
class Round38Test {
    @Test fun europaPointNaoEEuropa() {
        assertFalse(CrestWeb.sameClub("Europa Point", "Europa"))
        assertFalse(CrestWeb.sameClub("Europa Point", "Europa FC"))
        assertTrue(CrestWeb.sameClub("Europa Point", "Europa Point FC"))
        assertTrue(CrestWeb.sameClub("Europa", "Europa FC"))
    }

    @Test fun jogoAbreviaNomeDaWebAindaVale() {
        assertTrue(CrestWeb.sameClub("Bayern", "FC Bayern München"))
        assertTrue(CrestWeb.sameClub("Fortuna Düsseldorf", "Fortuna Düsseldorf 1895"))
    }

    @Test fun pickPathNaoPegaOutroClube() {
        val paths = listOf("logos/gibraltar/Europa.svg")
        assertNull(CrestWeb.pickPath("Europa Point", paths))
    }

    private fun reg(vararg n: String) = n.mapIndexed { i, x -> Clubs.Club("c$i", x, mutableListOf(), 3, true, mutableSetOf("classificacao"), 0L, mutableMapOf(), "") }

    @Test fun baseUsaGrafiaDoCadastroEDescartaLixo() {
        val r = reg("Europa Point", "Lincoln Red Imps", "Mons Calpe", "FC Hound Dogs", "Glacis United", "Lions Gibraltar", "St Joseph's", "College 1975")
        val c = Clubs.baseCanon(r)
        assertEquals("Europa Point", c("Eurapa Point", "liga"))
        assertEquals("Europa Point", c("Europa Point", "meu"))
        assertEquals("Europa", c("Europa", "rival"))          // clube real que o cadastro ainda não tem: entra como foi lido
        assertNull(c("Uzm Vs Iri", "adversario"))
        assertNull(c("OGO1ɔ7", "liga"))
    }
}

package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round46Test {
    @Test fun goalsContradictCatchesLastRowCut() {
        // "0V 4E 0D" com gols 2×11: J4 V0 E4 D0 Pts4 fecha a conta, mas gols contradizem (sofreu mais sem derrota)
        assertTrue(League.goalsContradict(listOf(4, 0, 4, 0, 4), Pair(2, 11)))
        assertFalse(League.goalsContradict(listOf(4, 1, 1, 2, 4), Pair(5, 6)))
        assertFalse(League.goalsContradict(listOf(4, 0, 4, 0, 4), null))
    }

    @Test fun expTestTextExplainsWhenEmpty() {
        assertTrue(StatusText.expTest(null).first().startsWith("Nenhum teste"))
        val j = """[{"at":1,"round":5,"rival":"X","a":"4-3-3 A • Alas","b":"4-4-2 A • Passe","gap":0.02,"usedA":3,"usedB":1}]"""
        assertTrue(StatusText.expTest(j).first().contains("J5 vs X"))
    }

    @Test fun a11yTextWithoutAndWithResult() {
        assertTrue(StatusText.a11y(null).first().contains("toque UMA vez na bolha"))
        val j = """{"verdict":"o OSM NÃO expõe texto","nodes":12,"withText":0,"withViewId":0,"package":"com.x","sample":[]}"""
        assertTrue(StatusText.a11y(j).first().contains("NÃO expõe"))
    }
}

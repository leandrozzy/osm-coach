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

class Round46bTest {
    private fun L(t: String, x: Float, y: Float) = Fx.line(t, x, y)
    private fun rows(lastY: Float): List<League.Row> {
        val ls = ArrayList<OcrLine>()
        ls += L("Classificação", 0.04f, 0.14f); ls += L("Lista de treinadores", 0.12f, 0.13f); ls += L("Valor do plantel", 0.21f, 0.13f)
        val data = listOf(listOf(4, 3, 0, 1, 9), listOf(4, 1, 1, 2, 4), listOf(4, 0, 0, 4, 0))
        val goals = listOf("9-3", "5-6", "2-11"); val names = listOf("FC Hound Dogs", "Lynx", "Bruno's Magpies")
        for (i in data.indices) { val y = if (i == 2) lastY else lastY - 0.1f * (2 - i)
            ls += L("${9 + i}", 0.02f, y); ls += L(names[i], 0.12f, y)
            data[i].forEachIndexed { k, n -> ls += L("$n", 0.74f + k * 0.034f, y) }
            ls += L(goals[i], 0.97f, y) }
        return League.readStandings(Fx.ocr(*ls.toTypedArray()))!!
    }
    // linha colada na borda de baixo (y 0,98) com os 5 números e os gols lidos agora conta (antes só até 0,955)
    @Test fun midRowControl() { assertTrue(rows(0.55f).any { it.club.contains("Bruno") }) }
    @Test fun bottomEdgeRowWithAllNumbersIsRead() { assertTrue(rows(0.98f).any { it.club.contains("Bruno") }) }
}

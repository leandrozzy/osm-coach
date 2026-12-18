package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Lote 18/12 — cota da nacionalidade: só os menores déficits comprovados precisam jogar mais; desconhecido não é zero. */
class Round62Test {
    private val rules = SlotRules.parse("✅ Obrigatório ter *5* jogadores da nacionalidade da liga, e cada jogador entrar em campo *5* vezes no mínimo.")
    private fun chk(games: List<Int?>, round: Int = 40, total: Int = 43): SlotRules.Check {
        val info = games.mapIndexed { i, g -> SlotRules.NativeP("J${i + 1}", g, g != null) }
        return SlotRules.checks(rules, emptyList(), round, total, null, 0L, SlotRules.Extra(natives = info.map { it.name to (it.games ?: 0) }, flagsKnown = true, nativeInfo = info)).first { it.text.contains("nacionalidade") }
    }

    @Test fun onlyThePlayerWithFourNeedsOneMore_reserveWithOneDoesNotMakeItImpossible() {
        val c = chk(listOf(8, 14, 19, 16, 4, 1))   // 3 rodadas restantes
        assertNotEquals(SlotRules.St.BAD, c.st)
        assertTrue(c.how ?: "", (c.how ?: "").contains("J5") && !(c.how ?: "").contains("J6"))
        val plan = SlotRules.natPlan(listOf(8, 14, 19, 16, 4, 1), 5, 5, 3)
        assertEquals(listOf(4), plan.priority)
        assertFalse(plan.impossible); assertFalse(plan.tight)
    }

    @Test fun unknownGamesAreNotZero() {
        val plan = SlotRules.natPlan(listOf(8, 14, 19, 16, null, null), 5, 5, 3)
        assertFalse(plan.impossible)
        assertNotEquals(SlotRules.St.BAD, chk(listOf(8, 14, 19, 16, null, null)).st)
    }

    @Test fun reallyImpossibleStillRed() {
        // falta 1 jogador e o melhor candidato tem 1 jogo (4 a mais) com só 3 rodadas
        assertTrue(SlotRules.natPlan(listOf(8, 14, 19, 16, 1), 5, 5, 3).impossible)
        assertEquals(SlotRules.St.BAD, chk(listOf(8, 14, 19, 16, 1)).st)
        // faltam elenco: só 4 da nacionalidade
        assertEquals(SlotRules.St.BAD, chk(listOf(8, 14, 19, 16)).st)
    }

    @Test fun tightStaysRed() {
        assertEquals(SlotRules.St.BAD, chk(listOf(8, 14, 19, 16, 4), round = 42).st)   // 1 rodada, 1 jogo: sem folga
    }

    @Test fun twoMissingTakeTheTwoSmallestDeficits() {
        val p = SlotRules.natPlan(listOf(8, 14, 19, 3, 4, 1), 5, 5, 5)
        assertEquals(setOf(3, 4), p.priority.toSet())   // faltam 2: déficits 2 e 1; o de 1 jogo (déficit 4) fica de fora
    }
}

package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auditoria 527 (itens 09, 10, 11): regras puras. */
class Round30Test {
    // ---- 10: restauração não destrutiva
    @Test fun restoreNeverOverwritesNewerData() {
        assertTrue(DiagRestore.writeField(null, 100L))          // não existe: grava
        assertTrue(DiagRestore.writeField(50L, 100L))           // mais velho: atualiza
        assertFalse(DiagRestore.writeField(200L, 100L))         // mais novo: mantém
        assertFalse(DiagRestore.writeRow(101L, 100L))
        assertTrue(DiagRestore.writeRow(100L, 100L))
    }

    @Test fun cidSeparatesTypeEditionAndPhase() {
        val liga = MatchIdentity.cid(1, "eA", MatchIdentity.LIGA, 14)
        val copa = MatchIdentity.cid(1, "eA", MatchIdentity.COPA, 14, "Oitavos de final")
        val outraEdicao = MatchIdentity.cid(1, "eB", MatchIdentity.LIGA, 14)
        assertTrue(liga != copa && liga != outraEdicao && copa != outraEdicao)
        assertEquals(liga, MatchIdentity.cid(1, "eA", MatchIdentity.LIGA, 14))
    }

    // ---- 11: varredura completa em lotes, cursor persistido, janela de 7 dias, estados
    @Test fun catalogCoverageAdvancesUntilAllCombinationsAreSwept() {
        val size = TipsWeekly.catalog().size
        var cursor = 0; var swept = 0; var batches = 0; val seen = HashSet<String>()
        while (swept < size && batches < 100) {
            val qs = TipsWeekly.queries(cursor)
            seen.addAll(qs); cursor = (cursor + qs.size) % size; swept += qs.size; batches++
        }
        assertEquals(size, seen.size)                       // 120/120 combinações consultadas
        assertTrue(batches <= size)
    }

    @Test fun windowIsSevenDaysAfterSuccessAndBackoffAfterFailure() {
        assertEquals(1000L + TipsWeekly.WEEK_MS, TipsWeekly.nextAfter(1000L, true, 0))
        assertTrue(TipsWeekly.nextAfter(0L, false, 0) < TipsWeekly.WEEK_MS)
        assertTrue(TipsWeekly.nextAfter(0L, false, 3) > TipsWeekly.nextAfter(0L, false, 0))
        assertEquals(false, TipsWeekly.due(TipsWeekly.State.EMPTY.let { TipsWeekly.State(it.lastTry, null, 5000L, 0, 0, 0, 0, 0, false, emptyList()) }, 1000L, false))
    }

    @Test fun summaryDistinguishesPartialNoNewsAndUnverified() {
        val unverified = TipsWeekly.State(1L, null, 0L, 1, 0, 0, 0, 0, false, emptyList())
        assertTrue(TipsWeekly.summary(unverified, null).startsWith("Não foi possível verificar"))
        val partial = TipsWeekly.State(1L, 1L, 0L, 0, 0, 0, 9, 0, true, emptyList(), swept = 9)
        assertTrue(TipsWeekly.summary(partial, null).startsWith("Busca parcial"))
        val none = TipsWeekly.State(1L, 1L, 0L, 0, 0, 0, 0, 0, true, emptyList(), swept = 0)
        assertTrue(TipsWeekly.summary(none, null).startsWith("Nenhuma novidade"))
        val j = TipsWeekly.State.fromJson(partial.toJson())
        assertEquals(9, j.swept); assertEquals(9, j.cursor)   // persistido
    }

    // ---- 09: sem regra/jogos pendentes lidos, nunca chuta
    @Test fun battleScenarioIsInsufficientWithoutRule() {
        val o = BattleScenario.analyze(78, 60, null, 1, null, null)
        assertTrue(o.insufficient); assertTrue(o.missing.contains("regra de pontuação confirmada"))
    }
}

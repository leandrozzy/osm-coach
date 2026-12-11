package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

class Round47Test {
    private fun f(vararg p: Pair<String, String>) = p.associate { it.first to StoredField(it.second, 0.9, 1L) }

    @Test fun nickShownForHumanRival() {
        assertEquals("Bxnja_RT", rivalNickOf(f(K.RIVAL_NICK to "Bxnja_RT", K.RIVAL_HUMAN to "Sim")))
    }

    @Test fun nickHiddenForCpuOrMissing() {
        assertNull(rivalNickOf(f(K.RIVAL_NICK to "Bxnja_RT", K.RIVAL_HUMAN to "Não")))
        assertNull(rivalNickOf(f(K.RIVAL_HUMAN to "Sim")))
    }

    @Test fun refBankAcceptsAnyScreenKind() {
        assertTrue(RefBank.KINDS.contains("outro"))
        assertTrue(RefBank.label("outro").contains("Outra"))
    }
}

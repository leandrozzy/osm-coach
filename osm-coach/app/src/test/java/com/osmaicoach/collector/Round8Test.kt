package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** Regras da liga na bolha: veemente no limite de treino/craque. */
class Round8Test {
    private fun p(name: String, s: Int, training: Boolean = false) =
        PlayerEntity(2, "MY", Txt.key(name), name, 25, "MC", "MEI", s, "1M", training, false, 0L)
    private val r = SlotRules.parse("Proibido ultrapassar over de treino 95. Proibido craque ultrapassar over 97.")

    private fun alerts(vararg ps: PlayerEntity) = SlotRules.tips(r, ps.toList(), emptySet(), 5, 22, null, 0L).filter { it.title.startsWith("🚫") }

    private fun warns(vararg ps: PlayerEntity) = SlotRules.tips(r, ps.toList(), emptySet(), 5, 22, null, 0L).filter { it.title.startsWith("ATENÇÃO") }

    @Test fun at94IsOnlyAttentionNotRed() {
        assertTrue(alerts(p("Alfa", 94)).isEmpty())                    // ninguém passou de 95: nada de 🚫/anel vermelho
        assertTrue(warns(p("Alfa", 94)).any { it.title.contains("a 1 ponto do limite de over 95") && it.title.contains("Alfa") })
    }

    @Test fun at95ParkedIsAttentionYellow() {
        assertTrue(alerts(p("Beta", 95)).isEmpty())
        assertTrue(warns(p("Beta", 95)).any { it.title.contains("no limite de over 95") && it.title.contains("Beta") })
    }

    @Test fun trainingAt94Or95MustBeRemovedNow() {
        assertTrue(alerts(p("Gama", 94, training = true)).any { it.title.contains("TIRE DO TREINO AGORA") })
        assertTrue(alerts(p("Delta", 95, training = true)).any { it.title.contains("TIRE DO TREINO AGORA") })
    }

    @Test fun farFromLimitHasNoVeementeAlertAndNearIsOnlyInfo() {
        assertTrue(alerts(p("Eps", 80)).isEmpty())
        val tips = SlotRules.tips(r, listOf(p("Zeta", 92)), emptySet(), 5, 22, null, 0L)
        assertTrue(tips.none { it.title.startsWith("🚫") }); assertTrue(tips.any { it.title.startsWith("Perto do limite de treino") })
    }

    @Test fun starAtLimitAndAbove() {
        assertTrue(alerts(p("Eta", 97)).isEmpty())
        assertTrue(warns(p("Eta", 97)).any { it.title.contains("craque no limite") })
        assertTrue(alerts(p("Teta", 98)).any { it.title.contains("ACIMA DO LIMITE DE CRAQUE") })
    }

    @Test fun noRulesNoAlerts() {
        val none = SlotRules.parse("")
        assertTrue(SlotRules.tips(none, listOf(p("X", 95)), emptySet(), 5, 22, null, 0L).isEmpty())
    }

    @Test fun alertsComeFirstInDecisionCard() {
        val f = mapOf(K.ROUND to StoredField("5", 0.9, 0L), K.RIVAL_TEAM to StoredField("Rival", 0.9, 0L))
        val v = TacticDecision.decide(TacticDecision.In(4, f, null, 0L, null, false, null, null, 1L, emptyList(), listOf("🚫 REGRA DA LIGA — NÃO PODE PASSAR DE 95: Alfa (94)")))
        assertTrue(v.lines.first().startsWith("🚫"))
    }
}

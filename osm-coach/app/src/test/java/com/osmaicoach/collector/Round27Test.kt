package com.osmaicoach.collector

import org.junit.Assert.assertEquals
import org.junit.Test

class Round27Test {
    private fun l(t: String, x: Float, y: Float, w: Float = 0.1f) = Fx.line(t, x, y, w)

    /** Tela da batalha com o cabeçalho "Jornada 9" no topo (57 VS 72) e linhas de resultado abaixo ("0 - 1"). */
    @Test fun headerStyleBattleScreenIsRead() {
        val o = Fx.ocr(l("Jornada 9", 0.50f, 0.05f), l("UzMitaofc", 0.095f, 0.145f, 0.12f), l("57", 0.43f, 0.145f, 0.03f), l("VS", 0.495f, 0.145f, 0.03f), l("72", 0.56f, 0.145f, 0.03f), l("IRAN Silent Killers", 0.875f, 0.145f, 0.18f),
            l("Vitória", 0.20f, 0.35f), l("0 - 1", 0.50f, 0.35f, 0.05f), l("Derrota", 0.80f, 0.35f))
        val r = Battle.parseVs(o)
        assertEquals(1, r.size)
        assertEquals(9, r[0].round); assertEquals(57, r[0].aggL); assertEquals(72, r[0].aggR)
        assertEquals("UzMitaofc", r[0].left); assertEquals("IRAN Silent Killers", r[0].right)
        assertEquals('L', Battle.mySide("uzMitaofc", r[0].left, r[0].right))
    }

    @Test fun myNameCanBeTheManagerNickAndSeveralNames() {
        assertEquals('R', Battle.mySide("uzMitaofc", "Vllaznia Shkoder", "leandrozzy"))
        assertEquals('L', Battle.mySide("Meu Clube, outro", "Meu Clube", "Vllaznia Shkoder"))
        val j = Battle.store(null, Battle.Parsed("Vllaznia Shkoder", "leandrozzy", 3, 0, 9, emptyList()), 9, "uzMitaofc", 1L)
        assertEquals("B", Battle.state(j, null, "uzMitaofc")!!.mine)
    }
}

package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Liga × Copa na mesma rodada: cada competição guarda o próprio resultado; legado ambíguo nunca vaza para outro placar nem para o aprendizado. */
class Round33Test {
    private fun m(key: String, label: String, opp: String, res: String?, a: Int?, b: Int?) =
        MatchEntity(1, key, label, 5, null, null, true, a, b, res, opp, null, 0L)

    private val liga = m("L5", "Jornada 5", "Rival Liga", "E", 1, 1)
    private val copa = m("C5", "Copa • Oitavos de final", "Rival Copa", "V", 3, 0)

    @Test fun calendarioEscolheOJogoDoTipoERival() {
        val ms = listOf(liga, copa)
        assertEquals("C5", MatchIdentity.pickCalendar(ms, true, "Rival Copa")?.mkey)
        assertEquals("L5", MatchIdentity.pickCalendar(ms, false, "Rival Liga")?.mkey)
        // rival da Liga com tipo Copa: não cai no jogo de Liga
        assertNull(MatchIdentity.pickCalendar(listOf(liga), true, "Rival Liga"))
        // rival diferente do único jogo de Liga conhecido: não escolhe
        assertNull(MatchIdentity.pickCalendar(listOf(liga), false, "Rival Copa"))
    }

    @Test fun relatorioAntigoDeCopaNaChaveSimplesNaoContaComoLiga() {
        assertTrue(ReportKey.isCupJson(JSONObject().put("mtype", "Copa").toString()))
        assertTrue(ReportKey.isCupJson(JSONObject().put("stage", "Oitavos-de-final").toString()))
        assertFalse(ReportKey.isCupJson(JSONObject().put("mtype", "Liga").toString()))
        assertFalse(ReportKey.isCupJson("{}"))
    }

    @Test fun aprendizadoNaoRecebeResultadoDeOutraCompeticao() {
        val matches = listOf(liga.copy(result = "V", scoreMine = 2, scoreOpp = 0), copa.copy(result = "D", scoreMine = 0, scoreOpp = 3))
        val tl = JSONObject().put("round", 5).put("rival", "Rival Liga").put("mtype", "Liga")
        assertEquals("L5", Director.tacticMatch(tl, 5, matches)?.mkey)
        val tc = JSONObject().put("round", 5).put("rival", "Rival Copa").put("mtype", "Copa")
        assertEquals("C5", Director.tacticMatch(tc, 5, matches)?.mkey)
        // tática de Liga sem resultado de Liga na rodada: não pega o resultado da Copa
        assertNull(Director.tacticMatch(tl, 5, listOf(copa.copy(result = "D", scoreMine = 0, scoreOpp = 3))))
        // tlog antigo sem tipo e sem rival que distinga: ambíguo = nada
        assertNull(Director.tacticMatch(JSONObject().put("round", 5), 5, matches))
        // tlog antigo sem tipo, o rival distingue
        assertEquals("L5", Director.tacticMatch(JSONObject().put("round", 5).put("rival", "Rival Liga"), 5, matches)?.mkey)
    }

    @Test fun mesmoRivalLigaECopaNaoMisturaTatica() {
        // relatório de Copa nunca liga à tática de Liga, nem à sem tipo quando o rival é o mesmo nos dois tipos
        assertFalse(MatchIdentity.tlogTypeOk("Liga", true, true))
        assertFalse(MatchIdentity.tlogTypeOk("", true, true))
        assertTrue(MatchIdentity.tlogTypeOk("Copa", true, true))
        assertTrue(MatchIdentity.tlogTypeOk("Liga", false, true))
        assertFalse(MatchIdentity.tlogTypeOk("Copa", false, true))
        assertTrue(MatchIdentity.tlogTypeOk("", false, false))
    }
}

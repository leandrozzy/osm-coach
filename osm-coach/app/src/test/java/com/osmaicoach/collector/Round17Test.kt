package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 44ª rodada: identidade da partida, aprendizado com prova, conjunto candidato, busca semanal e cobertura formação × estilo. */
class Round17Test {
    private fun sf(v: String) = StoredField(v, 0.9, 1L)
    private fun log(extra: JSONObject.() -> Unit = {}) = JSONObject().put("result", "D").put("usage", PlayedTactic.SEGUIU)
        .put("eid", "e1").put("cid", "1|e1|Liga|R5").put("mtype", "Liga").apply(extra)

    // ---- identidade
    @Test fun cidSeparatesTypeSlotEditionAndPhase() {
        val a = MatchIdentity.cid(1, "e1", "Liga", 5)
        assertNotEquals(a, MatchIdentity.cid(1, "e1", "Copa", 5))
        assertNotEquals(a, MatchIdentity.cid(2, "e1", "Liga", 5))
        assertNotEquals(a, MatchIdentity.cid(1, "e2", "Liga", 5))
        assertNotEquals(MatchIdentity.cid(1, "e1", "Copa", 5, "Oitavos"), MatchIdentity.cid(1, "e1", "Copa", 5, "Quartos"))
        assertEquals(a, MatchIdentity.cid(1, "e1", "Liga", 5))
    }

    // ---- aprendizado só com prova
    @Test fun learnableNeedsIdentityResultAndFullConfirmation() {
        assertTrue(PlayedTactic.learnable(log()))
        assertNull(PlayedTactic.excludedReason(log()))
        assertFalse(PlayedTactic.learnable(log { remove("eid") }))
        assertEquals("partida sem identidade confirmada", PlayedTactic.excludedReason(log { remove("eid") }))
        assertFalse(PlayedTactic.learnable(log { put("result", JSONObject.NULL) }))
        assertFalse(PlayedTactic.learnable(log { remove("usage") }))                       // legado
        assertEquals("registro legado (sem leitura da tática jogada)", PlayedTactic.excludedReason(log { remove("usage") }))
        assertFalse(PlayedTactic.learnable(log { put("usage", PlayedTactic.NAO) }))        // sugerida/herdada
        assertFalse(PlayedTactic.learnable(log { put("usage", PlayedTactic.ALTEROU) }))    // alterou sem leitura completa
        assertTrue(PlayedTactic.learnable(log { put("usage", PlayedTactic.ALTEROU).put("appliedFull", true) }))
        assertFalse(PlayedTactic.learnable(log { put("ambiguous", true) }))
    }

    @Test fun excludedStillCountsInDescriptiveTotals() {
        // legado/sugerido não aprende, mas não some do total de resultados
        assertTrue(PlayedTactic.attributable(log { remove("usage") }))
        assertFalse(PlayedTactic.attributable(log { put("usage", PlayedTactic.NAO) }))
    }

    // ---- selo da tática montada
    private fun plan() = JSONObject().put("forRound", "5").put("matchAt", "100").put("formation", "4-3-3 B").put("playStyle", "Jogo de passe")
        .put("tackle", "Normal").put("marking", "Zona").put("offside", "Não").put("advAttack", "").put("advMid", "").put("advDef", "")
        .put("pressure", 60).put("mentality", 50).put("tempo", 40)

    @Test fun mountSealIgnoresOcrJitterButNotSliderOrOffside() {
        val base = Director.mountSig(plan())
        assertEquals(base, Director.mountSig(plan().put("pressure", 61)))       // jitter ±1
        assertEquals(base, Director.mountSig(plan().put("tempo", 38)))
        assertNotEquals(base, Director.mountSig(plan().put("pressure", 70)))    // mudança material
        assertNotEquals(base, Director.mountSig(plan().put("mentality", 65)))
        assertNotEquals(base, Director.mountSig(plan().put("offside", "Sim")))
        assertNotEquals(base, Director.mountSig(plan().put("advAttack", "Aberto")))
        assertNotEquals(base, Director.mountSig(plan().put("forRound", "6")))
    }

    // ---- recorte e conjunto candidato
    private fun ctx(home: String, rf: String, rs: String, human: Boolean = true) = mapOf(
        K.RIVAL_HUMAN to sf(if (human) "Sim" else "Não"), K.HOME to sf(home), K.RIVAL_FORMATION to sf(rf), K.RIVAL_PLAN to sf(rs))

    @Test fun egnatiaContextsAreNotAnalogous() {
        val a = LabCandidates.recorte(ctx("Casa", "4-4-2 B", "Jogo de passe"), 2)    // 71×69
        val b = LabCandidates.recorte(ctx("Fora", "4-3-3 B", "Jogo de passe"), -7)   // 75×82
        assertNotEquals(a, b)
        assertTrue(a.contains("Casa")); assertTrue(b.contains("Fora")); assertTrue(b.contains("inferior"))
    }

    @Test fun superiorOrPasseIsNewRecorteAndFirstFocusOnlyHumanAwayWings() {
        val wingsAway = ctx("Fora", "4-3-3 B", "Jogar pelas alas")
        assertTrue(LabCandidates.firstFocus(wingsAway))
        assertFalse(LabCandidates.firstFocus(ctx("Fora", "4-3-3 B", "Jogo de passe")))
        assertFalse(LabCandidates.firstFocus(ctx("Casa", "4-3-3 B", "Jogar pelas alas")))
        assertFalse(LabCandidates.firstFocus(ctx("Fora", "4-3-3 B", "Jogar pelas alas", human = false)))
        assertNotEquals(LabCandidates.recorte(wingsAway, -7), LabCandidates.recorte(wingsAway, 7))
    }

    private fun cand(f: String, s: String, pts: Double) = Director.Cand(
        Tactic(f, s, 50, 50, 50, "Zona", "Não", "Normal", "", "", "", emptyList()), emptyList(), pts)

    @Test fun selectKeepsBaseFirstAndNeverForcesMissingFamilies() {
        val cands = listOf(cand("4-3-3 B", "Jogo de passe", 1.8), cand("4-4-2 A", "Contra-ataque", 1.7), cand("3-5-2 A", "Bola longa", 1.5))
        val es = LabCandidates.select(cands, "4-3-3" to "Jogo de passe", true) { it.points to it.points - 0.3 }
        assertEquals("Plano base (referência)", es.first().role)
        assertTrue(es.none { it.formation.startsWith("4-5-1") || it.formation.startsWith("5-3-2") })   // não comporta: não aparece
        val with = LabCandidates.select(cands + cand("4-5-1 A", "Remate à vista", 1.2) + cand("5-3-2 A", "Contra-ataque", 1.1), "4-3-3" to "Jogo de passe", true) { it.points to it.points - 0.3 }
        assertTrue(with.any { it.formation.startsWith("4-5-1") }); assertTrue(with.any { it.formation.startsWith("5-3-2") })
        val noFocus = LabCandidates.select(cands + cand("4-5-1 A", "Remate à vista", 1.2), "4-3-3" to "Jogo de passe", false) { it.points to it.points - 0.3 }
        assertTrue(noFocus.none { it.role.startsWith("Família 4-5-1") })
    }

    @Test fun technicalTieKeepsBasePlan() {
        val a = LabCandidates.Entry("base", "4-3-3 B", "Jogo de passe", 1.50, 1.0, "")
        assertTrue(LabCandidates.technicalTie(listOf(a, LabCandidates.Entry("x", "4-4-2 A", "Contra-ataque", 1.53, 1.0, ""))))
        assertFalse(LabCandidates.technicalTie(listOf(a, LabCandidates.Entry("x", "4-4-2 A", "Contra-ataque", 1.80, 1.0, ""))))
    }

    // ---- busca semanal (relógio simulado)
    private fun st(next: Long, fails: Int = 0) = TipsWeekly.State(0L, null, next, fails, 0, 0, 0, 0, false, emptyList())

    @Test fun weeklyScheduleUsesSimulatedClock() {
        val t0 = 1_000_000_000_000L
        assertTrue(TipsWeekly.due(st(0), t0, false))                       // 1ª vez
        val next = TipsWeekly.nextAfter(t0, true, 0)
        assertEquals(t0 + TipsWeekly.WEEK_MS, next)
        assertFalse(TipsWeekly.due(st(next), t0 + 3 * 86_400_000L, false))   // reiniciar o app não repete
        assertTrue(TipsWeekly.due(st(next), t0 + 7 * 86_400_000L + 1, false)) // semana pendente recuperada
        assertTrue(TipsWeekly.due(st(next), t0 + 1000, true))                // botão manual ignora a janela
        // falha: espera progressiva, nunca passa de 3 dias
        assertTrue(TipsWeekly.nextAfter(t0, false, 0) < TipsWeekly.nextAfter(t0, false, 2))
        assertTrue(TipsWeekly.nextAfter(t0, false, 9) - t0 <= 3 * 86_400_000L)
    }

    @Test fun queriesRotateThroughEveryFormationAndStyle() {
        val cat = TipsWeekly.catalog()
        assertEquals(Formations.OSM.size * Osm.STYLES.size, cat.size)
        val seen = HashSet<String>(); var cur = 0
        repeat(cat.size) { seen.addAll(TipsWeekly.queries(cur, emptyList(), 3)); cur += 3 }
        assertEquals(cat.size, seen.size)
        assertTrue(TipsWeekly.queries(0, listOf("4-4-2 B" to "Jogo de passe")).first().startsWith("4-4-2 B"))
    }

    @Test fun blockedSourcesAreRecordedNotBypassed() {
        assertNotNull(TipsWeekly.blocked(0, null)); assertNotNull(TipsWeekly.blocked(403, ""))
        assertNotNull(TipsWeekly.blocked(429, "")); assertNotNull(TipsWeekly.blocked(503, ""))
        assertNotNull(TipsWeekly.blocked(200, "<html>Please verify you are human captcha</html>"))
        assertNull(TipsWeekly.blocked(200, "{\"ok\":1}"))
    }

    private fun tip(url: String, ex: String?, kind: String = "relato", f: String? = "4-4-2 B", s: String? = "Jogo de passe", ver: Long = 10L) =
        Tips.Tip(url, "Reddit", "t", "a", null, ver, f, s, null, ex, "x", kind)

    @Test fun newPublicationCountsAndCopiesCountOnce() {
        val old = listOf(tip("https://a.com/1", "use 4-4-2 B com jogo de passe contra alas"))
        val out = TipsWeekly.process(old, listOf(
            tip("https://b.com/2", "outra dica nova sobre 4-4-2 B e passe"),
            tip("https://c.com/3", "outra dica nova sobre 4-4-2 B e passe"),          // copiada
            tip("https://a.com/1", "use 4-4-2 B com jogo de passe contra alas", ver = 99L)))   // já conhecida: renova
        assertEquals(1, out.newCount); assertEquals(1, out.copies)
        assertEquals(2, out.tips.size)
    }

    @Test fun offlineOrNothingFoundKeepsBase() {
        val old = listOf(tip("https://a.com/1", "dica"))
        val out = TipsWeekly.process(old, emptyList())
        assertEquals(1, out.tips.size); assertEquals(0, out.newCount)
    }

    @Test fun officialChangeMarksCommunityTipsForReviewWithoutDeleting() {
        val old = listOf(tip("https://a.com/1", "dica comunidade 4-4-2 B"))
        val out = TipsWeekly.process(old, listOf(tip("https://help.onlinesoccermanager.com/x", "mudança oficial no 4-4-2 B", kind = "oficial")))
        assertEquals(1, out.reviewMarked)
        assertEquals(2, out.tips.size)
        assertTrue(out.tips.first { it.url == "https://a.com/1" }.review)
    }

    @Test fun videoWithTitleOnlyIsNotARecipe() {
        val t = TipsWeekly.toTips(listOf(TipsWeekly.Found("https://youtu.be/x", "YouTube", "titulo", "4-4-2 B guia", "canal", null, "")), 5L)
        assertEquals(1, t.size); assertEquals("titulo", t[0].kind); assertNull(t[0].formation); assertNull(t[0].playStyle)
        assertTrue(t[0].demonstrates.contains("NÃO"))
    }

    // ---- toda formação × todo estilo pelo MESMO motor, só com combinação executável
    @Test fun everyFormationAndStyleGoesThroughTheSameEngineAndValidator() {
        val squad = EngineTest().squad()
        var ok = 0
        for (f in Formations.BASES) for (s in Osm.STYLES) {
            val v = Formations.variant(f, s)
            assertEquals(f, Formations.base(v))
            assertNotNull(Formations.canonical(v))
            val l = TacticEngine.lineup(v, squad)
            if (l != null && l.first.flatten().count { it != null } == 11) ok++      // elenco insuficiente = não aparece, nunca inventa
        }
        assertTrue(ok > 0)
        // 3 confrontos fora das alas respondem pelo mesmo motor, sem caminho especial
        for ((rf, rs) in listOf("4-4-2 B" to "Jogo de passe", "5-3-2 A" to "Contra-ataque", "4-5-1 A" to "Remate à vista")) {
            val inp = TacticEngine.Input(squad, 75, 82, true, rf, null, null, null, false, emptyList())
            val r = TacticEngine.recommend(inp)
            assertNotNull("$rf/$rs", r)
            assertNotNull(Formations.canonical(r!!.tactic.formation))
        }
    }
}

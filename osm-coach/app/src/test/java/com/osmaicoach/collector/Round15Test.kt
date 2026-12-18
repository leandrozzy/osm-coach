package com.osmaicoach.collector

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rodada "histórico e decisões": limpeza sem apagar gol, virada de temporada, vínculo de partida, gráficos, Batalha, Flow. Dados descartáveis. */
class Round15Test {
    private fun m(round: Int, rival: String, label: String = "Jornada $round", key: String = "L$round", res: String? = "V", slot: Int = 1) =
        MatchEntity(slot, key, label, round, null, null, true, 2, 1, res, rival, null, 0L)

    // ---------------------------------------------------------------- 1. histórico
    @Test fun cleanKeepsRealGoalAt8WithAssistAndGoalWithoutMinute() {
        val j = JSONObject().put("events", JSONArray().put("8' (casa) gol de Christie (com assistência)").put("?' (visitante) gol de Dieguinho").put("4' (casa) gol de Demirovic"))
        assertFalse(ReportClean.clean(j))
        assertEquals(3, j.getJSONArray("events").length())
    }

    @Test fun cleanOnlyDropsAppButtonText() {
        val j = JSONObject().put("events", JSONArray().put("8' (casa) gol de Christie").put("Encerrar"))
        assertTrue(ReportClean.clean(j))
        assertEquals(1, j.getJSONArray("events").length())
        assertEquals("8' (casa) gol de Christie", j.getJSONArray("events").getString(0))
    }

    @Test fun ratingsPageNeverBecomesGoalMinutes() {
        val o = Fx.ocr(Fx.line("6. Cresswell", 0.1f, 0.30f, 0.1f), Fx.line("8", 0.5f, 0.30f, 0.02f), Fx.line("9. Andrés", 0.9f, 0.40f, 0.08f), Fx.line("4", 0.5f, 0.40f, 0.02f))
        val ev = Parsers.matchResult(o).matchReport?.events ?: emptyList()
        assertTrue(ev.toString(), ev.none { it.contains(" gol de ") })
    }

    // ---------------------------------------------------------------- 1. arquivo da temporada
    private class FakeIo(val failWriteAt: String? = null, val corrupt: String? = null) : SeasonArchive.PlanIo {
        val db = HashMap<String, PlanEntity>()
        override suspend fun read(slot: Int, kind: String) = db[kind]
        override suspend fun write(p: PlanEntity) {
            if (p.kind == failWriteAt) throw java.io.IOException("falha simulada")
            db[p.kind] = if (p.kind == corrupt) p.copy(json = p.json + "x") else p
        }
        override suspend fun remove(slot: Int, kind: String) { db.remove(kind) }
    }
    private fun moves() = listOf(
        SeasonArchive.Move("league", "old_X1_league", "{\"st\":1}", 1L),
        SeasonArchive.Move("mr_R3", "old_X1_mr_R3", "{\"events\":[\"8' (casa) gol de A\"]}", 2L),
        SeasonArchive.Move("tlog_R3", "tlog_X1_R3", "{\"round\":3}", 3L))

    @Test fun archiveCopiesVerifiesThenRemoves() = runBlocking {
        val io = FakeIo(); for (mv in moves()) io.db[mv.from] = PlanEntity(1, mv.from, mv.json, mv.at)
        SeasonArchive.archive(io, 1, moves())
        assertTrue(moves().all { io.db[it.to]?.json == it.json })
        assertTrue(moves().none { io.db.containsKey(it.from) })
    }

    @Test fun failureWhileWritingRemovesNothing() = runBlocking {
        val io = FakeIo(failWriteAt = "old_X1_mr_R3"); for (mv in moves()) io.db[mv.from] = PlanEntity(1, mv.from, mv.json, mv.at)
        val r = runCatching { SeasonArchive.archive(io, 1, moves()) }
        assertTrue(r.isFailure)
        assertTrue("originais intactos", moves().all { io.db.containsKey(it.from) })
    }

    @Test fun badCopyIsDetectedAndOriginalsKept() = runBlocking {
        val io = FakeIo(corrupt = "old_X1_league"); for (mv in moves()) io.db[mv.from] = PlanEntity(1, mv.from, mv.json, mv.at)
        assertTrue(runCatching { SeasonArchive.archive(io, 1, moves()) }.isFailure)
        assertTrue(moves().all { io.db.containsKey(it.from) })
    }

    @Test fun seasonTurnNeedsTwoCoherentReads() {
        // 1ª leitura de reinício (2 jogadas depois de 20): só espera
        val (t1, s1) = SeasonArchive.turn(null, 2, 20); assertEquals(SeasonArchive.Turn.WAIT, t1); assertNotNull(s1)
        // 2ª leitura coerente (3): arquiva
        assertEquals(SeasonArchive.Turn.ARCHIVE, SeasonArchive.turn(s1, 3, 20).first)
        // leitura parcial (null) ou que não parece reinício (19): ignora e zera
        assertEquals(SeasonArchive.Turn.IGNORE, SeasonArchive.turn(s1, null, 20).first)
        val (t3, s3) = SeasonArchive.turn(s1, 19, 20); assertEquals(SeasonArchive.Turn.IGNORE, t3); assertNull(s3)
        // contraditória (rodada nova anda para trás: 3 e depois 1): não arquiva, recomeça a contagem
        val (_, a) = SeasonArchive.turn(null, 3, 20)
        val (t4, s4) = SeasonArchive.turn(a, 1, 20); assertEquals(SeasonArchive.Turn.WAIT, t4); assertEquals(listOf(1), s4!!.reads)
    }

    // ---------------------------------------------------------------- 1. vínculo
    @Test fun leagueAndCupSameRoundSameRivalDoNotMix() {
        val liga = m(14, "Inter", "Jornada 14", "L14"); val copa = m(14, "Inter", "Copa • Oitavos", "C:14")
        val ms = listOf(liga, copa)
        val logCopa = JSONObject().put("round", 14).put("rival", "Inter").put("mtype", "Copa")
        assertEquals(MatchIdentity.Link.NONE, MatchIdentity.link(logCopa, liga, ms, "Liga"))
        assertEquals(MatchIdentity.Link.CONFIRMED, MatchIdentity.link(logCopa, copa, ms, "Liga"))
        // log antigo sem tipo, mas sem marca de batalha: ambíguo com 2 candidatas (Liga e Copa)
        val legacy = JSONObject().put("round", 14).put("rival", "Inter")
        assertEquals(MatchIdentity.Link.AMBIGUOUS, MatchIdentity.link(legacy, liga, ms, "Liga"))
    }

    @Test fun ambiguousLegacyLogIsKeptButExcludedFromConfirmedComparisons() {
        val liga = m(14, "Inter", "Jornada 14", "L14"); val copa = m(14, "Inter", "Copa • Oitavos", "C:14")
        val log = JSONObject().put("round", 14).put("rival", "Inter").put("result", "V").put("human", true).put("formation", "4-3-3").put("playStyle", "wings")
            .put("pressure", 50).put("mentality", 50).put("tempo", 50).put("appliedFull", true)
        val games = SlotCharts.build("Liga", listOf(liga, copa), listOf(SlotCharts.RawLog("tlog_R14", log, false)), 1)
        assertEquals(3, games.size)           // nada some: 2 partidas + o log solto
        assertTrue(games.none { it.applied })  // e nenhum conta como "aplicada confirmada"
        assertTrue(games.any { it.key.startsWith("t|") })
    }

    @Test fun sameMatchInDifferentSlotsStaysSeparate() {
        val a = SlotCharts.build("Liga", listOf(m(5, "X", slot = 1)), emptyList(), 1).single()
        val b = SlotCharts.build("Liga", listOf(m(5, "X", slot = 2)), emptyList(), 2).single()
        assertEquals(1, ResultLink.target(a)!!.slot); assertEquals(2, ResultLink.target(b)!!.slot)
    }

    // ---------------------------------------------------------------- 3. gráficos
    private fun g(round: Int, res: String, sf: Int?, sa: Int?, human: Boolean = true, config: String? = null, applied: Boolean = false) =
        SlotCharts.Game("k$round", round, "R$round", "Liga", true, human, res, 1, 0, sf, sa, config, applied, null, null, "parelho (−2 a +2)", false, null, 1, null)

    @Test fun shotsZeroAbsentAndOneSideAreDistinct() {
        val s = SlotDecision.shots(listOf(g(1, "V", 0, 0), g(2, "V", null, null), g(3, "E", 7, null), g(4, "D", 10, 4)))
        assertEquals(2, s.n)                  // só os que têm os dois lados (0×0 conta; ausente e 1 lado não)
        assertEquals(10, s.forSum); assertEquals(4, s.againstSum); assertEquals(2, s.missing)
        val v = ShotsView.of(g(3, "E", 7, null), 10)
        assertNull(v.againstVal); assertNotNull(v.missingLabel)
        assertEquals(0, ShotsView.of(g(1, "V", 0, 0), 10).forVal)
    }

    @Test fun humanPpgIgnoresBots() {
        val p = SlotDecision.humanPpg(listOf(g(1, "V", null, null), g(2, "D", null, null, human = false), g(3, "E", null, null)))
        assertEquals(2, p.n); assertEquals(2.0, p.ppg, 0.001)
    }

    @Test fun filterFromBubbleReachesRightGamesAndNeverWidens() {
        val f = mapOf(K.COMP_TYPE to StoredField("Liga", 1.0, 0L), K.HOME to StoredField("Casa", 1.0, 0L), K.COMPETITION to StoredField("Brasileirão", 1.0, 0L),
            K.MY_STRENGTH to StoredField("80", 1.0, 0L), K.RIVAL_STRENGTH to StoredField("79", 1.0, 0L), K.RIVAL_FORMATION to StoredField("4-3-3", 1.0, 0L))
        val json = TacticDecision.chartFilter(1, f, "atual")
        val flt = SlotCharts.Filter.fromJson(json)!!
        assertEquals("Liga", flt.mode); assertEquals(true, flt.home); assertEquals("parelho (−2 a +2)", flt.bucket); assertEquals("Brasileirão", flt.comp)
        assertTrue(flt.active().any { it.contains("edição atual") })
        fun withF(x: SlotCharts.Game, f: String?) = SlotCharts.Game(x.key, x.round, x.rival, x.mode, x.home, x.human, x.result, x.gf, x.ga, x.shotsFor, x.shotsAgainst, x.config, x.applied, null, f, x.bucket, false, null, 1, null)
        val cf = Formations.canonical("4-3-3") ?: "4-3-3"
        val games = listOf(withF(g(1, "V", 1, 1), cf), withF(g(2, "E", 1, 1), cf), withF(g(3, "D", 1, 1), "4-4-2"), withF(g(4, "D", 1, 1), null))
        assertEquals(2, SlotCharts.apply(games, flt).size)   // 4-4-2 e "formação não lida" ficam de fora (nunca chuta)
        val other = SlotCharts.Filter(mode = "Copa")          // sem jogos de Copa: lista vazia, sem ampliar sozinho
        assertTrue(SlotCharts.apply(games, other).isEmpty())
    }

    @Test fun sliderEvidenceNeedsThreeConfirmedGamesPerSideAndOnlyOneSliderDifferent() {
        fun cfg(p: Int) = "4-3-3 • Jogar pelas alas • P$p • M50 • T50 • a • b • c • d • e • f"
        val hi = (1..3).map { g(it, "V", null, null, config = cfg(60), applied = true) }
        val lo = (4..6).map { g(it, if (it == 4) "E" else "D", null, null, config = cfg(40), applied = true) }
        val ev = SlotDecision.sliderEvidence(hi + lo)
        assertEquals(1, ev.size); assertTrue(ev[0].text().contains("Pressão")); assertTrue(ev[0].text().contains("não prova causa"))
        // só 2 jogos de um lado: não afirma nada
        assertTrue(SlotDecision.sliderEvidence(hi + lo.take(2)).isEmpty())
        // dois sliders diferentes ao mesmo tempo: não compara
        val lo2 = lo.map { g(it.round!!, it.result!!, null, null, config = "4-3-3 • Jogar pelas alas • P40 • M70 • T50 • a • b • c • d • e • f", applied = true) }
        assertTrue(SlotDecision.sliderEvidence(hi + lo2).isEmpty())
    }

    @Test fun conclusionSaysWhatIsMissingAndNeverMakesRuleFromOneGame() {
        val last = g(9, "V", null, null, config = null, applied = false)
        val c = SlotDecision.conclusion(listOf(last), last)
        assertTrue(c.missing.any { it.contains("Tática") }); assertTrue(c.missing.any { it.contains("finalizações") })
        assertTrue(c.lines.joinToString().contains("não tiro conclusão") || c.lines.joinToString().contains("isolado"))
    }

    // ---------------------------------------------------------------- 4. Batalha
    private fun parsed(aggL: Int, aggR: Int, round: Int?) = Battle.Parsed("uzMitaofc", "Rivais FC", aggL, aggR, round, emptyList())

    @Test fun battleNewEditionWithSameTeamsNeedsTwoCoherentReadsAndKeepsOld() {
        var root: JSONObject? = null
        root = Battle.store(root, parsed(78, 60, 10), 10, "uzMitaofc", 1L)
        root = Battle.store(root, parsed(78, 60, 10), 10, "uzMitaofc", 2L)           // releitura: só confirma, não soma
        assertEquals(2, Battle.state(root, null, "x")!!.let { root!!.getJSONObject(Battle.battleId("uzMitaofc", "Rivais FC")).getJSONObject("agg").getJSONObject("10").optInt("n") })
        root = Battle.store(root, parsed(6, 3, 10), 10, "uzMitaofc", 3L)             // 1 leitura contraditória: ignora
        assertEquals(78, Battle.state(root, null, "x")!!.aggA)
        root = Battle.store(root, parsed(6, 3, 10), 10, "uzMitaofc", 4L)             // 2ª igual: edição nova; a antiga fica arquivada
        assertEquals(6, Battle.state(root, null, "x")!!.aggA)
        assertTrue(root!!.keys().asSequence().any { it.contains("#e1") })
    }

    @Test fun battlePartialReadingDoesNotOpenNewEdition() {
        var root: JSONObject? = Battle.store(null, parsed(78, 60, 10), 10, "uzMitaofc", 1L)
        root = Battle.store(root, parsed(78, 60, 10), null, "uzMitaofc", 2L)         // sem jornada lida: nada muda
        assertEquals(78, Battle.state(root, null, "x")!!.aggA)
        assertFalse(root!!.keys().asSequence().any { it.contains("#") })
    }

    @Test fun scenariosAreInsufficientWithoutRule() {
        val o = BattleScenario.analyze(78, 60, null, 1, null, null)
        assertTrue(o.insufficient); assertEquals("Dados insuficientes", o.headline); assertTrue(o.missing.contains("regra de pontuação confirmada"))
    }

    @Test fun drawEnoughOnlyWhenDemonstrated() {
        val rule = BattleScenario.Rule(3, 1, 0)
        // 78×60, nada mais a jogar pelos demais (0): empatar dá 79×61 → garantido
        assertEquals("Empate basta", BattleScenario.analyze(78, 60, rule, 1, 0, 0).headline)
        // adversário ainda pode somar 20: empate não basta, mas vencer (81 > 60+20) garante → precisa vencer
        assertEquals("Precisa vencer", BattleScenario.analyze(78, 60, rule, 1, 0, 20).headline)
        // adversário pode somar 30: nem vencer garante → depende de terceiros, com condições
        val dep = BattleScenario.analyze(78, 60, rule, 1, 0, 30)
        assertEquals("Depende de resultados de terceiros", dep.headline); assertTrue(dep.conditions.isNotEmpty())
        // empate NÃO basta e vitória garante: precisa vencer (diferença curta, demais sem pontos)
        assertEquals("Precisa vencer", BattleScenario.analyze(60, 60, rule, 1, 0, 0).headline)
    }

    // ---------------------------------------------------------------- 2/Flow
    @Test fun flowMessageNeverClaimsPastedAndOnlyClaimsCopyIfCopied() {
        assertTrue(ArtsVideo.flowMessage(true, "app").contains("Cole o prompt no Flow"))
        assertFalse(ArtsVideo.flowMessage(true, "app").contains("colado"))
        assertTrue(ArtsVideo.flowMessage(false, "web").contains("NÃO consegui copiar"))
        assertFalse(ArtsVideo.flowMessage(false, "web").contains("Prompt copiado"))
        assertTrue(ArtsVideo.flowMessage(true, null).contains("não consegui abrir"))
    }

    // ---------------------------------------------------------------- 2/Hoje e abas
    @Test fun todayActionLabels() {
        val base = SlotSummary(1, "Time", true, "Liga", "Liga", "3", "38", "Rival", null, 80, 0L)
        assertEquals(TodayCards.RESULTADO, TodayCards.actionFor(base.copy(needsResult = true), null, 0L).label)
        val reread = TodoItem(1, "🔎", "Reler formação e estilo de jogo do rival", "", 4, 1)
        assertEquals(TodayCards.LER, TodayCards.actionFor(base, reread, 0L).label)
        assertEquals(TodayCards.AJUSTE, TodayCards.actionFor(base, TodoItem(1, "📋", "Ajustar a tática montada no OSM", "", 3, 4), 0L).label)
        assertFalse(TodayCards.actionFor(base, TodoItem(1, "✅", "Tática pronta", "", 1, 4), 0L).pending)
    }

    @Test fun slotTabsKeepAllIds() {
        assertEquals((0..10).toSet(), (SlotTabsLayout.PRIMARY + SlotTabsLayout.MORE).toSet())
        assertEquals(listOf(0, 1, 2, 3, 10, 4, 9), SlotTabsLayout.PRIMARY)
        assertEquals(listOf(5, 6, 7, 8), SlotTabsLayout.MORE)
    }

    @Test fun tacticDecisionKeepsReasonAndSplitsAlerts() {
        val v = TacticDecision.View(TacticDecision.State.AJUSTE, 1, "t", listOf("🚫 NÃO", "outra"), emptyList(), null, true, false, null, null, null, "motivo")
        assertEquals(listOf("🚫 NÃO"), TacticDecision.alertLines(v)); assertEquals(listOf("outra"), TacticDecision.detailLines(v))
        assertEquals("pressão alta", TacticDecision.reasonOf(JSONObject().put("rationale", JSONArray().put("⚠ aviso").put("Chance com esta tática: 50%").put("pressão alta"))))
    }
}

package com.osmaicoach.collector

import org.junit.Assert.*
import org.junit.Test

/** 45ª rodada: melhorias 1.1 a 3.3 (funções puras) + tática × rival humano/CPU. */
class Round45Test {
    private fun game(tactic: String, human: Boolean?, res: String, applied: Boolean) = SlotCharts.Game(
        key = "k${System.nanoTime()}", round = 1, rival = "R", mode = "Liga", home = true, human = human, result = res, gf = null, ga = null, shotsFor = null, shotsAgainst = null,
        config = null, applied = applied, rivalStyle = null, rivalFormation = null, bucket = "x", archived = false, tactic = tactic)

    @Test fun tacticByOpponentSeparatesHumanAndCpu() {
        val g = listOf(
            game("4-3-3 A • Jogo de passe", true, "V", true), game("4-3-3 A • Jogo de passe", true, "D", false), game("4-3-3 A • Jogo de passe", false, "V", true),
            game("5-3-2 • Contra-ataque", false, "E", false), game("5-3-2 • Contra-ataque", null, "V", true)   // rival não identificado fica fora
        )
        val rows = SlotBi.tacticsByOpponent(g)
        val h = rows.first { it.human && it.tactic.startsWith("4-3-3") }
        assertEquals(2, h.n); assertEquals(1, h.conf); assertEquals(1.5, h.ppg, 0.001)
        val c = rows.first { !it.human && it.tactic.startsWith("4-3-3") }
        assertEquals(1, c.n); assertEquals(1, c.conf)
        assertEquals(1, rows.count { it.tactic.startsWith("5-3-2") })
        val txt = EngineReport.oppSection(g)
        assertTrue(txt.contains("Contra HUMANO (2 jogos, 1 confirmados)")); assertTrue(txt.contains("Contra CPU (2 jogos, 1 confirmados)"))
        val js = EngineReport.oppJson(g)
        assertEquals(3, js.length()); assertEquals("humano", js.getJSONObject(0).getString("rival"))
    }

    // ---- 1.1
    @Test fun stretchInvertsDarkBackgroundAndStretchesContrast() {
        val dark = IntArray(100) { if (it < 10) 200 else 40 }      // fundo escuro, texto claro
        val s = OcrZoom.stretch(dark)
        assertTrue("texto vira escuro", s[0] < 60); assertTrue("fundo vira claro", s[50] > 200)
        val light = IntArray(100) { if (it < 10) 60 else 200 }
        val l = OcrZoom.stretch(light); assertTrue(l[0] < 60); assertTrue(l[50] > 200)
    }

    @Test fun rowChecksAreTheSameAsTheReader() {
        assertTrue(OcrZoom.rowConfirmed(listOf(5, 1, 1, 3, 4)))
        assertFalse(OcrZoom.rowConfirmed(listOf(5, 1, 1, 3, 5)))      // Pts errado
        assertFalse(OcrZoom.rowConfirmed(listOf(6, 1, 1, 3, 4)))      // J ≠ V+E+D
        assertTrue(OcrZoom.acceptRow(listOf(5, 1, 3), listOf(5, 1, 1, 3, 4)))
        assertFalse(OcrZoom.acceptRow(listOf(5, 1, 1, 3, 4), listOf(5, 1, 1, 3, 5)))   // não troca leitura que já fecha por uma que não fecha
    }

    // ---- 1.4
    private fun tok(t: String, x: Float, y: Float) = OcrToken(t, x - 0.01f, y - 0.01f, x + 0.01f, y + 0.01f)
    private fun res(vararg t: OcrToken) = OcrResult(t.map { OcrLine(it.text, it.l, it.t, it.r, it.b, listOf(it)) }, t.toList())

    @Test fun voteByMajorityReplacesMisread() {
        val a = res(tok("Clube", 0.2f, 0.4f), tok("18", 0.8f, 0.4f))
        val b = res(tok("Clube", 0.2f, 0.4f), tok("16", 0.8f, 0.4f))
        val c = res(tok("Clube", 0.2f, 0.4f), tok("16", 0.8f, 0.4f))
        val m = FrameVote.merge(listOf(a, b, c))
        assertEquals(1, m.changed); assertEquals("16", m.ocr.tokens.first { it.xc > 0.5f }.text); assertEquals("16", m.ocr.lines.first { it.xc > 0.5f }.text)
        assertTrue(m.ocr.tokens.any { it.text == "Clube" })
    }

    @Test fun voteWithoutMajorityDropsNumber() {
        val m = FrameVote.merge(listOf(res(tok("7", 0.8f, 0.4f)), res(tok("1", 0.8f, 0.4f)), res(tok("9", 0.8f, 0.4f))))
        assertEquals(1, m.dropped); assertTrue(m.ocr.tokens.isEmpty())
        // 2 quadros que discordam: sem desempate = não lido
        assertEquals(1, FrameVote.merge(listOf(res(tok("3", 0.5f, 0.5f)), res(tok("8", 0.5f, 0.5f)))).dropped)
    }

    @Test fun voteKeepsNumberOtherFramesDidNotRead() {
        val m = FrameVote.merge(listOf(res(tok("5", 0.8f, 0.4f)), res(), res()))
        assertEquals(0, m.changed + m.dropped); assertEquals("5", m.ocr.tokens.single().text)
        assertEquals(0, FrameVote.merge(listOf(res(tok("5", 0.8f, 0.4f)))).changed)
    }

    // ---- 1.3
    @Test fun refBankScoresByFieldAndFlagsMissingAndWrong() {
        val truth = mapOf("p01.clube" to "Red Bull", "p01.pts" to "21", "p02.pts" to "19", "p03.pts" to "17")
        val read = mapOf("p01.clube" to "red bull", "p01.pts" to "21", "p02.pts" to "18")
        val s = RefBank.score(truth, read)
        assertEquals(4, s.total); assertEquals(2, s.ok); assertEquals(50, s.pct)
        assertEquals(Pair(1, 3), s.byField["pts"]); assertEquals(Pair(1, 1), s.byField["clube"])
        assertEquals(listOf("p03.pts"), s.missing); assertTrue(s.wrong.single().contains("p02.pts"))
        assertEquals("pts", RefBank.fieldOf("p03.pts")); assertEquals("pressure", RefBank.fieldOf("pressure"))
    }

    // ---- 1.5
    @Test fun aiJudgeAcceptsOnlyWhatPassesReaderChecks() {
        assertTrue(AiJudge.acceptRow(listOf(5, 1, 3), listOf(5, 1, 1, 3, 4)))
        assertFalse("não fecha a conta", AiJudge.acceptRow(emptyList(), listOf(5, 1, 1, 3, 5)))
        assertFalse("contradiz o lido", AiJudge.acceptRow(listOf(7, 2), listOf(5, 1, 1, 3, 4)))
        assertFalse(AiJudge.acceptRow(emptyList(), listOf(5, 1, 1, 3)))
        assertTrue(AiJudge.acceptScore(2, null, 2, 3)); assertFalse(AiJudge.acceptScore(2, null, 3, 3)); assertFalse(AiJudge.acceptScore(null, null, 20, 1))
        assertTrue(AiJudge.acceptSlider(70, Osm.pressureLabel(70)) { Osm.pressureLabel(it) })
        assertFalse(AiJudge.acceptSlider(70, "Baixa", { Osm.pressureLabel(it) }) && Osm.pressureLabel(70) != "Baixa")
        assertFalse(AiJudge.acceptSlider(101, Osm.pressureLabel(100)) { Osm.pressureLabel(it) })
        assertFalse(AiJudge.acceptSlider(50, null) { Osm.pressureLabel(it) })
    }

    // ---- 2.2
    @Test fun finalCheckDiffIgnoresSmallSliderJitterAndMissingFields() {
        val before = mapOf(K.RIVAL_FORMATION to "4-3-3 A", K.RIVAL_PLAN to "Jogo de passe", K.RIVAL_PRESSURE to "60", K.RIVAL_MARKING to "Individual")
        assertTrue(FinalCheck.diff(before, mapOf(K.RIVAL_FORMATION to "4-3-3 A", K.RIVAL_PLAN to "jogo de passe", K.RIVAL_PRESSURE to "63")).isEmpty())
        val ch = FinalCheck.diff(before, mapOf(K.RIVAL_FORMATION to "4-4-2 A", K.RIVAL_PRESSURE to "80"))
        assertEquals(setOf("formação", "pressão"), ch.map { it.label }.toSet())
        assertTrue(FinalCheck.inWindow(1_000_000L, 1_000_000L - 10 * 60_000L)); assertFalse(FinalCheck.inWindow(1_000_000L, 1_000_000L - 3_600_000L)); assertFalse(FinalCheck.inWindow(1_000_000L, 1_000_001L))
    }

    // ---- 3.1
    private fun pl(i: Int, s: Int, age: Int, v: Double) = PlayerEntity(1, "MY", "p$i", "P$i", age, "ATA", "ATA", s, String.format(java.util.Locale.US, "%.2f", v) + "M", false, false, 0L)

    @Test fun valueModelAndResalePicks() {
        // valor ~ exp(-4 + 0,06·força − 0,02·idade)
        val squad = (0 until 12).map { i -> val s = 60 + i * 3; val a = 20 + i % 6; pl(i, s, a, Math.exp(-4.0 + 0.06 * s - 0.02 * a)) }
        val model = Resale.fitValue(squad)!!
        assertEquals(12, model.n); assertTrue(model.err < 0.1)
        val est = model.predict(80, 24)
        val cheap = ListingEntity(1, "x1", "Barato", 24, "ATA", "ATA", 80, Playbook.money(est * 1.0), null, null, 0L)
        val dear = ListingEntity(1, "x2", "Caro", 24, "ATA", "ATA", 80, Playbook.money(est * 2.4), null, null, 0L)
        val picks = Resale.picks(listOf(cheap, dear), emptySet(), model, 2.0, null)
        assertEquals(listOf("Barato"), picks.map { it.name })
        assertTrue(picks[0].profit > 0)
        assertTrue("sem caixa não sugere", Resale.picks(listOf(cheap), emptySet(), model, 2.0, 0.001).isEmpty())
        assertTrue("elenco pequeno não estima", Resale.fitValue(squad.take(5)) == null)
        assertTrue("já no elenco não é revenda", Resale.picks(listOf(cheap), setOf("x1"), model, 2.0, null).isEmpty())
    }

    // ---- 3.3
    @Test fun trainValueRatesByAgeBucket() {
        val day = 86400000L
        // jogador de 20 anos: treinando, valor 1,0 → 1,3 em 1 dia; depois 1,3 → 1,6 em 1 dia
        val h = org.json.JSONObject().put("a", org.json.JSONArray()
            .put(org.json.JSONArray().put(0L).put(70).put(1.0).put(1)).put(org.json.JSONArray().put(day).put(70).put(1.3).put(1)).put(org.json.JSONArray().put(2 * day).put(71).put(1.6).put(0)))
        val r = TrainValue.rates(listOf(h), mapOf("a" to 20))
        assertEquals(0.3, r["até 21"]!!.first, 0.001); assertEquals(2, r["até 21"]!!.second)
        val young = pl(1, 70, 20, 1.0); val old = pl(2, 70, 33, 1.0)
        assertEquals("p1", TrainValue.pick(listOf(old, young), r)!!.first.nameKey)
        assertNull("faixa sem medição não é escolhida", TrainValue.pick(listOf(old), r))
    }

    // ---- 1.2
    @Test fun a11yVerdictSaysWhetherTextIsExposed() {
        assertTrue(A11yProbe.Result(null, 0, 0, 0, emptyList(), false).verdict().contains("sem janela"))
        assertTrue(A11yProbe.Result("com.gamebasics.osm", 120, 0, 0, emptyList(), false).verdict().contains("NÃO expõe"))
        assertTrue(A11yProbe.Result("com.gamebasics.osm", 120, 30, 5, emptyList(), false).verdict().contains("expõe texto"))
    }
}

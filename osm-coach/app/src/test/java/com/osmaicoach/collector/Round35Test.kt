package com.osmaicoach.collector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 74ª/75ª rodada: leitura da formação (24 do catálogo, inclusive 6-3-1) e identidade do rival no REPORT. Replay de TEXTO (sem imagem). */
class Round35Test {
    @Test fun a2_all24FormationsAreReadWithTheirRealVariant() {
        assertEquals(24, Formations.OSM.size)
        for (f in Formations.OSM) {
            assertEquals(f, Formations.readScreen("Formação: $f"))
            assertEquals(f, Formations.readScreen(f.replace(" ", "")))   // "6-3-1A"
        }
        assertEquals("6-3-1 A", Formations.readScreen("Parece que vão jogar num 6-3-1 A"))
        assertEquals("6-3-1 B", Formations.readScreen("6-3-1B"))
    }

    @Test fun a2_noLetterNeverBecomesAOrB_andAmbiguousIsNotConfirmed() {
        assertEquals("6-3-1", Formations.readScreen("Formação: 6-3-1"))
        assertEquals("4-3-3", Formations.readScreen("Formação: 4-3-3"))
        assertEquals("4-5-1", Formations.readScreen("4-5-1"))
        assertEquals("4-2-3-1", Formations.readScreen("4-2-3-1"))
        assertNull(Formations.readScreen("Formação: 4-3-3 C"))     // letra que não existe: ambíguo
        assertNull(Formations.readScreen("Formação: 7-1-2"))       // fora dos limites
        assertNull(Formations.readScreen("Formação: 5-5-0"))       // soma 10 mas fora do catálogo
        assertNull(Formations.readScreen("Formação: 4-3-2"))       // soma 9
        assertNull(Formations.readScreen("Formação: 14-3-3"))
        assertEquals("6-3-1", Formations.readScreen("Formação: 6-3-1 alas"))
    }

    @Test fun a2_aiMapperAcceptsSixThreeOne_andKeepsWhatWasRead() {
        assertEquals("6-3-1 A", AiMapper.report(JSONObject().put("formation", "6-3-1 A"))[K.RIVAL_FORMATION]?.value)
        assertEquals("6-3-1", AiMapper.report(JSONObject().put("formation", "6-3-1"))[K.RIVAL_FORMATION]?.value)
        assertEquals("4-3-3 B", AiMapper.report(JSONObject().put("formation", "4-3-3 B"))[K.RIVAL_FORMATION]?.value)
        assertNull(AiMapper.report(JSONObject().put("formation", "4-3-3 C"))[K.RIVAL_FORMATION])
        assertNull(AiMapper.report(JSONObject().put("formation", "9-0-1"))[K.RIVAL_FORMATION])
    }

    private fun note() = listOf(
        Fx.line("Fluminense", 0.20f, 0.27f, 0.2f, 0.04f),
        Fx.line("UzM NeyDA CLT [S1]", 0.20f, 0.32f, 0.2f, 0.04f),
        Fx.line("Pelo que pude ver, Fluminense deu ordens aos jogadores para usarem entradas Agressivo.", 0.20f, 0.38f, 0.4f),
        Fx.line("Também consegui descobrir a formação. Parece que vão jogar num 6-3-1 A", 0.20f, 0.42f, 0.4f),
        Fx.line("Tenho a certeza que eles não foram em Estágio.", 0.20f, 0.46f, 0.3f),
        Fx.line("Nível do estádio: 2", 0.10f, 0.51f, 0.12f)
    )
    private fun fieldPage() = Fx.ocr(*(note() + listOf(Fx.line("Formação: 6-3-1 A", 0.70f, 0.03f, 0.2f), Fx.line("Suplentes", 0.70f, 0.74f))).toTypedArray())
    private fun tacticPage() = Fx.ocr(*(note() + listOf(
        Fx.line("Jogo de passe", 0.70f, 0.03f, 0.15f),
        Fx.line("Marcação", 0.67f, 0.68f, 0.08f), Fx.line("À zona", 0.67f, 0.72f, 0.06f),
        Fx.line("Fazer fora-de-jogo", 0.95f, 0.68f, 0.15f), Fx.line("Sim", 0.95f, 0.72f, 0.04f)
    )).toTypedArray())

    @Test fun a1_fluminensePagesCarrySixThreeOneAPassZoneOffside() {
        val c = Parsers.report(fieldPage())
        assertEquals("6-3-1 A", c.fields[K.RIVAL_FORMATION]?.value)
        assertEquals("Agressivo", c.fields[K.RIVAL_TACKLE]?.value)
        assertEquals("Não", c.fields[K.RIVAL_CAMP]?.value)
        assertEquals("Nível 2", c.fields[K.STADIUM]?.value)
        assertEquals("UzM NeyDA CLT", c.fields[K.RIVAL_NICK]?.value)
        assertNull(c.fields[K.RIVAL_STRENGTH])   // força geral do plantel não vem da nota do analista
        assertTrue(c.teamCandidates.contains("Fluminense"))
        val t = Parsers.report(tacticPage())
        assertEquals("Jogo de passe", t.fields[K.RIVAL_PLAN]?.value)
        assertEquals("À zona", t.fields[K.RIVAL_MARKING]?.value)
        assertEquals("Sim", t.fields[K.RIVAL_OFFSIDE]?.value)
        // a nota (esquerda) também traz a formação: a tela da tática não pode ficar sem ela por causa do limite [3-5]
        assertEquals("6-3-1 A", t.fields[K.RIVAL_FORMATION]?.value)
    }

    @Test fun tacticReadKeepsOnlyWhatIsWritten() {
        val a = Parsers.tacticRead(Fx.ocr(Fx.line("6-3-1 B", 0.5f, 0.2f)))
        assertEquals("6-3-1 B", a.optString("formation"))
        val b = Parsers.tacticRead(Fx.ocr(Fx.line("4-3-3", 0.5f, 0.2f)))
        assertEquals("4-3-3", b.optString("formation"))   // antes virava "4-3-3 A" (inventado)
        assertEquals(emptyList<String>(), Parsers.tacticDiff(b, JSONObject().put("formation", "4-3-3 B"), null))
        assertEquals(1, Parsers.tacticDiff(JSONObject().put("formation", "6-3-1 B"), JSONObject().put("formation", "6-3-1 A"), null).size)
    }

    @Test fun headerlessPageInheritsOnlyFromProvenSameSlotSession() {
        val ex0 = Extraction(ScreenType.REPORT, fields = emptyMap())
        val ocr = Fx.ocr(Fx.line("Pelo que pude ver, X deu ordens", 0.2f, 0.4f, 0.4f))
        val ctx = ReportCtx(1, "Fluminense", 1000L, "23")
        assertEquals(listOf("Fluminense"), ReportRoute.prepare(ex0, ocr, 1, ctx, "23", 2000L).teamCandidates)
        assertTrue(ReportRoute.prepare(ex0, ocr, 2, ctx, "23", 2000L).teamCandidates.isEmpty())             // trocou de slot
        assertTrue(ReportRoute.prepare(ex0, ocr, 1, ctx, "23", 1000L + 700_000L).teamCandidates.isEmpty())  // contexto velho
        assertTrue(ReportRoute.prepare(ex0, ocr, 1, ctx, "24", 2000L).teamCandidates.isEmpty())             // mesma rival, OUTRA rodada
        assertTrue(ReportRoute.prepare(ex0, ocr, 1, null, "23", 2000L).teamCandidates.isEmpty())            // sem contexto
    }

    @Test fun ocrNoiseBeforeTheClubNameIsIgnored() {
        fun cands(vararg head: OcrLine) = Parsers.report(Fx.ocr(*(head.toList() + note().drop(1)).toTypedArray())).teamCandidates
        assertTrue(cands(Fx.line("= Fluminense", 0.20f, 0.27f, 0.2f, 0.04f)).contains("Fluminense"))
        assertTrue(cands(Fx.line("=Fluminense", 0.20f, 0.27f, 0.2f, 0.04f)).contains("Fluminense"))
        assertTrue(cands(Fx.line("=", 0.06f, 0.27f, 0.02f), Fx.line("Fluminense", 0.20f, 0.275f, 0.2f, 0.04f)).contains("Fluminense"))
        assertTrue(cands(Fx.line("• Fluminense •", 0.20f, 0.27f, 0.2f, 0.04f)).contains("Fluminense"))
        // só ruído/sem nome: nenhum candidato de time (a nota não vira nome)
        assertFalse(cands(Fx.line("=", 0.06f, 0.27f, 0.02f)).any { it.contains("Pelo que") || it.contains("Tenho") })
    }

    @Test fun fiveStylesAreReadAndNothingIsInvented() {
        assertEquals(5, Osm.STYLES.size)
        for (st in Osm.STYLES) {
            val ex = Parsers.report(Fx.ocr(*(note() + listOf(Fx.line(st, 0.70f, 0.03f, 0.15f))).toTypedArray()))
            assertEquals(st, ex.fields[K.RIVAL_PLAN]?.value)
        }
        val bare = Parsers.report(Fx.ocr(*note().toTypedArray()))   // só a nota: sem estilo/marcação/impedimento na tela
        assertNull(bare.fields[K.RIVAL_PLAN]); assertNull(bare.fields[K.RIVAL_MARKING]); assertNull(bare.fields[K.RIVAL_OFFSIDE])
    }
}

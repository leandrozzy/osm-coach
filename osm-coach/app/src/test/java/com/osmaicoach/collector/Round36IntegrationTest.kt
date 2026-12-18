package com.osmaicoach.collector

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 77ª rodada: a tela de fim do S4 nunca encerra o S3 (Room real em memória, dados fictícios). Casos A, B, C. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round36IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private var now = System.currentTimeMillis()
    private var sess: SeasonGate.Session? = null

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }
    private suspend fun field(slot: Int, k: String, v: String) = repo.dao.putField(FieldEntity(slot, k, v, 0.9, now, "tela"))

    private suspend fun setupS3() {
        field(3, K.TEAM, "Red Bull Bragantino"); field(3, K.ROUND_TOTAL, "43"); field(3, K.ROUND_DONE, "23"); field(3, K.ROUND, "24")
        field(3, K.RIVAL_TEAM, "Esporte Clube Bahia")
        val at = now + 30L * 3600000L
        field(3, K.MATCH_AT, at.toString())
        val d = Date(at)
        repo.dao.putMatch(MatchEntity(3, "L24", "Liga", 24, SimpleDateFormat("dd/MM/yy", Locale.US).format(d), SimpleDateFormat("HH:mm", Locale.US).format(d), true, null, null, null, "Esporte Clube Bahia", null, now))
        repo.dao.putPlan(PlanEntity(3, "tactic", JSONObject().put("formation", "4-3-3 A").toString(), now))
        MatchIdentity.edition(repo, 3, now)
    }
    private suspend fun setupS4() {
        field(4, K.TEAM, "KF Laçi"); field(4, K.ROUND_TOTAL, "10"); field(4, K.ROUND_DONE, "10")
        MatchIdentity.edition(repo, 4, now)
    }
    private fun endScreen(withNames: Boolean = true) = Fx.ocr(
        *(listOf(Fx.line("A época acabou.", 0.5f, 0.15f, 0.3f), Fx.line("Campeão da liga", 0.5f, 0.30f, 0.2f), Fx.line("KF SKENDERBEU", 0.5f, 0.38f, 0.2f)) +
            (if (withNames) listOf(Fx.line("KF Vora", 0.2f, 0.6f, 0.1f), Fx.line("KF Laçi", 0.4f, 0.6f, 0.1f), Fx.line("Partizani Tirana", 0.7f, 0.6f, 0.15f)) else emptyList())).toTypedArray()
    )

    /** Espelho do trecho de fim de temporada do Pipeline (captura ao vivo): mesma chamada, mesma regra. */
    private suspend fun seasonScreen(o: OcrResult, asgSlot: Int?, reason: String): Int {
        now += 3000
        val full = Txt.key(o.fullText)
        val byName = repo.knownIdentities().filter { id -> id.names.any { it.length >= 5 && full.contains(it) } }.map { it.slot }.distinct()
        val res = SeasonGate.resolve(repo, byName, asgSlot, reason, sess, now) ?: return -1
        val (ss, proof) = res
        val eid = SeasonGate.peekEdition(repo, ss)
        if (proof == SeasonGate.Proof.NAME && eid != null) sess = SeasonGate.Session(ss, eid, now)
        repo.recordSeasonScreen(ss, Parsers.seasonSummary(o, repo.fieldMap(ss)[K.TEAM]?.value), now, proof, eid)
        return ss
    }
    private suspend fun overOf(s: Int) = repo.dao.plan(s, "season")?.json?.let { JSONObject(it).optBoolean("over") } == true
    private suspend fun snap(s: Int) = repo.fieldMap(s).toSortedMap().map { it.key + "=" + it.value.value }.joinToString("|") + "#" + repo.dao.matchesOf(s).size +
        "#" + (repo.dao.plan(s, "tactic")?.json ?: "") + "#" + (repo.dao.plan(s, "season")?.json ?: "") + "#" + (repo.dao.plan(s, "board")?.json ?: "")

    // A: a navegação ainda está no S3 (herdado) quando entra o quadro do S4
    @Test fun a_s4EndScreenWithInheritedS3WritesNothingInS3() = run {
        setupS3(); setupS4()
        val before = snap(3)
        // regra ANTIGA (causa): asgSlot herdado ganhava de tudo → S3
        val full = Txt.key(endScreen().fullText)
        val byName = repo.knownIdentities().filter { id -> id.names.any { it.length >= 5 && full.contains(it) } }.map { it.slot }.distinct()
        assertEquals("a tela traz o NOME do S4", listOf(4), byName)
        val old = 3 /* asgSlot herdado */ ?: byName.singleOrNull()
        assertEquals("regra antiga escolhia o S3", 3, old)
        val ss = seasonScreen(endScreen(), 3, "herdado")
        assertEquals(4, ss)
        assertEquals("S3 intacto (campos, calendário, tática, plano season, diretoria)", before, snap(3))
        assertFalse(Hints.competitionOver(repo, 3, now = now))
        assertTrue(overOf(4)); assertTrue(Hints.competitionOver(repo, 4, now = now))
        assertEquals(MatchIdentity.edition(repo, 4), JSONObject(repo.dao.plan(4, "season")!!.json).optString("overEid"))
    }

    @Test fun a_namelessEndScreenWithoutProvedSessionWritesNowhere() = run {
        setupS3(); setupS4()
        val b3 = snap(3); val b4 = snap(4)
        assertEquals(-1, seasonScreen(endScreen(false), 3, "herdado"))
        assertEquals(-1, seasonScreen(endScreen(false), null, "sem slot"))
        assertEquals(b3, snap(3)); assertEquals(b4, snap(4))
    }

    @Test fun a_namelessFollowUpFollowsProvedSessionOnly_andIsInvalidated() = run {
        setupS3(); setupS4()
        assertEquals(4, seasonScreen(endScreen(), 3, "herdado"))
        assertEquals("sem nome, dentro da sessão provada: S4 (nunca o S3 herdado)", 4, seasonScreen(endScreen(false), 3, "herdado"))
        // pré-jogo/central invalidam a sessão
        sess = null
        val b3 = snap(3)
        assertEquals(-1, seasonScreen(endScreen(false), 3, "herdado")); assertEquals(b3, snap(3))
        // sessão provada mas a EDIÇÃO do slot mudou: não vale
        assertEquals(4, seasonScreen(endScreen(), 3, "herdado"))
        MatchIdentity.renewEdition(repo, 4, now + 1)
        assertEquals(-1, seasonScreen(endScreen(false), null, "sem slot"))
        // sessão vencida (> 3 min)
        sess = SeasonGate.Session(4, MatchIdentity.edition(repo, 4), now - 200_000L)
        assertEquals(-1, seasonScreen(endScreen(false), null, "sem slot"))
    }

    // B: ambiguidade / variações / contradição
    @Test fun b_namesOfTwoSlotsAreAmbiguous_andNavigationConflictIsNothing() = run {
        setupS3(); setupS4()
        val both = Fx.ocr(Fx.line("A época acabou.", 0.5f, 0.15f, 0.3f), Fx.line("KF Laçi", 0.3f, 0.6f, 0.1f), Fx.line("Red Bull Bragantino", 0.6f, 0.6f, 0.2f))
        val b3 = snap(3); val b4 = snap(4)
        assertEquals(-1, seasonScreen(both, 3, "herdado")); assertEquals(b3, snap(3)); assertEquals(b4, snap(4))
        // navegação PROVADA no S3 (não herdada) e nome do S4 na tela = conflito: não finaliza nem grava
        assertEquals(-1, seasonScreen(endScreen(), 3, "relatório do jogo (time)")); assertEquals(b3, snap(3)); assertEquals(b4, snap(4))
    }

    @Test fun b_wordingThatIsNotAnEndNeverEnds() = run {
        for (t in listOf("Nova época começa em breve", "Classificação final prevista", "Esta liga termina na rodada 38", "Mensagem da diretoria: objetivo da época é o título", "Próxima época: promovido?"))
            assertFalse(t, SeasonScreens.seasonOver(t))
        assertTrue(SeasonScreens.seasonOver("A época acabou. Os teus jogadores estão a gozar"))
        setupS4()
        val o = Fx.ocr(Fx.line("Nova época", 0.5f, 0.15f, 0.2f), Fx.line("Mensagem da diretoria: bom trabalho com o KF Laçi!", 0.5f, 0.3f, 0.5f))
        seasonScreen(o, 4, "relatório do jogo (time)")
        assertFalse(overOf(4))
    }

    @Test fun b_provedSlotWithFutureGameIsNotEnded_andNothingIsErased() = run {
        setupS3()
        val ex = Fx.ocr(Fx.line("A época acabou.", 0.5f, 0.15f, 0.3f), Fx.line("Red Bull Bragantino", 0.5f, 0.6f, 0.2f))
        val before = snap(3)
        assertEquals(3, seasonScreen(ex, 3, "pré-jogo"))
        assertEquals("contradição (jogo J24 + horário + 23/43): nada muda", before, snap(3))
        assertFalse(Hints.competitionOver(repo, 3, now = now))
    }

    @Test fun b_editionChangedInsideWriteBlocksIt() = run {
        setupS4()
        val e = MatchIdentity.edition(repo, 4)
        MatchIdentity.renewEdition(repo, 4, now + 5)
        val b = snap(4)
        assertEquals(0, repo.recordSeasonScreen(4, Parsers.seasonSummary(endScreen(), "KF Laçi"), now, SeasonGate.Proof.NAME, e))
        assertEquals(b, snap(4))
    }

    @Test fun b_legitEndArchivesBeforeClearing_andIsIdempotent() = run {
        setupS4()
        repo.dao.putPlan(PlanEntity(4, "tactic", JSONObject().put("formation", "4-4-2 A").toString(), now))
        repo.dao.putPlan(PlanEntity(4, "league", "{\"x\":1}", now))
        assertEquals(4, seasonScreen(endScreen(), 4, "pré-jogo"))
        assertNull(repo.dao.plan(4, "tactic"))
        val arch = db.openHelper.writableDatabase.query("SELECT kind FROM plans WHERE slotId=4 AND kind LIKE 'old\\_E%' ESCAPE '\\'")
        val kinds = ArrayList<String>(); while (arch.moveToNext()) kinds.add(arch.getString(0)); arch.close()
        assertTrue("cópia do plano apagado conferida e guardada: $kinds", kinds.any { it.endsWith("_tactic") } && kinds.any { it.endsWith("_league") })
        assertEquals(4, seasonScreen(endScreen(), 4, "pré-jogo")); assertEquals(4, seasonScreen(endScreen(), 4, "pré-jogo"))
        assertTrue(overOf(4))
    }

    @Test fun d_historicalSeasonFramesCannotEnterTheReplayWritePath() {
        val oldFinal = endScreen().fullText
        assertTrue("tela de fim que entrava no ramo de replay da 542", SeasonScreens.isSeasonScreen(oldFinal))
        assertTrue("a captura antiga contém prova textual de fim", SeasonGate.endEvidence(oldFinal))
        repeat(2) {
            assertFalse(SeasonGate.canApplyReplayFrame(ScreenType.OTHER_OSM, oldFinal))
        }
        assertTrue(SeasonGate.canApplyReplayFrame(ScreenType.PREGAME, "Red Bull Bragantino Esporte Clube Bahia"))
        assertTrue(SeasonGate.canApplyReplayFrame(ScreenType.RESULT, "Red Bull Bragantino 1 - 0 Fluminense"))
    }

    // C: S3 já afetado
    @Test fun c_s3WithWrongOverMarkerReopensEverywhere_s4StaysEnded_andRepairIsIdempotent() = run {
        setupS3(); setupS4()
        repo.dao.putPlan(PlanEntity(3, "season", JSONObject().put("over", true).put("champion", "KF SKENDERBEU").put("rank", 2).toString(), now))
        repo.dao.putPlan(PlanEntity(4, "season", JSONObject().put("over", true).put("champion", "KF SKENDERBEU").toString(), now))
        // antes: o marcador legado mandava (era assim que o S3 ficava "encerrado")
        assertTrue(JSONObject(repo.dao.plan(3, "season")!!.json).optBoolean("over"))
        // depois: nenhum consumidor (todos passam por Hints.competitionOver) vê o S3 encerrado
        assertFalse(Hints.competitionOver(repo, 3, now = now))
        assertTrue(Hints.competitionOver(repo, 4, now = now))
        assertTrue(repo.repairSeasonOver(3, now))
        val j = JSONObject(repo.dao.plan(3, "season")!!.json)
        assertFalse(j.optBoolean("over")); assertEquals("KF SKENDERBEU", j.optString("champion")); assertEquals(2, j.optInt("rank"))
        assertEquals(1, repo.dao.matchesOf(3).size); assertEquals("23", repo.fieldMap(3)[K.ROUND_DONE]!!.value)
        assertNotNull(repo.dao.plan(3, "tactic"))
        val s = snap(3)
        assertFalse("reparar de novo não faz nada", repo.repairSeasonOver(3, now + 1)); assertEquals(s, snap(3))
        assertFalse("S4 não é tocado", repo.repairSeasonOver(4, now)); assertTrue(overOf(4))
    }
}

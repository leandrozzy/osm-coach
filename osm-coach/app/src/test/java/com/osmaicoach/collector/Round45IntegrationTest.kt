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

/** Room real em memória: confirmação em 1 toque (2.1), checagem final do rival (2.2) e livro de revendas (3.1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round45IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private val S = 2

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }
    private suspend fun field(k: String, v: String, at: Long = System.currentTimeMillis()) = repo.dao.putField(FieldEntity(S, k, v, 0.9, at, "tela"))

    private fun plan(round: Int, rival: String) = JSONObject().put("formation", "4-3-3 A").put("playStyle", "Jogo de passe").put("pressure", 60).put("mentality", 50).put("tempo", 40)
        .put("marking", "Individual").put("offside", "Sim").put("tackle", "Normal").put("forRound", round).put("rival", rival)

    @Test fun confirmSuggestedWritesAllFieldsAsManualOnlyForThisGame() = run {
        field(K.TEAM, "Meu Time"); field(K.COMPETITION, "Liga Teste"); field(K.ROUND_TOTAL, "38"); field(K.COMP_TYPE, "Liga"); field(K.ROUND, "7"); field(K.RIVAL_TEAM, "Rival FC")
        repo.dao.putPlan(PlanEntity(S, "tactic", plan(6, "Rival FC").toString(), 1L))
        val no = PlayedTactic.confirmSuggested(repo, S)
        assertTrue("plano de outra rodada: nada é confirmado", no.contains("nada foi confirmado"))
        assertNull(PlayedTactic.current(repo, S))
        repo.dao.putPlan(PlanEntity(S, "tactic", plan(7, "Outro Clube").toString(), 1L))
        assertTrue(PlayedTactic.confirmSuggested(repo, S).contains("nada foi confirmado"))
        repo.dao.putPlan(PlanEntity(S, "tactic", plan(7, "Rival FC").toString(), 1L))
        val ok = PlayedTactic.confirmSuggested(repo, S)
        assertTrue(ok, ok.startsWith("✅"))
        val played = PlayedTactic.current(repo, S)!!
        assertEquals("manual", PlayedTactic.cell(played, "formation")!!.optString("src"))
        val v = PlayedTactic.classify(plan(7, "Rival FC"), played)
        assertEquals(PlayedTactic.SEGUIU, v.usage); assertTrue(v.fullApplied)
    }

    @Test fun finalCheckAsksThenReportsChangeOrSame() = run {
        val now = 10_000_000L; val matchAt = now + 10 * 60_000L
        field(K.TEAM, "Meu Time", now - 5000); field(K.RIVAL_HUMAN, "Sim", now - 5000); field(K.MATCH_AT, matchAt.toString(), now - 5000)
        field(K.RIVAL_FORMATION, "4-3-3 A", now - 5000); field(K.RIVAL_PLAN, "Jogo de passe", now - 5000)
        assertNull("fora da janela não aparece", FinalCheck.state(repo, S, matchAt - 3_600_000L))
        val ask = FinalCheck.state(repo, S, now)!!
        assertEquals(FinalCheck.Kind.ASK, ask.kind)
        // o Relatório é lido de novo, igual
        field(K.RIVAL_FORMATION, "4-3-3 A", now + 1000); field(K.RIVAL_PLAN, "Jogo de passe", now + 1000)
        assertEquals(FinalCheck.Kind.SAME, FinalCheck.state(repo, S, now + 2000)!!.kind)
        // e depois o rival trocou a formação
        field(K.RIVAL_FORMATION, "4-4-2 A", now + 3000)
        val ch = FinalCheck.state(repo, S, now + 4000)!!
        assertEquals(FinalCheck.Kind.CHANGED, ch.kind); assertEquals("formação", ch.changes.single().label)
        assertTrue(ch.title.contains("4-3-3 A") && ch.title.contains("4-4-2 A"))
    }

    @Test fun finalCheckSecretTrainingHidesReport() = run {
        val now = 10_000_000L
        field(K.RIVAL_HUMAN, "Sim"); field(K.MATCH_AT, (now + 600_000L).toString()); field(K.RIVAL_SECRET, "Sim")
        assertEquals(FinalCheck.Kind.SECRET, FinalCheck.state(repo, S, now)!!.kind)
    }

    @Test fun finalCheckIgnoresCpuRival() = run {
        val now = 10_000_000L
        field(K.RIVAL_HUMAN, "Não"); field(K.MATCH_AT, (now + 600_000L).toString())
        assertNull(FinalCheck.state(repo, S, now))
    }

    @Test fun resaleTrackComputesRealProfitFromLedger() = run {
        val day = 86400000L; val t0 = 5 * day
        repo.dao.putPlan(PlanEntity(S, "resale", JSONObject().put("flags", JSONObject().put("fulano", JSONObject().put("n", "Fulano").put("price", 2.0).put("sell", 4.0).put("at", t0))).toString(), t0))
        val ledger = listOf(
            Ledger.Entry("buy", "fulano", "Fulano", t0 + day, 2.1, false, 70, 22),
            Ledger.Entry("sell", "fulano", "Fulano", t0 + 3 * day, 4.4, false, 70, 22)
        )
        Resale.track(repo, S, ledger, t0 + 4 * day)
        val st = Resale.stats(repo.dao.plan(S, "resale")?.json)
        assertEquals(1, st.n); assertEquals(2.3, st.profit, 0.001); assertEquals(2.0, st.avgDays, 0.001); assertEquals(0, st.open)
        // estimativa nunca entra no lucro real
        repo.dao.putPlan(PlanEntity(S, "resale", JSONObject().put("flags", JSONObject().put("beltrano", JSONObject().put("n", "B").put("at", t0))).toString(), t0))
        Resale.track(repo, S, listOf(Ledger.Entry("buy", "beltrano", "B", t0 + day, 1.0, true, 60, 20)), t0 + 2 * day)
        assertEquals(0, Resale.stats(repo.dao.plan(S, "resale")?.json).open)
    }
}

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

/** Lote 18/12 — gol sem minuto só sai se é repetição real (a conta passa do placar). Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round61IntegrationTest {
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private val now = System.currentTimeMillis()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }

    private fun res(sh: Int, sa: Int, vararg ev: String) = Extraction(ScreenType.RESULT, matchReport = MatchReportRead(round = 10, homeTeam = "Meu Time", awayTeam = "Rival FC", scoreHome = sh, scoreAway = sa, events = ev.toList()))
    private suspend fun goals(): List<String> {
        val j = JSONObject(db.dao().plansOf(3).first { it.kind == "mr_R10" }.json)
        return j.optJSONArray("events")!!.let { a -> (0 until a.length()).map { a.optString(it) } }.filter { it.contains("gol de") }
    }
    private suspend fun setup() {
        repo.dao.putField(FieldEntity(3, K.TEAM, "Meu Time", 0.9, now, "ocr")); repo.dao.putField(FieldEntity(3, K.ROUND, "11", 0.9, now, "ocr"))
    }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }

    @Test fun realDuplicateGoesAwayInBothOrders() = run {
        setup()
        repo.apply(3, res(1, 0, "?' (casa) gol de Luis Henrique"), "ocr", now)
        repo.apply(3, res(1, 0, "12' (casa) gol de Luis Henrique"), "ocr", now + 1000)
        assertEquals(listOf("12' (casa) gol de Luis Henrique"), goals())
        // ordem inversa, outro slot limpo
        db.dao().deletePlan(3, "mr_R10")
        repo.apply(3, res(1, 0, "12' (casa) gol de Luis Henrique"), "ocr", now + 2000)
        repo.apply(3, res(1, 0, "?' (casa) gol de Luis Henrique"), "ocr", now + 3000)
        assertEquals(listOf("12' (casa) gol de Luis Henrique"), goals())
    }

    @Test fun twoLegitimateGoalsOfTheSamePlayerStayInBothOrders() = run {
        setup()
        repo.apply(3, res(2, 0, "?' (casa) gol de Demirovic"), "ocr", now)
        repo.apply(3, res(2, 0, "12' (casa) gol de Demirovic"), "ocr", now + 1000)
        assertEquals(2, goals().size)
        assertTrue(goals().any { it.startsWith("?'") }); assertTrue(goals().any { it.startsWith("12'") })
        db.dao().deletePlan(3, "mr_R10")
        repo.apply(3, res(2, 0, "12' (casa) gol de Demirovic"), "ocr", now + 2000)
        repo.apply(3, res(2, 0, "?' (casa) gol de Demirovic"), "ocr", now + 3000)
        assertEquals(2, goals().size)
    }

    @Test fun placarConfirmadoNaoMuda() = run {
        setup()
        repo.apply(3, res(2, 0, "?' (casa) gol de Demirovic", "12' (casa) gol de Demirovic"), "ocr", now)
        val j = JSONObject(db.dao().plansOf(3).first { it.kind == "mr_R10" }.json)
        assertEquals(2, j.optInt("sh")); assertEquals(0, j.optInt("sa"))
    }

    @Test fun pureDedupeNeedsScore() {
        val ev = listOf("?' (casa) gol de X", "12' (casa) gol de X")
        assertEquals(2, GoalDedupe.clean(ev, null, null).size)      // sem placar nada é apagado
        assertEquals(2, GoalDedupe.clean(ev, 2, 0).size)
        assertEquals(listOf("12' (casa) gol de X"), GoalDedupe.clean(ev, 1, 0))
    }
}

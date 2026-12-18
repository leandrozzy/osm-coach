package com.osmaicoach.collector

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 101ª rodada (auditoria 544–566): central com texto colado, horário do jogo, "Joguei a sugerida inteira". Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round52IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private val now = System.currentTimeMillis()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }
    private suspend fun field(slot: Int, k: String, v: String, src: String = "ocr") = repo.dao.putField(FieldEntity(slot, k, v, 0.9, now, src))
    private fun hub(vararg c: HubCard) = Extraction(ScreenType.HUB, hubCards = c.toList())

    // S1 já sujo ("Ídolo 363 817 Fortuna Düsseldorf Europa Point"): a leitura limpa repara TEAM e hubTitle; S2 fica intacto
    @Test fun contaminatedHubTitleIsRepairedByCleanRead() = run {
        field(1, K.TEAM, "Ídolo 363 817 Fortuna Düsseldorf Europa Point", "hub"); field(1, K.HUB_TITLE, "Ídolo 363 817 Fortuna Düsseldorf Europa Point", "hub"); field(1, K.SLOT_STATE, "ativo")
        field(2, K.TEAM, "Europa Point"); field(2, K.SLOT_STATE, "ativo")
        repo.apply(null, hub(HubCard(1, "Fortuna Düsseldorf", "Alemanha, 3ª Divisão", 5, 26)), "ocr", now + 1000)
        assertEquals("Fortuna Düsseldorf", repo.fieldMap(1)[K.TEAM]?.value); assertEquals("Fortuna Düsseldorf", repo.fieldMap(1)[K.HUB_TITLE]?.value)
        assertEquals("Europa Point", repo.fieldMap(2)[K.TEAM]?.value)
    }

    // leitura SUSPEITA (mistura de cartões) não grava nada nem arquiva o slot
    @Test fun mixedCardsTitleWritesNothing() = run {
        field(1, K.TEAM, "Fortuna Düsseldorf"); field(1, K.SLOT_STATE, "ativo"); field(1, K.ROUND_DONE, "5")
        field(2, K.TEAM, "Europa Point"); field(2, K.SLOT_STATE, "ativo")
        repo.apply(null, hub(HubCard(1, "Ídolo 363 817 Fortuna Düsseldorf Europa Point", "Alemanha", 13, 43)), "ocr", now + 1000)
        val f = repo.fieldMap(1)
        assertEquals("Fortuna Düsseldorf", f[K.TEAM]?.value)
        assertEquals("5", f[K.ROUND_DONE]?.value)
        assertEquals("ativo", f[K.SLOT_STATE]?.value)
    }

    // captura ANTIGA nunca troca o horário já conhecido; e a 1ª leitura divergente ao vivo não derruba o horário guardado
    @Test fun matchTimeIsNotReplacedByOneDivergentReading() = run {
        val at = now + 3 * 3600_000L
        field(1, K.MATCH_AT, at.toString()); field(1, K.TEAM, "Fortuna Düsseldorf"); field(1, K.SLOT_STATE, "ativo")
        val (_, chosen) = MatchVote.add(emptyList(), at - 70 * 60_000L, at, now)
        assertEquals(at, chosen)
    }

    // "Joguei a sugerida inteira": sem rodada lida / plano de outra rodada / sem campos centrais = nada gravado
    @Test fun confirmSuggestedRequiresSameGameAndCoreFields() = run {
        field(1, K.TEAM, "Fortuna Düsseldorf"); field(1, K.RIVAL_TEAM, "FC Ingolstadt"); field(1, K.ROUND, "14")
        val ok = org.json.JSONObject().put("formation", "4-3-3 A").put("playStyle", "Jogar pelas alas").put("pressure", 50).put("mentality", 50).put("tempo", 50)
            .put("forRound", 13).put("rival", "FC Ingolstadt")
        repo.dao.putPlan(PlanEntity(1, "tactic", ok.toString(), now))
        assertTrue(PlayedTactic.confirmSuggested(repo, 1).contains("nada foi confirmado"))   // rodada 13 × jogo 14
        repo.dao.putPlan(PlanEntity(1, "tactic", ok.put("forRound", 14).put("formation", "4-5-1").remove("pressure").let { ok }.toString(), now))
        assertTrue(PlayedTactic.confirmSuggested(repo, 1).contains("nada foi confirmado"))   // sem Pressão
    }
}

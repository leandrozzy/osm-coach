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

/** 106ª rodada (diagnóstico 16/12): plantel de OUTRO clube "Europa" virava meu time; árbitro oscilando entre quadros. Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round56IntegrationTest {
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
    private suspend fun team(slot: Int) = repo.fieldMap(slot)[K.TEAM]?.value
    private fun squad(owner: String) = Extraction(ScreenType.SQUAD, ownerTeam = owner,
        players = listOf(PlayerRead("Finne", 31, "PL", "ATA", 80, "5M", false, false), PlayerRead("Aluko", 27, "DC", "DEF", 78, "4M", false, false)))

    private suspend fun registry() {
        val l = mutableListOf(
            Clubs.Club("c01", "Europa Point", mutableListOf(), 3, true, mutableSetOf("time", "carrossel"), now, mutableMapOf("Europa Point" to 10), "leandrozzy"),
            Clubs.Club("c06", "Europa", mutableListOf(), 3, true, mutableSetOf("classificacao", "carrossel"), now, mutableMapOf("Europa" to 2), "Sevan R9"),
            Clubs.Club("c07", "Glacis United", mutableListOf(), 3, true, mutableSetOf("classificacao", "carrossel"), now, mutableMapOf("Glacis United" to 8), "uisiwiw 5")
        )
        repo.dao.putPlan(PlanEntity(2, "clubs", Clubs.toJson(l).toString(), now))
    }
    private suspend fun setupS2(teamName: String = "Europa Point") {
        field(2, K.TEAM, teamName); field(2, K.HUB_TITLE, "Europa Point", "hub"); field(2, K.RIVAL_TEAM, "Glacis United")
        field(2, K.SLOT_STATE, "ativo"); field(2, K.COMPETITION, "Gibraltar"); field(2, K.ROUND, "11")
        registry()
    }

    // plantel de OUTRO clube da liga ("Europa", que não é o próximo rival) não vira o meu time
    @Test fun otherLeagueClubSquadDoesNotBecomeMyTeam() = run {
        setupS2()
        repo.apply(2, squad("Europa"), "ocr", now)
        assertEquals("Europa Point", team(2))
        assertTrue(repo.dao.playersOf(2).none { it.owner == "MY" })
    }

    // meu plantel (nome inteiro) continua sendo meu
    @Test fun mySquadStillMine() = run {
        setupS2()
        repo.apply(2, squad("Europa Point"), "ocr", now)
        assertEquals("Europa Point", team(2))
        assertTrue(repo.dao.playersOf(2).any { it.owner == "MY" })
    }

    // dado já estragado no aparelho (TEAM = "Europa", título da Central = "Europa Point"): a próxima leitura conserta
    @Test fun shortTeamIsHealedFromHubTitle() = run {
        setupS2("Europa")
        repo.apply(2, squad("Europa Point"), "ocr", now)
        assertEquals("Europa Point", team(2))
    }

    // árbitro lido diferente UMA vez (quadro de transição) não vale; a mesma leitura num 2º quadro vale
    @Test fun refereeChangeNeedsASecondReading() = run {
        setupS2()
        field(2, K.REFEREE, "Normal")
        fun pre(v: String) = Extraction(ScreenType.PREGAME, roundRead = 11, fields = mapOf(K.ROUND to Reading("11", 0.9), K.REFEREE to Reading(v, 0.8)))
        repo.apply(2, pre("Muito rigoroso"), "ocr", now + 1_000)
        assertEquals("Normal", repo.fieldMap(2)[K.REFEREE]?.value)
        repo.apply(2, pre("Normal"), "ocr", now + 2_000)                       // voltou ao mesmo: some o pendente
        repo.apply(2, pre("Muito rigoroso"), "ocr", now + 3_000)
        assertEquals("Normal", repo.fieldMap(2)[K.REFEREE]?.value)
        repo.apply(2, pre("Muito rigoroso"), "ocr", now + 7_000)
        assertEquals("Muito rigoroso", repo.fieldMap(2)[K.REFEREE]?.value)
    }
}

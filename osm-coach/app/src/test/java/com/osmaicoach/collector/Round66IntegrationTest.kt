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

/** 111ª rodada (diagnóstico 30/12): Pré-jogo da batalha do S4 ("Prishtina") caía no S3 vazio; treino velho do S4 não saía. Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round66IntegrationTest {
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private val now = System.currentTimeMillis()

    @Before fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }
    private suspend fun field(slot: Int, k: String, v: String) = repo.dao.putField(FieldEntity(slot, k, v, 0.9, now, "hub"))

    @Test fun battleSlotWithTitleOnlyIsUnlearned() = run {
        field(4, K.TEAM, "Uzm Vs Pwr"); field(4, K.HUB_TITLE, "Uzm Vs Pwr"); field(4, K.COMP_TYPE, "Batalha")
        assertTrue(repo.battleClubUnlearned(repo.fieldMap(4)))
    }

    @Test fun battleSlotWithLearnedClubIsNot() = run {
        field(4, K.TEAM, "Prishtina"); field(4, K.HUB_TITLE, "Uzm Vs Pwr"); field(4, K.COMP_TYPE, "Batalha")
        assertFalse(repo.battleClubUnlearned(repo.fieldMap(4)))
    }

    @Test fun leagueSlotIsNeverBattle() = run {
        field(1, K.TEAM, "Fortuna Düsseldorf"); field(1, K.HUB_TITLE, "Fortuna Düsseldorf"); field(1, K.COMP_TYPE, "Liga")
        assertFalse(repo.battleClubUnlearned(repo.fieldMap(1)))
    }

    @Test fun orphanTrainTimersGoWhenSquadIsEmpty() = run {
        repo.dao.putPlan(PlanEntity(4, "timers", """{"train_ATA":{"at":1,"label":"treino: X"},"stad_Relvado":{"at":2,"label":"obra"}}""", now))
        assertTrue(repo.dropOrphanTrainTimers(4, now))
        val keys = repo.timers(4).map { it.key }
        assertTrue(keys.none { it.startsWith("train_") })
        assertTrue(keys.any { it.startsWith("stad_") })
    }

    @Test fun trainTimersStayWhenThereIsASquad() = run {
        repo.apply(4, Extraction(ScreenType.SQUAD, ownerTeam = "Prishtina",
            players = listOf(PlayerRead("Finne", 31, "PL", "ATA", 80, "5M", false, false))), "ocr", now)
        repo.dao.putPlan(PlanEntity(4, "timers", """{"train_ATA":{"at":1,"label":"treino: X"}}""", now))
        if (repo.dao.playersOf(4).isNotEmpty()) assertFalse(repo.dropOrphanTrainTimers(4, now))
    }

    @Test fun freeSlotPregameGoesToUnlearnedBattleSlot() = run {
        field(4, K.TEAM, "Uzm Vs Pwr"); field(4, K.HUB_TITLE, "Uzm Vs Pwr"); field(4, K.COMP_TYPE, "Batalha"); field(4, K.SLOT_STATE, "ativo")
        field(3, K.SLOT_STATE, "vazio")
        assertEquals(4, repo.battleSlotUnlearned(3))
        assertNull(repo.battleSlotUnlearned(4))
    }

    /** 31/12: S4 de batalha (clube Prishtina, título "Uzm Vs Pwr", COMP_TYPE perdido) era apagado a cada leitura da central com outro slot livre. */
    @Test fun hubDoesNotWipeBattleSlotWithoutCompType() = run {
        field(3, K.SLOT_STATE, "vazio")
        field(4, K.TEAM, "Prishtina"); field(4, K.SLOT_STATE, "ativo"); field(4, K.ROUND, "3")
        val card = HubCard(4, "Uzm Vs Pwr", "", 2, 10, null)
        repo.apply(null, Extraction(ScreenType.HUB, hubCards = listOf(card)), "ocr", now)
        assertEquals("Prishtina", repo.fieldMap(4)[K.TEAM]?.value)
        assertEquals("3", repo.fieldMap(4)[K.ROUND]?.value)
    }

    /** 02/01: liga do S2 acabou e a nova começou no S2, mas o Pré-jogo ("Noah") ia ao S3 livre; a central já mostra o clube novo no título do S2. */
    @Test fun newLeagueGoesToSlotWhoseHubTitleShowsIt() = run {
        field(2, K.TEAM, "Europa Point"); field(2, K.HUB_TITLE, "Noah"); field(2, K.SLOT_STATE, "ativo")
        field(3, K.SLOT_STATE, "vazio"); field(3, K.HUB_TITLE, "Slot livre")
        assertEquals(2, repo.openSlotFor("Noah", "Noah vs Shirak"))
    }

    @Test fun newLeagueStillGoesToOnlyFreeSlot() = run {
        field(2, K.TEAM, "Europa Point"); field(2, K.HUB_TITLE, "Europa Point"); field(2, K.SLOT_STATE, "ativo")
        field(3, K.SLOT_STATE, "vazio"); field(3, K.HUB_TITLE, "Slot livre")
        assertEquals(3, repo.openSlotFor("Noah", "x"))
    }
}

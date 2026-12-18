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

/** Lote 18/12 — S2 "Europa" × "Europa Point": banco JÁ contaminado (time, cadastro, Evolução). Room real em memória, dados sintéticos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round64IntegrationTest {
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

    private fun club(id: String, name: String, vararg src: String) = Clubs.Club(id, name, mutableListOf(), 3, true, src.toMutableSet(), 0L, mutableMapOf(), null)
    private suspend fun contaminate(hubTitle: String = "Europa Point", teamSource: String = "squad") {
        // S2 contaminado: o plantel do rival "Europa" foi tomado como meu time
        repo.dao.putField(FieldEntity(2, K.TEAM, "Europa", 0.8, now, teamSource))
        repo.dao.putField(FieldEntity(2, K.HUB_TITLE, hubTitle, 0.8, now, "hub"))
        repo.dao.putField(FieldEntity(2, K.RIVAL_TEAM, "Glacis United", 0.9, now, "ocr"))
        repo.dao.putPlan(PlanEntity(2, "clubs", Clubs.toJson(listOf(club("c01", "Europa Point", "carrossel"), club("c06", "Europa", "time", "carrossel"), club("c07", "Glacis United", "calendario"))).toString(), now))
        repo.dao.putPlan(PlanEntity(2, "evoteam", "Europa", now))
        repo.dao.putPlan(PlanEntity(2, "weekly", "{\"w\":[1,2,3]}", now))
        // vizinhos que NÃO podem mudar
        for (s in listOf(1, 3, 4)) {
            repo.dao.putField(FieldEntity(s, K.TEAM, "Clube S$s", 0.9, now, "hub")); repo.dao.putField(FieldEntity(s, K.HUB_TITLE, "Clube S$s", 0.9, now, "hub"))
            repo.dao.putPlan(PlanEntity(s, "evoteam", "Clube S$s", now))
        }
    }
    private fun touch(slot: Int) = Extraction(ScreenType.STADIUM)
    private suspend fun snapshot(slot: Int) = repo.dao.fieldsOf(slot).associate { it.fkey to it.fvalue } to repo.dao.plansOf(slot).associate { it.kind to it.json }
    private suspend fun regOf(slot: Int) = Clubs.parse(JSONObject(repo.dao.plan(slot, "clubs")!!.json))

    @Test fun contaminatedDbIsRepairedOnlyWhereProved() = run {
        contaminate()
        val s1 = snapshot(1); val s3 = snapshot(3); val s4 = snapshot(4)
        repo.apply(2, touch(2), "ocr", now + 1000)
        assertEquals("Europa Point", repo.fieldMap(2)[K.TEAM]?.value)                   // time próprio
        val reg = regOf(2)
        assertEquals(setOf("carrossel"), reg.first { it.name == "Europa" }.src)           // Europa continua clube legítimo, sem a marca "time"
        assertNotNull(reg.firstOrNull { it.name == "Europa" })                            // registro preservado
        assertEquals("Europa Point", repo.dao.plan(2, "evoteam")?.json)                   // Evolução volta ao clube provado
        assertEquals("{\"w\":[1,2,3]}", repo.dao.plan(2, "weekly")?.json)                 // nada apagado
        assertEquals("Glacis United", repo.fieldMap(2)[K.RIVAL_TEAM]?.value)             // rival intacto
        assertEquals(s1, snapshot(1)); assertEquals(s3, snapshot(3)); assertEquals(s4, snapshot(4))
    }

    @Test fun repeatingAndReopeningChangesNothing() = run {
        contaminate()
        repo.apply(2, touch(2), "ocr", now + 1000)
        val after1 = snapshot(2)
        repo.apply(2, touch(2), "ocr", now + 2000)
        Repo(ctx).apply(2, touch(2), "ocr", now + 3000)       // "reabertura": instância nova sobre o mesmo banco
        assertEquals(after1.first.filterKeys { it != K.TEAM }, snapshot(2).first.filterKeys { it != K.TEAM })
        assertEquals("Europa Point", repo.fieldMap(2)[K.TEAM]?.value)
        assertEquals(after1.second["clubs"], snapshot(2).second["clubs"])
    }

    @Test fun contaminatedHubTitleDoesNotProveAnything() = run {
        contaminate(hubTitle = "Ídolo 363 817 Europa Point")
        repo.apply(2, touch(2), "ocr", now + 1000)
        assertEquals("Europa", repo.fieldMap(2)[K.TEAM]?.value)       // sem prova, nada é "consertado" às cegas
    }

    @Test fun manualTeamNameIsNeverTouched() = run {
        contaminate(teamSource = "manual")
        repo.apply(2, touch(2), "ocr", now + 1000)
        assertEquals("Europa", repo.fieldMap(2)[K.TEAM]?.value)
    }

    @Test fun anotherSlotsRepairDoesNotCrossOver() = run {
        contaminate()
        val s2 = snapshot(2)
        repo.apply(3, touch(3), "ocr", now + 1000)               // trocar de slot: só o 3 é tocado
        assertEquals(s2, snapshot(2))
    }
}

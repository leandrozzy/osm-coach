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

/** 82ª rodada: "Europa Point" × "Europa" no plantel/Pré-jogo e voto do horário do jogo. Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round39IntegrationTest {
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

    private suspend fun setupS2() {
        field(2, K.TEAM, "Europa Point"); field(2, K.RIVAL_TEAM, "Europa"); field(2, K.SLOT_STATE, "ativo")
        field(2, K.COMPETITION, "Gibraltar"); field(2, K.ROUND, "4")
    }
    private fun squad(owner: String) = Extraction(ScreenType.SQUAD, ownerTeam = owner,
        players = listOf(PlayerRead("Finne", 31, "PL", "ATA", 80, "5M", false, false), PlayerRead("Aluko", 27, "DC", "DEF", 78, "4M", false, false)))

    // o plantel do RIVAL "Europa" não vira o meu e não troca o meu time
    @Test fun rivalSquadWithPrefixNameDoesNotOverwriteMyTeam() = run {
        setupS2()
        repo.apply(2, squad("Europa"), "ocr", now)
        assertEquals("Europa Point", team(2))
        assertTrue(repo.dao.playersOf(2).none { it.owner == "MY" })
    }

    // meu plantel continua sendo meu
    @Test fun mySquadStillMine() = run {
        setupS2()
        repo.apply(2, squad("Europa Point"), "ocr", now)
        assertEquals("Europa Point", team(2))
        assertTrue(repo.dao.playersOf(2).any { it.owner == "MY" })
    }

    // dado já corrompido (time guardado = nome do rival): o Pré-jogo conserta e NÃO apaga a competição
    @Test fun pregameRepairsTeamStoredAsRivalName() = run {
        field(2, K.TEAM, "Europa"); field(2, K.RIVAL_TEAM, "Europa"); field(2, K.SLOT_STATE, "ativo")
        field(2, K.COMPETITION, "Gibraltar"); field(2, K.ROUND, "4"); field(2, K.RIVAL_FORMATION, "4-3-3 A")
        val ex = Extraction(ScreenType.PREGAME, roundRead = 4, fields = mapOf(
            K.TEAM to Reading("Europa Point", 0.9), K.RIVAL_TEAM to Reading("Europa", 0.9), K.ROUND to Reading("4", 0.9)))
        repo.apply(2, ex, "ocr", now)
        assertEquals("Europa Point", team(2))
        assertEquals("4-3-3 A", repo.fieldMap(2)[K.RIVAL_FORMATION]?.value)   // a Análise do rival continua
        assertEquals("Gibraltar", repo.fieldMap(2)[K.COMPETITION]?.value)
    }

    // contagem lida errada uma vez ("1h 45m" em vez de "11h 45m") não troca o horário do jogo
    @Test fun matchAtOneBadCountdownIsIgnored() = run {
        setupS2()
        val good = ((now + 11 * 3600_000L + 45 * 60_000L) / 60000L) * 60000L
        val bad = ((now + 1 * 3600_000L + 45 * 60_000L) / 60000L) * 60000L
        fun pre(at: Long) = Extraction(ScreenType.PREGAME, roundRead = 4, fields = mapOf(K.MATCH_AT to Reading(at.toString(), 0.8), K.ROUND to Reading("4", 0.9)))
        repo.apply(2, pre(good), "ocr", now)
        repo.apply(2, pre(bad), "ocr", now + 5000)
        repo.apply(2, pre(good), "ocr", now + 9000)
        repo.apply(2, pre(bad), "ocr", now + 12000)
        assertEquals(good, repo.fieldMap(2)[K.MATCH_AT]?.value?.toLong())
    }
}

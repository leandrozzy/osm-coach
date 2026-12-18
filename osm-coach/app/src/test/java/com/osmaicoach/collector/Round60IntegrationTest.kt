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

/** Lote 18/12 — envio do diagnóstico ao GitHub só para repositório confirmado PRIVADO (respostas simuladas; nada sai pela rede). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round60IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private val calls = ArrayList<String>()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db)
        Settings.put(ctx, DiagGit.REPO, "dono/priv"); Settings.put(ctx, DiagGit.TOKEN, "x".repeat(30)); Settings.put(ctx, DiagGit.ON, "1")
        calls.clear()
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close(); DiagGit.http = { m, u, t, b -> Pair(-1, "restaurar") } }

    private fun fake(repoReply: Pair<Int, String>) {
        DiagGit.http = { m, u, _, _ -> calls.add("$m $u"); if (m == "GET" && u.endsWith("/repos/dono/priv")) repoReply else if (m == "PUT") Pair(500, "stop") else Pair(404, "{\"message\":\"Not Found\"}") }
    }
    private fun runIt(force: Boolean) = runBlocking { DiagGit.run(ctx, force) }
    private fun puts() = calls.count { it.startsWith("PUT") }

    @Test fun publicRepoBlocksEverySend() {
        fake(Pair(200, "{\"private\":false}"))
        for (f in listOf(false, true)) { val m = runIt(f); assertTrue(m, m.startsWith("Envio bloqueado") && m.contains("PÚBLICO")) }
        assertEquals(0, puts())
        assertTrue(DiagGit.enabled(ctx))   // o opt-in continua como estava
    }
    @Test fun failedLookupBlocks() {
        fake(Pair(502, "<html><title>Bad gateway</title></html>"))
        assertTrue(runIt(false).startsWith("Envio bloqueado")); assertEquals(0, puts())
        DiagGit.http = { _, _, _, _ -> throw java.io.IOException("sem rede") }
        assertTrue(runIt(true).startsWith("Envio bloqueado")); assertEquals(0, puts())
    }
    @Test fun unknownVisibilityBlocks() {
        fake(Pair(200, "{\"name\":\"priv\"}"))
        assertTrue(runIt(false).contains("não informa")); assertEquals(0, puts())
        fake(Pair(404, "{\"message\":\"Not Found\"}"))
        assertTrue(runIt(false).startsWith("Envio bloqueado")); assertEquals(0, puts())
    }
    @Test fun confirmedPrivateGoesAhead() {
        fake(Pair(200, "{\"private\":true}"))
        assertNull(DiagGit.privateBlock("dono/priv", "t"))
        val m = runIt(false)
        assertTrue(m, m.startsWith("Não enviou"))   // passou da checagem e tentou gravar (o PUT simulado falha de propósito)
        assertTrue(puts() >= 1)
        assertTrue(calls.none { it.startsWith("DELETE") || it.startsWith("PATCH") })   // nunca altera a visibilidade
    }
}

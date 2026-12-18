package com.osmaicoach.collector

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lote 18/12 — agenda de reserva: falha de consulta não é agenda vazia, duplicatas do app saem, evento do usuário fica, lembrete atrasado só vale na partida atual. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round63IntegrationTest {
    private lateinit var ctx: Context
    private val now = 1_800_000_000_000L
    private val MIN = 60_000L

    /** Agenda em memória: id -> (seq da marca ou null = evento do usuário, início). */
    private class Fake : CalendarSync.CalStore {
        val ev = LinkedHashMap<Long, Pair<String?, Long>>()
        var next = 100L
        var failQuery = false; var failDelete = false; var inserts = 0
        override fun calendarId(): Long? = 1L
        override fun tagged(seq: String): List<Long>? = if (failQuery) null else ev.filter { it.value.first == seq }.keys.toList()
        override fun insert(calId: Long, title: String, text: String, start: Long): Long? {
            inserts++; val seq = Regex("\\[osmcoach:([^\\]]*)]").find(text)?.groupValues?.get(1); val id = next++; ev[id] = Pair(seq, start); return id
        }
        override fun delete(id: Long): Boolean = if (failDelete) false else { ev.remove(id); true }
        fun mine(seq: String) = ev.filter { it.value.first == seq }.size
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("calsync", Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun want(matchAt: Long) = listOf(
        Push.Item("g1_tactic", matchAt - 60 * MIN, "T-60", "tática"), Push.Item("g1_pre", matchAt - 12 * MIN, "T-12", "pré"))

    @Test fun oneT60AndOneT12PerMatchAndRepeatingIsIdempotent() {
        val st = Fake(); val m = now + 5 * 3_600_000L
        repeat(3) { CalendarSync.syncWith(ctx, st, want(m), now) }
        assertEquals(1, st.mine("g1_tactic")); assertEquals(1, st.mine("g1_pre")); assertEquals(2, st.inserts)
    }

    @Test fun failedQueryIsNotAnEmptyCalendar() {
        val st = Fake(); st.failQuery = true; val m = now + 5 * 3_600_000L
        CalendarSync.syncWith(ctx, st, want(m), now)
        assertEquals(0, st.inserts)              // não sabe o que já existe: não cria
        st.failQuery = false
        CalendarSync.syncWith(ctx, st, want(m), now)
        assertEquals(1, st.mine("g1_tactic")); assertEquals(1, st.mine("g1_pre"))
    }

    @Test fun changedTimeReplacesInsteadOfAdding() {
        val st = Fake(); val m = now + 5 * 3_600_000L
        CalendarSync.syncWith(ctx, st, want(m), now)
        CalendarSync.syncWith(ctx, st, want(m + 30 * MIN), now)
        assertEquals(1, st.mine("g1_tactic")); assertEquals(1, st.mine("g1_pre"))
        val m2 = m + 30 * MIN
        assertEquals(m2 - 60 * MIN + Push.LATE_MS + CalendarSync.EXTRA_MS, st.ev.values.first { it.first == "g1_tactic" }.second)
        assertEquals(m2 - 12 * MIN + Push.LATE_MS + CalendarSync.EXTRA_MS, st.ev.values.first { it.first == "g1_pre" }.second)
    }

    @Test fun oldDuplicatesWithSameTimeAreReconciledAndUserEventStays() {
        val st = Fake(); val m = now + 5 * 3_600_000L
        CalendarSync.syncWith(ctx, st, want(m), now)
        val start = st.ev.values.first { it.first == "g1_pre" }.second
        st.ev[500] = Pair("g1_pre", start); st.ev[501] = Pair("g1_pre", start)   // duplicatas antigas do app
        st.ev[900] = Pair(null, start)                                           // evento do usuário
        CalendarSync.syncWith(ctx, st, want(m), now)
        assertEquals(1, st.mine("g1_pre")); assertEquals(1, st.mine("g1_tactic"))
        assertTrue(st.ev.containsKey(900))
    }

    @Test fun duplicateCleanupDoesNothingWhenQueryFails() {
        val st = Fake(); val m = now + 5 * 3_600_000L
        CalendarSync.syncWith(ctx, st, want(m), now)
        val start = st.ev.values.first { it.first == "g1_pre" }.second
        st.ev[500] = Pair("g1_pre", start)
        st.failQuery = true
        CalendarSync.syncWith(ctx, st, want(m), now)
        assertEquals(2, st.mine("g1_pre"))        // não consegue confirmar: não apaga às cegas
    }

    @Test fun failedDeleteDoesNotCreateAnotherOne() {
        val st = Fake(); val m = now + 5 * 3_600_000L
        CalendarSync.syncWith(ctx, st, want(m), now)
        st.failDelete = true
        CalendarSync.syncWith(ctx, st, want(m + 40 * MIN), now)
        assertEquals(1, st.mine("g1_pre")); assertEquals(2, st.inserts)
    }

    @Test fun delayedReminderOnlyForCurrentUnstartedMatchWithTacticStillNeeded() {
        val m = now + 3_600_000L
        val ev60 = m - 60 * MIN + Push.LATE_MS + CalendarSync.EXTRA_MS
        val ev12 = m - 12 * MIN + Push.LATE_MS + CalendarSync.EXTRA_MS
        assertTrue(Notifier.reserveOk("tactic", m, ev60, now, true, tacticReady = false))
        assertFalse(Notifier.reserveOk("tactic", m, ev60, now, true, tacticReady = true))         // tática já pronta
        assertFalse(Notifier.reserveOk("tactic", m, ev60, m + 1, true, tacticReady = false))      // partida começou
        assertFalse(Notifier.reserveOk("tactic", m + 2 * 3_600_000L, ev60, now, true, false))     // lembrete de outra partida (horário mudou)
        assertFalse(Notifier.reserveOk("tactic", null, ev60, now, true, false))
        assertTrue(Notifier.reserveOk("pre", m, ev12, now + 50 * MIN, true, tacticReady = true))  // pré: releitura do rival vale mesmo com tática pronta
        assertFalse(Notifier.reserveOk("pre", m, ev60, now, true, false))                         // horário de outro tipo/partida
    }

    @Test fun trainingAlertsAreNotTouchedByTheReserveCheck() {
        kotlinx.coroutines.runBlocking {
            assertTrue(Notifier.reserveStillValid(ctx, "t1_treino", now, now))
            assertTrue(Notifier.reserveStillValid(ctx, "test", now, now))
        }
    }
}

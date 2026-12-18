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

/** A1/A3/A4 com Room REAL em memória (banco descartável, dados fictícios): sequência real = Parsers.report → ReportRoute → SlotStateMachine → Repo.apply. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round35IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private var reportCtx: ReportCtx? = null
    private val machine = SlotStateMachine()
    private var now = System.currentTimeMillis()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }

    private suspend fun field(slot: Int, k: String, v: String) = repo.dao.putField(FieldEntity(slot, k, v, 0.9, now, "tela"))
    private suspend fun slot(s: Int, team: String, rival: String, nick: String = "") {
        field(s, K.TEAM, team); field(s, K.RIVAL_TEAM, rival); if (nick.isNotEmpty()) field(s, K.RIVAL_NICK, nick); field(s, K.ROUND, "23")
    }
    private fun note(team: String = "Fluminense", noise: String = "", nick: String = "UzM NeyDA CLT [S1]", form: String = "6-3-1 A") = listOf(
        Fx.line(if (noise == "SEP") team else noise + team, 0.20f, 0.275f, 0.2f, 0.04f), Fx.line(nick, 0.20f, 0.32f, 0.2f, 0.04f),
        Fx.line("Pelo que pude ver, $team deu ordens aos jogadores para usarem entradas Agressivo.", 0.20f, 0.38f, 0.4f),
        Fx.line("Também consegui descobrir a formação. Parece que vão jogar num $form", 0.20f, 0.42f, 0.4f),
        Fx.line("Tenho a certeza que eles não foram em Estágio.", 0.20f, 0.46f, 0.3f), Fx.line("Nível do estádio: 2", 0.10f, 0.51f, 0.12f)
    )
    private fun withNoiseLine(l: List<OcrLine>, noise: String) = if (noise == "SEP") listOf(Fx.line("=", 0.06f, 0.268f, 0.02f)) + l else l
    private fun campo(withHeader: Boolean = true) = Fx.ocr(*((if (withHeader) note() else note().drop(2)) + listOf(Fx.line("Formação: 6-3-1 A", 0.70f, 0.03f, 0.2f))).toTypedArray())
    private fun tatica(withHeader: Boolean = true) = Fx.ocr(*((if (withHeader) note() else note().drop(2)) + listOf(
        Fx.line("Jogo de passe", 0.70f, 0.03f, 0.15f), Fx.line("Marcação", 0.67f, 0.68f, 0.08f), Fx.line("À zona", 0.67f, 0.72f, 0.06f),
        Fx.line("Fazer fora-de-jogo", 0.95f, 0.68f, 0.15f), Fx.line("Sim", 0.95f, 0.72f, 0.04f))).toTypedArray())

    /** Uma captura passando pelo mesmo caminho do Pipeline (identidade antes de gravar). Devolve o slot gravado (ou null). */
    private suspend fun capture(o: OcrResult): Int? {
        now += 3000
        var ex = Parsers.report(o)
        ex = ReportRoute.prepare(ex, o, machine.current, reportCtx, machine.current?.let { repo.fieldMap(it)[K.ROUND]?.value }, now)
        val asg = machine.onScreen(ScreenType.REPORT, ex.teamCandidates, ex.roundRead, ex.ownerTeam, repo.knownIdentities())
        val rv = ex.teamCandidates.firstOrNull()
        if (asg.slot != null && rv != null) reportCtx = ReportCtx(asg.slot!!, rv, now, repo.fieldMap(asg.slot!!)[K.ROUND]?.value)
        if (asg.slot == null) return null
        repo.apply(asg.slot, ex, "ocr", now); return asg.slot
    }
    private suspend fun fields(s: Int) = repo.fieldMap(s).mapValues { it.value.value }
    private suspend fun snap(s: Int) = repo.fieldMap(s).toSortedMap().map { it.key + "=" + it.value.value }.joinToString("|")

    private suspend fun assertRead(s: Int) {
        val f = fields(s)
        assertEquals("6-3-1 A", f[K.RIVAL_FORMATION]); assertEquals("Jogo de passe", f[K.RIVAL_PLAN])
        assertEquals("À zona", f[K.RIVAL_MARKING]); assertEquals("Sim", f[K.RIVAL_OFFSIDE]); assertEquals("Agressivo", f[K.RIVAL_TACKLE])
    }

    @Test fun a1_a4_bothOrders_withNeighbourSlotActive_reachRightSlotOnly() = run {
        for (order in listOf(0, 1)) {
            setUpFresh()
            slot(1, "Meu S1", "Fluminense", "UzM NeyDA CLT"); slot(2, "Meu S2", "Outro Rival", "Fulano Y")
            val before2 = snap(2)
            machine.adopt(2)   // slot vizinho é o ativo na sessão (o caso que a herança errava)
            val pages = if (order == 0) listOf(campo(), tatica()) else listOf(tatica(), campo())
            for (p in pages) assertEquals(1, capture(p))
            assertRead(1)
            assertEquals("slot vizinho intacto", before2, snap(2))
            // captura repetida não limpa nem muda
            assertEquals(1, capture(pages[0])); assertRead(1)
            // reabrir o slot / ler o que o bolha e a tática usam
            val g = Director.groups(repo.fieldMap(1), now)
            assertTrue("formação e estilo lidos: " + g.joinToString { it.missing.toString() }, g[1].ok)
        }
    }

    @Test fun a3_sameRivalInTwoSlots_nothingIsWritten() = run {
        slot(1, "Meu S1", "Fluminense", "UzM NeyDA CLT"); slot(2, "Meu S2", "Fluminense", "UzM NeyDA CLT")
        machine.adopt(2)
        val b1 = snap(1); val b2 = snap(2)
        assertNull(capture(campo())); assertNull(capture(tatica()))
        assertEquals(b1, snap(1)); assertEquals(b2, snap(2))
        // pendente também não cai no "primeiro slot reconhecido"
        val e = Parsers.report(campo())
        val ids = repo.knownIdentities()
        assertFalse(ReportRoute.pendingFits(e, 1, ids)); assertFalse(ReportRoute.pendingFits(e, 2, ids))
    }

    @Test fun a3_unknownRivalOrNoIdentity_isNotAssignedByInheritance() = run {
        slot(1, "Meu S1", "Fluminense", "UzM NeyDA CLT"); slot(2, "Meu S2", "Outro Rival", "Fulano Y")
        machine.adopt(2)
        val b1 = snap(1); val b2 = snap(2)
        assertNull("sem cabeçalho e sem sessão provada", capture(campo(withHeader = false)))
        assertNull("rival que nenhum slot tem", capture(Fx.ocr(*(note(team = "Time Desconhecido", nick = "Ninguém Z [S2]")).toTypedArray())))
        assertEquals(b1, snap(1)); assertEquals(b2, snap(2))
        val e = Parsers.report(campo())
        assertTrue(ReportRoute.pendingFits(e, 1, repo.knownIdentities()))
        assertFalse(ReportRoute.pendingFits(e, 2, repo.knownIdentities()))
        assertFalse(ReportRoute.pendingFits(Extraction(ScreenType.REPORT), 1, repo.knownIdentities()))
    }

    @Test fun a4_pageAfterGameChange_isNotMergedIntoNewGame() = run {
        slot(1, "Meu S1", "Fluminense", "UzM NeyDA CLT")
        assertEquals(1, capture(campo()))
        assertEquals("6-3-1 A", fields(1)[K.RIVAL_FORMATION])
        // o slot passa a outro jogo (Pré-jogo leu outro rival); a próxima página (rolada, sem cabeçalho) não pode herdar o rival antigo
        field(1, K.RIVAL_TEAM, "Novo Rival"); field(1, K.RIVAL_NICK, "Novo Apelido"); field(1, K.RIVAL_FORMATION, "4-4-2 B")
        val before = snap(1)
        assertNull(capture(tatica(withHeader = false)))
        assertEquals(before, snap(1))
    }

    @Test fun a1_noiseBeforeClub_savedClubWithoutCoachNick_bothOrders_neighbourIntact() = run {
        for (noise in listOf("= ", "=", "• ", "SEP")) for (order in listOf(0, 1)) {
            setUpFresh()
            slot(1, "Meu S1", "Fluminense"); slot(2, "Meu S2", "Outro Rival", "Fulano Y")   // clube salvo, SEM apelido do técnico
            val before2 = snap(2)
            machine.adopt(2)
            fun page(tac: Boolean) = Fx.ocr(*(withNoiseLine(note(noise = noise), noise) + (if (tac) listOf(
                Fx.line("Jogo de passe", 0.70f, 0.03f, 0.15f), Fx.line("Marcação", 0.67f, 0.68f, 0.08f), Fx.line("À zona", 0.67f, 0.72f, 0.06f),
                Fx.line("Fazer fora-de-jogo", 0.95f, 0.68f, 0.15f), Fx.line("Sim", 0.95f, 0.72f, 0.04f)) else listOf(Fx.line("Formação: 6-3-1 A", 0.70f, 0.03f, 0.2f)))).toTypedArray())
            for (tac in if (order == 0) listOf(false, true) else listOf(true, false)) assertEquals("ruído '$noise'", 1, capture(page(tac)))
            assertRead(1)
            assertEquals(before2, snap(2))
        }
    }

    @Test fun a4_sameRivalNewRound_headerlessPageIsNotMerged_headerPageIsTheNewGame() = run {
        slot(1, "Meu S1", "Fluminense")
        assertEquals(1, capture(campo()))
        assertEquals("6-3-1 A", fields(1)[K.RIVAL_FORMATION])
        field(1, K.ROUND, "24")   // Pré-jogo: próxima rodada, MESMO rival
        val before = snap(1)
        assertNull("página rolada sem cabeçalho não herda a rodada anterior", capture(tatica(withHeader = false)))
        assertEquals(before, snap(1))
        assertEquals("com cabeçalho é leitura da tela atual", 1, capture(tatica()))
        assertEquals("Jogo de passe", fields(1)[K.RIVAL_PLAN])
    }

    private suspend fun setUpFresh() {
        db.clearAllTables(); reportCtx = null
    }
}

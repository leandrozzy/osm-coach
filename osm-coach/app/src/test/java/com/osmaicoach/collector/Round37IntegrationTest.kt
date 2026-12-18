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

/** 79ª rodada (auditoria 543): replay, fim ao vivo sem edição, restauração, vínculo de plano/partida. Room real em memória, dados fictícios. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round37IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private var now = System.currentTimeMillis()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db); repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }
    private fun run(b: suspend () -> Unit) = runBlocking { b() }
    private suspend fun field(slot: Int, k: String, v: String, at: Long = now, src: String = "tela") = repo.dao.putField(FieldEntity(slot, k, v, 0.9, at, src))
    private suspend fun snap(s: Int) = repo.fieldMap(s).toSortedMap().map { it.key + "=" + it.value.value }.joinToString("|") + "#" + repo.dao.matchesOf(s).size +
        "#" + (repo.dao.plan(s, "tactic")?.json ?: "") + "#" + (repo.dao.plan(s, "edition")?.json ?: "") + "#" + repo.dao.matchReports(s).size

    private suspend fun setupS3() {
        field(3, K.TEAM, "Red Bull Bragantino"); field(3, K.ROUND_TOTAL, "43"); field(3, K.ROUND_DONE, "23"); field(3, K.ROUND, "24")
        field(3, K.RIVAL_TEAM, "Esporte Clube Bahia"); field(3, K.SLOT_STATE, "ativo")
        repo.dao.putPlan(PlanEntity(3, "tactic", JSONObject().put("formation", "4-3-3 A").toString(), now))
        MatchIdentity.edition(repo, 3, now - 3600000L)
    }
    private fun hubEmpty(slot: Int) = Extraction(ScreenType.HUB, hubCards = listOf(HubCard(slot, "", "", null, null, "vazio")))

    // P0-1a: duas Centrais antigas ("slot vazio") com 15 s de intervalo NÃO arquivam a edição ativa
    @Test fun replayOldHubEmptyNeverArchives() = run {
        setupS3()
        val before = snap(3)
        val old = now - 5 * 3600000L
        repo.apply(null, hubEmpty(3), "reprocess", old)
        repo.apply(null, hubEmpty(3), "reprocess", old + 16000L)
        repo.apply(null, hubEmpty(3), "reprocess", old + 40000L)
        assertEquals(before, snap(3))
    }

    // P0-1b: Pré-jogo histórico (J2, outro rival) não arquiva nem troca o rival atual
    @Test fun replayOldPregameJ2DoesNotArchiveOrReplaceRival() = run {
        setupS3()
        val before = snap(3)
        val ex = Extraction(
            ScreenType.PREGAME, roundRead = 2,
            fields = mapOf(K.ROUND to Reading("2", 0.9), K.RIVAL_TEAM to Reading("SC Verl", 0.9), K.TEAM to Reading("Red Bull Bragantino", 0.9))
        )
        repo.apply(3, ex, "reprocess", now - 20L * 86400000L)
        repo.apply(3, ex, "reprocess", now - 20L * 86400000L + 20000L)
        assertEquals(before, snap(3))
    }

    private fun overRead() = Parsers.seasonSummary(Fx.ocr(Fx.line("A época acabou.", 0.5f, 0.15f, 0.3f)), "KF Laçi")
    private suspend fun setupEnded(withEdition: Boolean) {
        field(4, K.TEAM, "KF Laçi"); field(4, K.ROUND_TOTAL, "10"); field(4, K.ROUND_DONE, "10"); field(4, K.SLOT_STATE, "ativo")
        repo.dao.putPlan(PlanEntity(4, "tactic", JSONObject().put("formation", "4-4-2 A").toString(), now))
        if (withEdition) MatchIdentity.edition(repo, 4, now - 3600000L)
    }

    // P0-2: clube reconhecido mas SEM ID de edição: "A época acabou" não limpa nada nem grava marcador
    @Test fun liveEndWithoutEditionChangesNothing() = run {
        setupEnded(false)
        val before = snap(4) + (repo.dao.plan(4, "season")?.json ?: "")
        assertTrue(overRead().over)
        repo.recordSeasonScreen(4, overRead(), now, SeasonGate.Proof.NAME, null)
        assertEquals(before, snap(4) + (repo.dao.plan(4, "season")?.json ?: ""))
        assertNotNull(repo.dao.plan(4, "tactic"))
    }

    // P0-2: com slot + edição confirmados o fim legítimo vale, mesmo sem posição/campeão lidos, e é registrado
    @Test fun liveEndWithEditionIsRecordedEvenWithoutRank() = run {
        setupEnded(true)
        val eid = SeasonGate.peekEdition(repo, 4)
        repo.recordSeasonScreen(4, overRead(), now, SeasonGate.Proof.NAME, eid)
        assertTrue(JSONObject(repo.dao.plan(4, "season")!!.json).optBoolean("over"))
        assertNull(repo.dao.plan(4, "tactic"))
        assertTrue(repo.dao.plansOf(4).any { it.kind.startsWith("old_E") && it.kind.endsWith("_tactic") })
    }

    // P0-3: diagnóstico de OUTRA edição (ou sem edição) não repovoa a base ativa; importar 2× não muda nada
    private fun diag(edition: String?, calKey: String): JSONObject {
        val plans = JSONObject().put("tactic", JSONObject().put("formation", "5-3-2 A").toString())
        if (edition != null) plans.put("edition", JSONObject().put("id", edition).toString())
        val slot = JSONObject().put("slot", 3)
            .put("fields", JSONObject().put(K.TEAM, JSONObject().put("v", "Red Bull Bragantino").put("at", now - 86400000L))
                .put(K.RIVAL_TEAM, JSONObject().put("v", "SC Verl").put("at", now - 86400000L)))
            .put("players", org.json.JSONArray())
            .put("matches", org.json.JSONArray().put(JSONObject().put("key", calKey).put("label", "Liga").put("round", 2).put("opp", "SC Verl").put("at", now - 86400000L)))
            .put("plans", plans)
        return JSONObject().put("at", now - 86400000L).put("slots", org.json.JSONArray().put(slot))
    }

    @Test fun restoreOfOtherEditionIsHistoryOnlyAndIdempotent() = run {
        setupS3()
        val before = snap(3)
        for (round in 1..2) {
            DiagRestore.restore(ctx, diag("eOUTRA3", "L2"), setOf(3))
            assertEquals(before, snap(3).replace(Regex("#legacy.*"), ""))
        }
        assertEquals(0, repo.dao.matchesOf(3).size)
        assertEquals(1, repo.dao.plansOf(3).count { it.kind.startsWith("legacy_diag_") })
        val pv = DiagRestore.preview(ctx, diag("eOUTRA3", "L2"), setOf(3)).single()
        assertTrue(pv.historyOnly)
    }

    @Test fun restoreWithoutEditionInDiagIsHistoryOnly() = run {
        setupS3()
        DiagRestore.restore(ctx, diag(null, "L2"), setOf(3))
        assertEquals(0, repo.dao.matchesOf(3).size)
        assertEquals("Esporte Clube Bahia", repo.fieldMap(3)[K.RIVAL_TEAM]!!.value)
    }

    @Test fun restoreOfSameEditionStillMergesMissingData() = run {
        setupS3()
        val eid = SeasonGate.peekEdition(repo, 3)!!
        DiagRestore.restore(ctx, diag(eid, "L2"), setOf(3))
        assertEquals(1, repo.dao.matchesOf(3).size)
    }

    // P1-4: plano da J23 aceito na J24 contra o mesmo rival e horário parecido (antes: valia pelo horário)
    @Test fun previousRoundPlanIsNotValidForNewMatch() = run {
        val at = now + 5 * 3600000L
        val f = mapOf(K.MATCH_AT to StoredField(at.toString(), 0.9, now), K.ROUND to StoredField("24", 0.9, now))
        val j23 = JSONObject().put("forRound", 23).put("matchAt", at + 3600000L).put("formation", "4-3-3 A")
        val j24 = JSONObject().put("forRound", 24).put("matchAt", at + 3600000L).put("formation", "4-3-3 A")
        assertFalse(Director.tacticValid(j23, now, f, now))
        assertTrue(Director.tacticValid(j24, now, f, now))
    }

    private suspend fun decisiveResult(plan: JSONObject): Decisive.Result {
        val f = repo.fieldMap(3)
        return Decisive.Result(
            Decisive.Kind.AJUSTE, "Ajuste 1 ponto", listOf(Decisive.Change("Pressão", "50", "60", "x")), slot = 3, rival = "Esporte Clube Bahia",
            mid = PlayedTactic.matchId(3, f), stamp = Decisive.stamp(plan), referee = Director.refereeNow(f), ctx = Decisive.readCtx(repo, 3, f)
        )
    }
    private suspend fun setupDecisive(planRound: Int) {
        setupS3()
        val at = now + 5 * 3600000L
        field(3, K.MATCH_AT, at.toString())
        val plan = JSONObject().put("forRound", planRound).put("matchAt", at).put("rival", "Esporte Clube Bahia").put("formation", "4-3-3 A").put("pressure", 50)
        repo.dao.putPlan(PlanEntity(3, "tactic", plan.toString(), now))
    }

    @Test fun decisiveRefusesPlanOfPreviousRound() = run {
        setupDecisive(23)
        val plan = JSONObject(repo.dao.plan(3, "tactic")!!.json)
        val msg = Decisive.applyToPlan(ctx, decisiveResult(plan))
        assertTrue(msg, msg.contains("Nada foi gravado") || msg.contains("mudou"))
        assertEquals(50, JSONObject(repo.dao.plan(3, "tactic")!!.json).optInt("pressure"))
    }

    @Test fun decisiveRefusesWhenRivalFormationChangesAfterQuery() = run {
        setupDecisive(24)
        field(3, K.RIVAL_FORMATION, "4-3-3 A")
        val plan = JSONObject(repo.dao.plan(3, "tactic")!!.json)
        val r = decisiveResult(plan)
        field(3, K.RIVAL_FORMATION, "5-3-2 B")
        val msg = Decisive.applyToPlan(ctx, r)
        assertTrue(msg, msg.contains("Nada foi gravado"))
        assertEquals(50, JSONObject(repo.dao.plan(3, "tactic")!!.json).optInt("pressure"))
    }

    // P1-6: um resultado 1×0 com DOIS logs da mesma partida conta UMA vitória; log de outra edição nunca vincula
    private fun mt(round: Int, opp: String) = MatchEntity(3, "L$round", "Liga", round, null, null, true, 1, 0, "V", opp, null, now)
    private fun tl(kind: String, round: Int, rival: String, eid: String?) = SlotCharts.RawLog(kind, JSONObject().put("round", round).put("rival", rival).put("result", "V").put("mtype", "Liga")
        .put("formation", "4-3-3 A").apply { eid?.let { put("eid", it) } }, false)

    @Test fun chartsCountOneGameWithTwoLogs() = run {
        val g = SlotCharts.build("Liga", listOf(mt(5, "SC Verl")), listOf(tl("tlog_R5", 5, "SC Verl", "e1"), tl("tlog_Q5", 5, "SC Verl", "e1")), 3, "e1")
        assertEquals(1, g.count { it.result == "V" })
    }

    @Test fun chartsOtherEditionLogNeverLinksToCurrentMatch() = run {
        val g = SlotCharts.build("Liga", listOf(mt(5, "SC Verl")), listOf(tl("tlog_R5", 5, "SC Verl", "eVELHA")), 3, "e1")
        val cur = g.first { !it.archived }
        assertFalse(cur.applied)
        assertEquals(1, g.count { !it.archived && it.result == "V" })
    }

    // P1-5: nome longo de competição não cola Copa na Liga; registro de outra edição não é herdado
    @Test fun matchIdLongNameKeepsCupSuffixAndEditionIsolatesPlayed() = run {
        val long = "Campeonato Brasileiro de Futebol Profissional Serie A"
        val liga = PlayedTactic.matchId(3, long, "43", 5, "SC Verl")
        val copa = PlayedTactic.matchId(3, long + "#copa", "43", 5, "SC Verl")
        assertNotEquals(liga, copa)
        setupS3()
        val eid = SeasonGate.peekEdition(repo, 3)!!
        val f = repo.fieldMap(3)
        val id = PlayedTactic.matchId(3, f)
        repo.dao.putPlan(PlanEntity(3, PlayedTactic.kind(id), JSONObject().put("id", id).put("eid", "eOUTRA").put("fields", JSONObject().put("pressure", JSONObject().put("v", "90").put("src", "tela").put("at", now))).toString(), now))
        assertNull(PlayedTactic.current(repo, 3)?.let { PlayedTactic.cell(it, "pressure") })
        PlayedTactic.record(repo, 3, mapOf("pressure" to "40"), "tela", now)
        val cur = PlayedTactic.current(repo, 3)!!
        assertEquals("40", PlayedTactic.cell(cur, "pressure")!!.optString("v"))
        assertEquals(eid, cur.optString("eid"))
    }

    // P1-7: a herança da jornada não se renova sozinha, não atravessa edição e some ao sair de Resultados
    @Test fun resultsHeaderlessInheritanceIsBounded() {
        val s = LeagueResults.Session()
        val head = LeagueResults.Parsed(10, emptyList())
        val none = LeagueResults.Parsed(null, emptyList())
        assertEquals(10, LeagueResults.resolveRound(head, 1, 0L, s, "e1"))
        assertEquals(10, LeagueResults.resolveRound(none, 1, 30_000L, s, "e1"))
        assertEquals(10, LeagueResults.resolveRound(none, 1, 60_000L, s, "e1"))
        assertEquals(10, LeagueResults.resolveRound(none, 1, 90_000L, s, "e1"))
        assertNull("cadeia de leituras sem cabeçalho não renova para sempre", LeagueResults.resolveRound(none, 1, 120_000L, s, "e1"))
        assertEquals(10, LeagueResults.resolveRound(head, 1, 200_000L, s, "e1"))
        assertNull("outra edição não herda", LeagueResults.resolveRound(none, 1, 210_000L, s, "e2"))
        assertEquals(10, LeagueResults.resolveRound(head, 1, 300_000L, s, "e1"))
        s.reset()
        assertNull("saiu de Resultados", LeagueResults.resolveRound(none, 1, 301_000L, s, "e1"))
    }

    // P1-8: nome explícito de equipe de batalha manda; aliases antigos só com o ajuste no padrão
    @Test fun battleExplicitNameWinsOverOldAliases() {
        assertEquals('L', Battle.mySide("Nova Equipe", "Nova Equipe", "uzMitaofc"))
        assertEquals('R', Battle.mySide("Nova Equipe", "uzMitaofc", "Nova Equipe"))
        assertNull("equipe antiga não é minha quando outra foi configurada", Battle.mySide("Nova Equipe", "uzMitaofc", "leandrozzy"))
        assertEquals('R', Battle.mySide("uzMitaofc", "Outra Equipe", "leandrozzy"))      // padrão: alias do treinador continua
        assertEquals('L', Battle.mySide("uzMitaofc, leandrozzy", "uzMitaofc", "Outra Equipe"))
    }

    // P1-9: mensagem de fim (campeão) de slot sem fim comprovado não entra no contexto da IA
    @Test fun endMessagesAreNotUsedWithoutProvenEnd() = run {
        setupS3()
        val at = now + 30L * 3600000L
        field(3, K.MATCH_AT, at.toString())
        repo.dao.putPlan(PlanEntity(3, "board", JSONObject().put("items", org.json.JSONArray().put(JSONObject().put("at", now).put("text", "Campeão da liga: KF Skënderbeu."))
            .put(JSONObject().put("at", now).put("text", "Direção: \"Fiquem no meio da tabela\""))).toString(), now))
        assertFalse(Hints.competitionOver(repo, 3))
        val usable = repo.boardMessages(3).filter { !Repo.isEndMessage(it) }
        assertEquals(1, usable.size)
        assertTrue(usable[0].startsWith("Direção"))
        assertTrue(Repo.isEndMessage("Campeão da liga: X."))
    }

    // regra da liga: jogador treinando no limite dispara o alarme (registro do alarme gravado, repete só após 20 min)
    @Test fun ruleAlarmFiresForTrainingAtLimitAndRepeatsAfter20Min() = run {
        setupS3()
        field(3, K.COMPETITION, "Liga Teste")
        SlotRules.save(repo, 3, "Proibido ultrapassar over de treino 95", now)
        repo.dao.putPlayer(PlayerEntity(3, "MY", "atk", "Atacante", 25, "ATA", "ATA", 94, null, true, false, now))
        repo.ruleAlarm(3, now)
        val a1 = repo.dao.plan(3, "rulealarm")
        assertNotNull("alarme registrado", a1)
        repo.ruleAlarm(3, now + 60_000L)
        assertEquals("não repete antes de 20 min", a1!!.json, repo.dao.plan(3, "rulealarm")!!.json)
        repo.ruleAlarm(3, now + 21 * 60_000L)
        assertNotEquals("repete depois de 20 min", a1.json, repo.dao.plan(3, "rulealarm")!!.json)
        repo.dao.putPlayer(PlayerEntity(3, "MY", "atk", "Atacante", 25, "ATA", "ATA", 94, null, false, false, now + 1))
        repo.dao.putPlayer(PlayerEntity(3, "MY", "atk", "Atacante", 25, "ATA", "ATA", 80, null, false, false, now + 2))
        repo.ruleAlarm(3, now + 22 * 60_000L)
        assertNull("sem violação, limpa", repo.dao.plan(3, "rulealarm"))
    }

    // o alarme da regra só sai ao ler o TREINO do slot (Plantel/Pré-jogo/Central não disparam)
    @Test fun ruleAlarmOnlyOnTrainingScreen() = run {
        setupS3()
        field(3, K.COMPETITION, "Liga Teste")
        SlotRules.save(repo, 3, "Proibido ultrapassar over de treino 95", now)
        repo.dao.putPlayer(PlayerEntity(3, "MY", "atk", "Atacante", 25, "ATA", "ATA", 94, null, true, false, now))
        repo.apply(3, Extraction(ScreenType.SQUAD, ownerTeam = "Red Bull Bragantino"), "ocr", now)
        repo.apply(3, Extraction(ScreenType.PREGAME), "ocr", now)
        assertNull("fora do Treino não alarma", repo.dao.plan(3, "rulealarm"))
        repo.apply(3, Extraction(ScreenType.TRAINING), "ocr", now + 1000L)
        assertNotNull("no Treino alarma", repo.dao.plan(3, "rulealarm"))
    }
}

package com.osmaicoach.collector

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Integração com Room REAL em memória (Robolectric, banco descartável, dados fictícios): abrir o slot (`relinkResults`), importar diagnóstico antigo
 * (`DiagRestore.preview/restore`), migração de relatório legado e Jogo decisivo. Cada T* cita a matriz de aceite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round34IntegrationTest {
    private lateinit var ctx: Context
    private lateinit var db: CoachDb
    private lateinit var repo: Repo
    private val S = 4
    private val T0 = 1_000_000L

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, CoachDb::class.java).allowMainThreadQueries().build()
        CoachDb.setForTest(db)
        repo = Repo(ctx)
    }
    @After fun tearDown() { CoachDb.setForTest(null); db.close() }

    private fun run(b: suspend () -> Unit) = runBlocking { b() }

    // ---------------------------------------------------------------- fixtures
    private suspend fun field(slot: Int, k: String, v: String, at: Long = System.currentTimeMillis()) = repo.dao.putField(FieldEntity(slot, k, v, 0.9, at, "tela"))
    private suspend fun base(slot: Int = S, edition: String = "e1", compType: String = "Liga") {
        field(slot, K.TEAM, "Meu Time"); field(slot, K.COMPETITION, "Liga Teste"); field(slot, K.ROUND_TOTAL, "38"); field(slot, K.COMP_TYPE, compType)
        repo.dao.putPlan(PlanEntity(slot, "edition", JSONObject().put("id", edition).toString(), T0))
    }
    private suspend fun cal(slot: Int, key: String, label: String, opp: String, mine: Int?, theirs: Int?, at: Long = T0) =
        repo.dao.putMatch(MatchEntity(slot, key, label, 5, null, null, true, mine, theirs, if (mine == null) null else if (mine > theirs!!) "V" else if (mine == theirs) "E" else "D", opp, null, at))
    private fun report(sh: Int, sa: Int, mtype: String?, eid: String?, obsAt: Long?, opp: String = "Rival Comum", stage: String? = null) = JSONObject()
        .put("round", 5).put("homeTeam", "Meu Time").put("awayTeam", opp).put("mineHome", true).put("sh", sh).put("sa", sa)
        .put("stats", JSONObject().put("golos", JSONArray().put(sh.toString()).put(sa.toString())))
        .also { j -> mtype?.let { j.put("mtype", it) }; eid?.let { j.put("eid", it) }; obsAt?.let { j.put("obsAt", it) }; stage?.let { j.put("stage", it) } }
    private suspend fun putPlan(slot: Int, kind: String, j: JSONObject, at: Long = T0) = repo.dao.putPlan(PlanEntity(slot, kind, j.toString(), at))
    private fun tlog(mtype: String?, opp: String = "Rival Comum", pressure: Int = 60) = JSONObject().put("round", 5).put("rival", opp)
        .put("formation", "4-3-3 A").put("playStyle", "Jogo de passe").put("pressure", pressure).put("result", JSONObject.NULL)
        .also { j -> mtype?.let { j.put("mtype", it) } }
    private suspend fun json(slot: Int, kind: String) = repo.dao.plan(slot, kind)?.json?.let { JSONObject(it) }
    private suspend fun snapshot(slot: Int): String =
        repo.dao.plansOf(slot).sortedBy { it.kind }.joinToString("\n") { it.kind + "=" + it.json } + "\n" +
            repo.dao.matchesOf(slot).sortedBy { it.mkey }.joinToString("\n") { "${it.mkey}:${it.scoreMine}-${it.scoreOpp}:${it.result}:${it.updatedAt}" }

    private suspend fun ligaCopaSameRival(openAs: String, ligaPressureRead: Boolean) {
        base(compType = openAs)
        cal(S, "L5", "Jornada 5", "Rival Comum", null, null)
        cal(S, "C5", "Copa • Oitavos de final", "Rival Comum", null, null)
        putPlan(S, "mr_R5", report(2, 0, "Liga", "e1", 5000L))
        putPlan(S, "mr_R5_copa", report(0, 3, "Copa", "e1", 6000L, stage = "Oitavos-de-final"))
        putPlan(S, "tlog_R5", tlog("Liga", pressure = 60))
        putPlan(S, MatchIdentity.displacedKind("Copa", 5), tlog("Copa", pressure = 90))
        // o que foi LIDO em cada jogo (registro por partida): Copa leu pressão 90; Liga só a formação (pressão não lida) — se ligar, não pode usar o 90 da Copa
        val liga = PlayedTactic.matchId(S, "Liga Teste", "38", 5, "Rival Comum")
        val copa = PlayedTactic.matchId(S, "Liga Teste#copa", "38", 5, "Rival Comum")
        putPlan(S, PlayedTactic.kind(copa), PlayedTactic.merge(null, copa, 5, "Rival Comum", mapOf("formation" to "4-3-3 A", "pressure" to "90"), "tela", T0))
        putPlan(S, PlayedTactic.kind(liga), PlayedTactic.merge(null, liga, 5, "Rival Comum",
            if (ligaPressureRead) mapOf("formation" to "4-3-3 A", "pressure" to "60") else mapOf("formation" to "4-3-3 A"), "tela", T0))
    }

    // ---------------------------------------------------------------- T1
    @Test fun t1_mesmoRivalLigaECopa_nasDuasOrdens_reabrindoDuasVezes() = run {
        for (order in listOf("Liga", "Copa")) {
            tearDown(); setUp()
            ligaCopaSameRival(order, ligaPressureRead = false)
            repo.relinkResults(S)
            val a = snapshot(S)
            field(S, K.COMP_TYPE, if (order == "Liga") "Copa" else "Liga")   // alterna o tipo da última tela
            repo.relinkResults(S); repo.relinkResults(S)
            assertEquals("reabrir não pode mudar nada ($order)", a, snapshot(S))
            val ms = repo.dao.matchesOf(S).associateBy { it.mkey }
            assertEquals("2-0", "${ms["L5"]!!.scoreMine}-${ms["L5"]!!.scoreOpp}")
            assertEquals("0-3", "${ms["C5"]!!.scoreMine}-${ms["C5"]!!.scoreOpp}")
            val lt = json(S, "tlog_R5")!!; val ct = json(S, MatchIdentity.displacedKind("Copa", 5))!!
            assertEquals("V", lt.optString("result")); assertEquals(2, lt.optInt("scoreMine"))
            assertEquals("D", ct.optString("result")); assertEquals(3, ct.optInt("scoreOpp"))
            // pressão da Liga NÃO foi lida: o 90 da Copa não pode aparecer como "usado" na Liga
            assertTrue("Liga: pressão fica sem leitura", lt.optJSONArray("usageUnknown")!!.toString().contains("pressure"))
            assertFalse(lt.toString().contains("\"genPressure\""))
            assertEquals(60, lt.optInt("pressure"))
            // relatórios de cada tipo intactos
            assertEquals(2, json(S, "mr_R5")!!.optInt("sh")); assertEquals(0, json(S, "mr_R5_copa")!!.optInt("sh"))
        }
    }

    @Test fun t1_pressaoDaLigaLidaValeNaLiga_naoNaCopa() = run {
        ligaCopaSameRival("Copa", ligaPressureRead = true)   // contexto aberto = Copa
        repo.relinkResults(S)
        val lt = json(S, "tlog_R5")!!
        val unk = lt.optJSONArray("usageUnknown")!!.toString()
        assertFalse("Liga leu a própria pressão (60): não fica sem leitura", unk.contains("pressure"))
        assertTrue(lt.optString("usage") != "alterou")        // 60 lido = sugerido 60; os outros campos seguem sem leitura
        assertEquals(60, lt.optInt("pressure"))
        val ct = json(S, MatchIdentity.displacedKind("Copa", 5))!!
        assertEquals(90, PlayedTactic.cell(PlayedTactic.forLogBlocking(repo, S, 5, "Rival Comum", "Copa"), "pressure")!!.optString("v").toInt())
        assertTrue(ct.optInt("pressure") == 90 || ct.optString("usage").isNotBlank())
    }

    // ---------------------------------------------------------------- T2
    private fun diag(at: Long, report: JSONObject?, calScore: String?, extra: JSONArray? = null): JSONObject {
        val plans = JSONObject(); report?.let { plans.put("mr_R5", it) }
        val ms = JSONArray()
        calScore?.let { ms.put(JSONObject().put("key", "L5").put("label", "Jornada 5").put("round", 5).put("home", true).put("score", it).put("result", "D").put("opp", "Rival Comum").put("at", at)) }
        extra?.let { for (i in 0 until it.length()) ms.put(it.get(i)) }
        return JSONObject().put("at", at).put("slots", JSONArray().put(JSONObject().put("slot", S).put("fields", JSONObject()).put("players", JSONArray()).put("matches", ms).put("plans", plans)))
    }
    private suspend fun t2Case(label: String, rep: JSONObject, withOldCalendar: Boolean, historyOnly: Boolean = false) {
        tearDown(); setUp()
        base(); cal(S, "L5", "Jornada 5", "Rival Comum", 2, 0, at = T0 + 5000)   // 2x0 confirmado (mais novo)
        putPlan(S, "tlog_R5", tlog("Liga"))                                       // tática atual, sem resultado
        val d = diag(T0, rep, if (withOldCalendar) "0-3" else null)
        val before = snapshot(S)
        val pv = DiagRestore.preview(ctx, d, setOf(S)).single()
        val msg = DiagRestore.restore(ctx, d, setOf(S))
        assertTrue(label + ": " + msg, msg.startsWith("Restaurado"))
        repo.relinkResults(S); repo.relinkResults(S)
        val afterOnce = snapshot(S)
        DiagRestore.restore(ctx, d, setOf(S)); repo.relinkResults(S)          // importar de novo
        assertEquals("$label: importar+reabrir de novo não muda nada", afterOnce, snapshot(S))
        val l5 = repo.dao.match(S, "L5")!!
        assertEquals("$label: 2x0 permanece", "2-0", "${l5.scoreMine}-${l5.scoreOpp}")
        val t = json(S, "tlog_R5")!!
        assertTrue("$label: tática não aprende a derrota antiga", t.isNull("result"))
        if (historyOnly) { assertTrue("$label: prévia = só histórico", pv.historyOnly); return }   // 79ª rodada: edição diferente/desconhecida nunca ativa nada
        assertTrue("$label: prévia diz o que NÃO troca (calendário)", !withOldCalendar || pv.keptNewer >= 1)
        // a prévia contou exatamente os planos que entraram
        val newPlans = repo.dao.plansOf(S).map { it.kind }.toSet() - before.lines().map { it.substringBefore("=") }.toSet()
        assertEquals("$label: prévia = gravado (planos novos + legado)", pv.plans + pv.legacy, newPlans.count { it == "mr_R5" || it == "legacy_mr_R5" })
    }
    @Test fun t2_arquivoAntigo_mesmaEdicao() = run { t2Case("mesma edição", report(0, 3, "Liga", "e1", T0 - 100), withOldCalendar = false) }
    @Test fun t2_arquivoAntigo_mesmaEdicao_comCalendarioAntigo() = run { t2Case("mesma edição + calendário 0x3", report(0, 3, "Liga", "e1", T0 - 100), withOldCalendar = true) }
    @Test fun t2_arquivoAntigo_outraEdicao_vaiParaHistorico() = run {
        t2Case("outra edição", report(0, 3, "Liga", "e0", T0 - 100), withOldCalendar = true, historyOnly = true)
        assertNull("relatório de outra edição não ocupa a chave ativa", repo.dao.plan(S, "mr_R5"))
        assertTrue("fica guardado só como histórico", repo.dao.plansOf(S).any { it.kind.startsWith("legacy_diag_") })
    }
    @Test fun t2_arquivoAntigo_semEdicaoNemHora_naoPresumeMaisNovo() = run { t2Case("sem edição", report(0, 3, null, null, null), withOldCalendar = false, historyOnly = true) }

    @Test fun t2_backupValidoParaPartidaAusenteComplementaSemApagar() = run {
        base(); cal(S, "L5", "Jornada 5", "Rival Comum", 2, 0, at = T0 + 5000)
        val l6 = JSONObject().put("key", "L6").put("label", "Jornada 6").put("round", 6).put("home", false).put("score", "1-1").put("result", "E").put("opp", "Outro").put("at", T0)
        val d = diag(T0, null, "0-3", JSONArray().put(l6))
        // 79ª rodada: diagnóstico SEM edição conhecida nunca ativa jogo no calendário (só histórico)
        DiagRestore.restore(ctx, d, setOf(S)); repo.relinkResults(S)
        assertEquals("2-0", repo.dao.match(S, "L5")!!.let { "${it.scoreMine}-${it.scoreOpp}" })
        assertNull(repo.dao.match(S, "L6"))
        // com a MESMA edição provada, a partida ausente é complementada sem apagar nada
        d.getJSONArray("slots").getJSONObject(0).getJSONObject("plans").put("edition", JSONObject().put("id", "e1").toString())
        DiagRestore.restore(ctx, d, setOf(S)); repo.relinkResults(S)
        assertEquals("2-0", repo.dao.match(S, "L5")!!.let { "${it.scoreMine}-${it.scoreOpp}" })
        assertEquals("1-1", repo.dao.match(S, "L6")!!.let { "${it.scoreMine}-${it.scoreOpp}" })
    }

    // ---------------------------------------------------------------- T3
    @Test fun t3_relatorioLegadoDeCopaEmMrR5_naoMisturaComLigaNova() = run {
        base(); cal(S, "L5", "Jornada 5", "Rival Liga", null, null)
        putPlan(S, "mr_R5", report(3, 0, "Copa", "e1", 1L, opp = "Rival Copa"))     // legado: Copa na chave simples
        assertNull("consulta de Liga não devolve o de Copa", ReportKey.find(repo.dao, S, 5, false))
        assertNotNull(ReportKey.find(repo.dao, S, 5, true))
        repo.registerManualResult(S, 5, 2, 0, true, null, null, null, null, null, null, null)   // grava a Liga
        repo.registerManualResult(S, 5, 2, 0, true, null, null, null, null, null, null, null)   // de novo (idempotente)
        assertEquals(2, json(S, "mr_R5")!!.optInt("sh")); assertEquals("Liga", json(S, "mr_R5")!!.optString("mtype").ifBlank { "Liga" })
        val c = json(S, "mr_R5_copa")!!
        assertEquals("Copa preservada", 3, c.optInt("sh")); assertEquals("Rival Copa", c.optString("awayTeam"))
        assertEquals("Liga não herdou campos da Copa", "Meu Time", json(S, "mr_R5")!!.optString("homeTeam"))
        assertNotEquals("Rival Copa", json(S, "mr_R5")!!.optString("awayTeam"))
    }
    @Test fun t3_doisSlotsIguaisEDuasEdicoes_naoSeMisturam() = run {
        for (slot in listOf(1, 2)) { base(slot, edition = "e$slot"); cal(slot, "L5", "Jornada 5", "Rival Comum", null, null)
            putPlan(slot, "mr_R5", report(slot, 0, "Liga", "e$slot", 5000L)); putPlan(slot, "tlog_R5", tlog("Liga")) }
        repo.relinkResults(1); repo.relinkResults(2)
        assertEquals("1-0", repo.dao.match(1, "L5")!!.let { "${it.scoreMine}-${it.scoreOpp}" })
        assertEquals("2-0", repo.dao.match(2, "L5")!!.let { "${it.scoreMine}-${it.scoreOpp}" })
        // relatório com edição diferente da atual do slot nunca liga
        putPlan(1, "mr_R5", report(9, 9, "Liga", "e0", 99999L)); repo.dao.putMatch(repo.dao.match(1, "L5")!!.copy(scoreMine = null, scoreOpp = null, result = null))
        repo.relinkResults(1)
        assertNull(repo.dao.match(1, "L5")!!.scoreMine)
    }

    // ---------------------------------------------------------------- T4 (atomicidade)
    @Test fun t4_falhaNoMeioDeUmaTransacaoNaoDeixaMetadeGravado() = run {
        base(); val before = snapshot(S)
        runCatching { repo.tx { repo.dao.putPlan(PlanEntity(S, "meio", "{}", T0)); error("falha simulada") } }
        assertEquals(before, snapshot(S))
    }

    // ---------------------------------------------------------------- T5 (Jogo decisivo no Room)
    private suspend fun decisiveSetup(): Decisive.Result {
        val now = System.currentTimeMillis()
        base()
        field(S, K.RIVAL_TEAM, "Rival A", now); field(S, K.ROUND, "5", now); field(S, K.MATCH_AT, (now + 3_600_000L).toString(), now); field(S, K.REFEREE, "Azul", now)
        val plan = JSONObject().put("rival", "Rival A").put("matchAt", now + 3_600_000L).put("formation", "4-3-3 A").put("playStyle", "Jogo de passe")
            .put("pressure", 60).put("mentality", 50).put("tempo", 50).put("marking", "Normal").put("tackle", "Normal")
        putPlan(S, "tactic", plan, now)
        val f = repo.fieldMap(S)
        return Decisive.Result(Decisive.Kind.AJUSTE, "Ajuste", listOf(Decisive.Change("Pressão", "60", "65", "teste")), slot = S, rival = "Rival A",
            mid = PlayedTactic.matchId(S, f), stamp = Decisive.stamp(plan), referee = Director.refereeNow(f), ctx = Decisive.readCtx(repo, S, f))
    }
    @Test fun t5_propostaValidaGravaSoOPlanoDoCoach_eNaoMarcaJogada() = run {
        val r = decisiveSetup()
        val msg = Decisive.applyToPlan(ctx, r)
        assertTrue(msg, msg.startsWith("✅"))
        val p = json(S, "tactic")!!
        assertEquals(65, p.optInt("pressure"))
        assertTrue(repo.dao.plansOf(S).none { it.kind.startsWith("played_") })     // não vira "jogada" sem leitura do OSM
        assertTrue(Decisive.applyToPlan(ctx, r).contains("Nada foi gravado"))        // segundo toque não duplica (plano já mudou)
        assertEquals(65, json(S, "tactic")!!.optInt("pressure"))
    }
    @Test fun t5_horarioOuRivalOuArbitroOuTaticaBaseMudaram_recusa() = run {
        for (case in listOf("horario", "rival", "arbitro", "tatica")) {
            tearDown(); setUp()
            val r = decisiveSetup()
            val now = System.currentTimeMillis()
            when (case) {
                "horario" -> field(S, K.MATCH_AT, (now + 7_200_000L).toString(), now)          // +1 h só no horário lido
                "rival" -> field(S, K.RIVAL_TEAM, "Rival B", now)
                "arbitro" -> field(S, K.REFEREE, "Vermelho", now)
                "tatica" -> putPlan(S, "tactic", json(S, "tactic")!!.put("pressure", 55), now)
            }
            val before = json(S, "tactic")!!.toString()
            val msg = Decisive.applyToPlan(ctx, r)
            assertTrue("$case: $msg", msg.contains("Nada foi gravado") || msg.contains("Peça de novo"))
            assertEquals("$case: nada gravado", before, json(S, "tactic")!!.toString())
        }
    }
}

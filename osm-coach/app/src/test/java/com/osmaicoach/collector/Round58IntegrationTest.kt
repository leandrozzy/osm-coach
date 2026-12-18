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

/** 18/12 (108ª rodada): o advogado disse "não posso apresentar recurso" e o app continuava mandando ir lá. Room real em memória. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class Round58IntegrationTest {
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

    private suspend fun setup(round: String = "30") {
        repo.dao.putField(FieldEntity(3, K.TEAM, "Red Bull Bragantino", 0.9, now, "ocr"))
        repo.dao.putField(FieldEntity(3, K.ROUND, round, 0.9, now, "ocr"))
        repo.dao.putField(FieldEntity(3, K.SLOT_STATE, "ativo", 0.9, now, "ocr"))
        repo.dao.putPlayer(PlayerEntity(3, "MY", "gustavomarques", "Gustavo Marques", 25, "DO", "DEF", 81, "6M", false, false, now))
        repo.dao.putPlan(PlanEntity(3, "reds", JSONObject().put("gustavomarques", true).toString(), now))
    }
    private fun lawyer(text: String) = Extraction(ScreenType.LAWYER, extra = Screens.roster(Fx.ocr(Fx.line(text, 0.4f, 0.49f, 0.7f), Fx.line("Advogado", 0.95f, 0.9f))))

    @Test fun lioCasoDeComOcrColadoTambemLeONome() {
        val j = Screens.roster(Fx.ocr(Fx.line("Lio caso de Marques. Infelizmente não posso apresentar recurso!", 0.4f, 0.49f, 0.7f)))
        assertTrue(j.optBoolean("noAppeal")); assertEquals("Marques", j.optString("noAppealName"))
    }

    // nome curto do advogado ("Marques") × nome inteiro do elenco: o jogador é achado e fica sem dica
    @Test fun nomeCurtoDoAdvogadoAchaOJogadorDoElenco() = run {
        setup()
        repo.apply(3, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now)
        assertTrue(repo.noAppealKeys(3).contains("gustavomarques"))
        assertTrue(repo.noAppealActive(3, now))
    }

    // nome que não casa com ninguém NÃO vale para ninguém (antes valia para todos os suspensos)
    @Test fun nomeNaoReconhecidoNaoValeParaNinguem() = run {
        setup()
        repo.apply(3, lawyer("Li o caso de Xyzzy. Infelizmente não posso apresentar recurso!"), "ocr", now)
        assertTrue(repo.noAppealKeys(3).isEmpty())
    }

    // Marques + outro suspenso: só Marques deixa de receber a sugestão
    @Test fun soMarquesFicaSemSugestaoOOutroContinua() = run {
        setup()
        repo.dao.putPlayer(PlayerEntity(3, "MY", "joaosilva", "João Silva", 24, "ME", "MEI", 78, "5M", false, false, now))
        repo.dao.putPlan(PlanEntity(3, "reds", JSONObject().put("gustavomarques", true).put("joaosilva", true).toString(), now))
        repo.apply(3, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now)
        val keys = repo.noAppealKeys(3)
        assertEquals(setOf("gustavomarques"), keys)
        val forLawyer = repo.redsOf(3) - keys
        assertEquals(setOf("joaosilva"), forLawyer)
    }

    // sobrenome ambíguo (2 Marques no elenco): nada é gravado
    @Test fun sobrenomeAmbiguoNaoGrava() = run {
        setup()
        repo.dao.putPlayer(PlayerEntity(3, "MY", "pedromarques", "Pedro Marques", 27, "ME", "MEI", 77, "5M", false, false, now))
        repo.apply(3, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now)
        assertTrue(repo.noAppealKeys(3).isEmpty())
    }

    // tela atribuída a outro slot (sem esse jogador no elenco) não grava nada; o S3 fica intacto
    @Test fun slotSemOJogadorNaoGravaENaoMexeNoS3() = run {
        setup()
        repo.dao.putField(FieldEntity(1, K.TEAM, "Outro Clube", 0.9, now, "ocr"))
        repo.apply(1, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now)
        assertTrue(repo.noAppealKeys(1).isEmpty())
        assertTrue(repo.noAppealKeys(3).isEmpty())
    }

    // nova suspensão: o jogador saiu da lista de suspensos (cumpriu) e depois de 3 h o aviso antigo some
    @Test fun novaSuspensaoVoltaASugerir() = run {
        setup()
        repo.apply(3, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now - 4 * 3_600_000L)
        repo.dao.putPlan(PlanEntity(3, "reds", "{}", now))
        assertTrue(repo.noAppealKeys(3).isEmpty())
        repo.dao.putPlan(PlanEntity(3, "reds", JSONObject().put("gustavomarques", true).toString(), now))
        assertEquals(setOf("gustavomarques"), repo.redsOf(3) - repo.noAppealKeys(3))
    }

    // o aviso vale até um jogo ser disputado depois dele; sem jogo novo continua valendo mesmo se a rodada não foi lida
    @Test fun avisoValeAteOProximoJogo() = run {
        setup()
        repo.apply(3, lawyer("Li o caso de Marques. Infelizmente não posso apresentar recurso!"), "ocr", now)
        repo.dao.putField(FieldEntity(3, K.ROUND, "31", 0.9, now, "ocr"))   // rodada mudou, mas nenhum jogo novo lido
        assertTrue(repo.noAppealActive(3, now + 60_000L))
    }
}

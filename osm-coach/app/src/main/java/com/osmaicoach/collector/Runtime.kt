package com.osmaicoach.collector

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object AppScope {
    // Sem handler, uma exceção não tratada num launch derruba o processo inteiro.
    private val onError = CoroutineExceptionHandler { _, e ->
        Diag.lastError = "Tarefa em segundo plano: " + (e.message ?: e.javaClass.simpleName)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + onError)
}

/** O app está na tela (o botão flutuante "Encerrar" some quando o próprio app está aberto). */
object AppVisible {
    @Volatile var resumed = false
}

/** Contadores e estado para a tela de diagnóstico. */
object Diag {
    @Volatile var serviceConnected = false
    @Volatile var lastOsmEventAt = 0L
    @Volatile var lastShotAt = 0L
    /** Leitura de lista em andamento (só por CONTEÚDO: 1 lendo, 2 chegou ao fim, 3 saiu da tela sem terminar); a bolha mostra "Lendo…" / "Capturado" / "Incompleto". */
    @Volatile var readState = 0
    @Volatile var readType = ""
    @Volatile var readAt = 0L
    /** Texto próprio da bolha para leituras que não são lista (Resultados, Classificação): diz o que foi lido ou por que não deu. */
    @Volatile var readMsg: String? = null
    /** Carrossel de clubes do Calendário (rolagem lateral): mensagem própria, não some quando a lista do Calendário termina. */
    @Volatile var carouselMsg: String? = null
    @Volatile var carouselAt = 0L
    @Volatile var carouselDone = false
    fun setCarousel(done: Boolean, msg: String) { carouselMsg = msg; carouselAt = System.currentTimeMillis(); carouselDone = done; Overlay.remember(msg); log("Bolha: $msg") }
    fun setRead(state: Int, type: String) { readState = state; readType = type; readAt = System.currentTimeMillis(); readMsg = null }
    fun setReadMsg(state: Int, type: String, msg: String) { setRead(state, type); readMsg = msg; Overlay.remember(msg); log("Bolha: $msg") }
    /** Botão "✅ Terminei" da bolha: o usuário diz que a leitura da tela atual (lista rolada) chegou ao fim. */
    @Volatile var finishReq = 0L
    @Volatile var currentType = "—"
    @Volatile var currentSlot = 0
    @Volatile var lastUpdateAt = 0L
    @Volatile var lastError: String? = null
        set(v) {
            field = v
            if (v != null) trace("ERRO: $v")
        }
    val valid = AtomicInteger()
    val discarded = AtomicInteger()
    val dedup = AtomicInteger()
    val ocr = AtomicInteger()
    val parsed = AtomicInteger()
    val extracted = AtomicInteger()
    val unassigned = AtomicInteger()
    val aiCalls = AtomicInteger()

    private val recent = ArrayList<String>()

    /** Registro em arquivo (sobrevive ao app fechar): é ele que vai inteiro no diagnóstico exportado. */
    @Volatile private var logFile: java.io.File? = null
    private const val LOG_MAX = 8L * 1024 * 1024

    fun init(ctx: Context) {
        if (logFile != null) return
        logFile = java.io.File(ctx.applicationContext.filesDir, "diag/trace.log").also { it.parentFile?.mkdirs() }
    }

    /** Arquivos do registro (o atual e o anterior), do mais antigo para o mais novo. */
    fun logFiles(): List<java.io.File> {
        val f = logFile ?: return emptyList()
        return listOf(java.io.File(f.parentFile, "trace.1.log"), f).filter { it.exists() }
    }

    /**
     * LOG AO VIVO (19/11): decisões e avisos em UMA linha cada (sem texto de OCR), em arquivo próprio que sobrevive ao app fechar e vai no JSON do
     * diagnóstico ("live"). Assim o diagnóstico mostra o que o app leu, decidiu e pediu ao longo do dia, sem gravar a tela.
     */
    private const val LIVE_MAX = 1_200_000L
    private var lastLive = ""
    @Synchronized
    fun live(msg: String) {
        val f = logFile ?: return
        if (msg == lastLive) return
        lastLive = msg
        try {
            val lf = java.io.File(f.parentFile, "live.log")
            if (lf.length() > LIVE_MAX) {
                val old = java.io.File(f.parentFile, "live.1.log"); old.delete(); lf.renameTo(old)
            }
            lf.appendText(SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + msg.take(600) + "\n")
        } catch (e: Exception) { }
    }

    /** Últimas linhas do log ao vivo (as mais antigas primeiro). */
    @Synchronized
    fun liveTail(max: Int): List<String> {
        val f = logFile ?: return emptyList()
        val out = ArrayList<String>()
        for (n in listOf("live.1.log", "live.log")) runCatching { java.io.File(f.parentFile, n).takeIf { it.exists() }?.readLines()?.let { out.addAll(it) } }
        return if (out.size > max) out.subList(out.size - max, out.size) else out
    }

    /** Linha "o que o app está pedindo agora" só quando a lista MUDA (a contagem regressiva não conta). */
    private var lastAsk = ""
    fun ask(sig: String, text: String) {
        if (sig == lastAsk) return
        lastAsk = sig
        live("PARA FAZER: $text")
    }

    private fun persist(line: String) {
        val f = logFile ?: return
        try {
            if (f.length() > LOG_MAX) {
                val old = java.io.File(f.parentFile, "trace.1.log")
                old.delete()
                f.renameTo(old)
            }
            f.appendText(SimpleDateFormat("dd/MM ", Locale.getDefault()).format(Date()) + line + "\n")
        } catch (e: Exception) {
            // registro é só diagnóstico: nunca derruba a leitura
        }
    }

    /** Últimos eventos do pipeline (mais novo primeiro), sem repetir a mesma mensagem em sequência. */
    @Synchronized
    fun log(msg: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + msg
        if (recent.isNotEmpty() && recent[0].substring(10) == msg) return
        recent.add(0, line)
        while (recent.size > 14) recent.removeAt(recent.size - 1)
        history.add(line)
        while (history.size > 400) history.removeAt(0)
        persist(line)
        if (!msg.startsWith("OCR ")) live(msg)
    }

    /** Histórico longo (para o diagnóstico exportado): eventos e o texto lido nas telas importantes. */
    private val history = ArrayList<String>()

    @Synchronized
    fun trace(msg: String) {
        val line = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + msg
        history.add(line)
        while (history.size > 400) history.removeAt(0)
        persist(line)
    }

    @Synchronized
    fun historyLines(): List<String> = ArrayList(history)

    @Synchronized
    fun recentEvents(): List<String> = ArrayList(recent)

    fun resetCounters() {
        valid.set(0); discarded.set(0); dedup.set(0); ocr.set(0)
        parsed.set(0); extracted.set(0); unassigned.set(0); aiCalls.set(0)
        // nova captura: o slot/tela da anterior não valem (antes a bolha mostrava dicas do S1 na tela de abertura do OSM)
        currentSlot = 0; currentType = "—"
    }
}

/** Progresso do processamento pós-captura (barra de progresso na tela Hoje). */
object ProcessState {
    @Volatile var running = false
    @Volatile var title = ""
    @Volatile var total = 0
    @Volatile var done = 0
    @Volatile var startedAt = 0L
    @Volatile var finishedAt = 0L
    @Volatile var summary = ""

    fun begin(title: String, total: Int) {
        running = true
        this.title = title
        this.total = total
        done = 0
        startedAt = System.currentTimeMillis()
        finishedAt = 0L
        summary = ""
    }

    fun label(t: String) { title = t }

    fun tick() { done++ }

    fun finish(summary: String) {
        this.summary = summary
        finishedAt = System.currentTimeMillis()
        running = false
    }
}

/** Tarefas de IA (tática/mercado) vivem fora da tela: continuam mesmo trocando de aba ou fechando o app. */
object GenState {
    data class Job(val kind: String, val slot: Int, val startedAt: Long, val finishedAt: Long, val ok: Boolean?, val error: String?)

    private val jobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    fun get(kind: String, slot: Int): Job? = jobs["$kind:$slot"]

    fun running(kind: String, slot: Int): Boolean = get(kind, slot).let { it != null && it.ok == null }

    /** Marca a tarefa como iniciada; false se já havia uma igual em andamento (dois toques rápidos). */
    fun begin(kind: String, slot: Int): Boolean {
        var started = false
        jobs.compute("$kind:$slot") { _, cur ->
            if (cur != null && cur.ok == null) cur
            else Job(kind, slot, System.currentTimeMillis(), 0L, null, null).also { started = true }
        }
        return started
    }

    /** Última tática gerada por slot (texto para a bolha/aba: "nova tática gerada", com ou sem IA). */
    data class Done(val at: Long, val text: String)
    private val done = java.util.concurrent.ConcurrentHashMap<Int, Done>()
    fun lastDone(slot: Int): Done? = done[slot]
    fun markDone(slot: Int, text: String) { done[slot] = Done(System.currentTimeMillis(), text) }

    fun finish(kind: String, slot: Int, ok: Boolean, error: String?) {
        val j = get(kind, slot) ?: return
        jobs["$kind:$slot"] = j.copy(finishedAt = System.currentTimeMillis(), ok = ok, error = error)
    }
}

fun startGeneration(ctx: Context, kind: String, slot: Int, force: Boolean = false) {
    val app = ctx.applicationContext
    if (!GenState.begin(kind, slot)) return
    if (kind == "tactic" || kind == "tactic_ai") MetaRefresh.refreshIfStale(app)
    EventsRefresh.ifStale(app)
    AppScope.scope.launch(Dispatchers.IO) {
        var aiFail: String? = null
        val r = try {
            when (kind) {
                "tactic" -> {
                    val gaps = if (force) emptyList() else Director.tacticGaps(Repo(app).fieldMap(slot), System.currentTimeMillis())
                    if (gaps.isNotEmpty()) Director.Outcome(false, null, "Antes de gerar, leia: " + gaps.joinToString("; ") { it.first } + ".") else {
                    // aprende com o último jogo (IA): a lição entra na nota das táticas deste jogo (até 45 s)
                    runCatching { Director.learnFromLastGames(app, Repo(app), slot) }
                    // Um toque: tática pela simulação e, se houver IA configurada, a IA revisa na sequência
                    // (Gemini, Groq… o que tiver cota); se a IA falhar, fica a da simulação.
                    val local = Director.generateTacticLocal(Repo(app), slot)
                    if (local.ok && AiClient.hasAnyKey(app)) {
                        AiStatus.set("Consultando a IA para revisar a tática…")
                        val ai = runCatching { Director.refineTactic(app, Repo(app), slot) }.onFailure { aiFail = "erro ao consultar a IA (${it.javaClass.simpleName})" }.getOrNull()
                        AiStatus.set("")
                        if (ai != null && !ai.ok) aiFail = ai.error ?: "a IA não respondeu"
                        if (ai != null && ai.ok) ai else local
                    } else local
                    }
                }
                "tactic_ai" -> Director.refineTactic(app, Repo(app), slot)
                else -> Director.marketNote(app, Repo(app), slot)
            }
        } catch (e: Exception) {
            Director.Outcome(false, null, e.message ?: e.javaClass.simpleName)
        }
        if (r.ok && (kind == "tactic" || kind == "tactic_ai")) runCatching {
            // geração à mão (bolha/aba) também "confere" as leituras de agora: sem isto o cartão ficava eternamente em "recalculando"
            val repo = Repo(app)
            val f = repo.fieldMap(slot)
            val old = repo.dao.plan(slot, "autogen")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            val now = System.currentTimeMillis()
            repo.dao.putPlan(PlanEntity(slot, "autogen", JSONObject().put("sig", TacticDecision.sigOf(f)).put("at", now)
                .apply { old?.optLong("chk", 0L)?.takeIf { it > 0L }?.let { put("chk", it) } }.toString(), now))
            // a IA fica em `ai` {used, by, problem} do plano (o "aiBy" é do registro do jogo, não do plano: antes o aviso dizia SEMPRE "a IA não foi usada")
            val ai = r.json?.let { runCatching { JSONObject(it).optJSONObject("ai") }.getOrNull() }
            val by = ai?.takeIf { it.optBoolean("used") }?.optString("by")?.takeIf { it.isNotBlank() } ?: if (ai?.optBoolean("used") == true) "IA" else null
            val why = when {
                by != null -> null
                !AiClient.hasAnyKey(app) -> "sem chave de IA configurada em Ajustes"
                aiFail != null -> aiFail
                ai?.optString("problem").orEmpty().isNotBlank() -> ai!!.optString("problem")
                else -> "a IA respondeu, mas nenhuma opção dela passou nas regras do OSM"
            }
            GenState.markDone(slot, if (by != null) "✅ Nova tática gerada e revisada pela IA ($by)." else "✅ Nova tática gerada pela simulação — IA não usada: ${why!!.take(140)}.")
        }
        GenState.finish(kind, slot, r.ok, r.error)
    }
}

fun startReadOne(ctx: Context, id: Long) {
    val app = ctx.applicationContext
    if (ProcessState.running) return
    AppScope.scope.launch(Dispatchers.IO) {
        try {
            Processor.readOne(app, id)
        } catch (e: Exception) {
            ProcessState.finish("Erro: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

fun startReadLatest(ctx: Context, slot: Int) {
    val app = ctx.applicationContext
    if (ProcessState.running) return
    AppScope.scope.launch(Dispatchers.IO) {
        try {
            Processor.readLatest(app, slot)
        } catch (e: Exception) {
            ProcessState.finish("Erro: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

object AiTest {
    @Volatile var running = false
    @Volatile var result = ""
}

fun startAiTest(ctx: Context) {
    val app = ctx.applicationContext
    if (AiTest.running) return
    AiTest.running = true
    AiTest.result = "Testando…"
    AppScope.scope.launch(Dispatchers.IO) {
        AiTest.result = try { AiClient.test(app) } catch (e: Exception) { "Erro: " + (e.message ?: "?") }
        AiTest.running = false
    }
}

/** Controle da sessão de captura (sobrevive à morte do processo: o estado fica em SharedPreferences + Room). */
object Control {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("collector_runtime", Context.MODE_PRIVATE)

    fun activeSession(ctx: Context): String? = prefs(ctx).getString("active_session", null)

    suspend fun start(ctx: Context): String {
        val dao = CoachDb.get(ctx).dao()
        val now = System.currentTimeMillis()
        val id = "S" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        dao.putSession(SessionEntity(id, now, null, "recording"))
        prefs(ctx).edit().putString("active_session", id).apply()
        Diag.resetCounters()
        Diag.lastError = null
        return id
    }

    /** Encerra a captura imediatamente e processa o que ficou pendente em segundo plano. */
    /** Ao encerrar a leitura: abre este app (o OSM continua aberto em segundo plano; fechar o OSM por gesto/Forçar parada não funcionou no aparelho e foi retirado). Ajuste "close_osm" = abrir o app (padrão ligado). */
    private fun openAppAfterEnd(ctx: Context) {
        if (Settings.get(ctx, "close_osm", "1") != "1") return
        val app = ctx.applicationContext
        try {
            app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (e: Exception) { Diag.log("Encerrar: não consegui abrir o app (${e.message})") }
    }

    suspend fun end(ctx: Context) {
        val id = activeSession(ctx) ?: return
        val dao = CoachDb.get(ctx).dao()
        prefs(ctx).edit().remove("active_session").apply()
        val s = dao.session(id)
        if (s != null) dao.putSession(s.copy(endedAt = System.currentTimeMillis(), state = "processing"))
        runCatching { FramePipeline.get(ctx.applicationContext).flushPending() }
        runCatching { openAppAfterEnd(ctx) }
        AppScope.scope.launch {
            try {
                Processor.run(ctx.applicationContext, id)
                try {
                    Notifier.reschedule(ctx.applicationContext)
                    Notifier.directorSummary(ctx.applicationContext)
                    // artes dos eventos novos (contratação, despedida, goleada, fim de temporada): aba Artes
                    runCatching { Arts.auto(ctx.applicationContext) }
                } catch (e: Exception) {
                    Diag.lastError = "Notificações: " + (e.message ?: e.javaClass.simpleName)
                }
            } catch (e: Exception) {
                Diag.lastError = "Processamento: " + (e.message ?: e.javaClass.simpleName)
                ProcessState.finish("Erro no processamento: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                val cur = dao.session(id)
                if (cur != null) dao.putSession(cur.copy(state = "done"))
            }
        }
    }
}

package com.osmaicoach.collector

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Envio automático dos DOIS diagnósticos (JSON completo e texto do motor) para um repositório PRIVADO do GitHub, sempre sobrescrevendo os mesmos 2 arquivos
 * (`diagnostico.json`, `diagnostico-motor.txt`). Opt-in em Ajustes; repositório e token (permissão só de Contents nesse repositório) ficam no aparelho (`settings`),
 * nunca no código. O token é mascarado no diagnóstico (chave termina em `_token`). Só envia se o conteúdo mudou desde o último envio. O histórico do git guarda as versões antigas.
 */
object DiagGit {
    const val ON = "diaggit_on"
    const val REPO = "diaggit_repo"          // dono/repositório
    const val TOKEN = "diaggit_token"
    private const val LAST = "diaggit_last"  // JSON {file: hash}
    const val STATUS = "diaggit_status"
    const val FILE_JSON = "diagnostico.json"
    const val FILE_TXT = "diagnostico-motor.txt"
    const val FILE_ZIP = "diagnostico.zip"
    private const val ZIP_IMAGES = 20L * 1024 * 1024   // a API do GitHub aceita arquivo grande, mas o envio pela rede do celular precisa ser leve

    fun enabled(ctx: Context) = Settings.get(ctx, ON, "0") == "1" && ready(ctx)
    fun ready(ctx: Context) = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(Settings.get(ctx, REPO, "")) && Settings.get(ctx, TOKEN, "").length >= 20

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    /** Ponto de troca só para teste (respostas simuladas); em produção é a chamada HTTP real. */
    internal var http: (String, String, String, String?) -> Pair<Int, String> = { m, u, t, b -> call(m, u, t, b) }

    private fun call(method: String, url: String, token: String, body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 20_000; c.readTimeout = 120_000
        c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28"); c.setRequestProperty("User-Agent", "osm-coach-app")
        if (body != null) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(bytes.size.toLong())   // envia Content-Length certo em vez de bufferizar às cegas
            c.outputStream.use { it.write(bytes) }
        }
        val code = c.responseCode
        val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        return Pair(code, txt)
    }

    /** Cria/atualiza UM arquivo (precisa do sha do existente para sobrescrever). Devolve null se ok ou o motivo. */
    private fun put(repo: String, token: String, path: String, data: ByteArray): String? {
        val base = "https://api.github.com/repos/$repo/contents/$path"
        var (gc, gb) = runCatching { http("GET", base, token, null) }.getOrElse { Pair(-1, it.javaClass.simpleName) }
        // arquivo >1 MB: a API recusa devolver o conteúdo, mas a listagem da pasta traz o sha dele
        if (gc == 403 && (gb.contains("too large", true) || gb.contains("1 MB", true))) {
            val dir = path.substringBeforeLast('/', "")
            val (dc, db) = runCatching { http("GET", "https://api.github.com/repos/$repo/contents" + (if (dir.isEmpty()) "" else "/$dir"), token, null) }.getOrElse { Pair(-1, "") }
            val sh = if (dc == 200) runCatching { val a = org.json.JSONArray(db); (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("path") == path }?.optString("sha") }.getOrNull() else null
            if (!sh.isNullOrBlank()) { gc = 200; gb = JSONObject().put("sha", sh).toString() }
        }
        if (gc == 401 || gc == 403) return "sem permissão (confira o token: precisa de Contents • Read and write neste repositório)"
        if (gc == 404 && gb.contains("Not Found") && !gb.contains("path")) { /* arquivo novo ou repositório inexistente: o PUT diz */ }
        val sha = if (gc == 200) runCatching { JSONObject(gb).optString("sha") }.getOrNull()?.takeIf { it.isNotBlank() } else null
        val body = JSONObject().put("message", "diagnóstico $path").put("content", android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)).also { if (sha != null) it.put("sha", sha) }
        val payload = body.toString()
        // 400 em HTML ("Bad request · GitHub") vem da borda/rede, não da API: uma nova tentativa já resolve quando foi só a conexão
        var pc = 0; var pb = ""
        for (attempt in 1..2) {
            val r = runCatching { http("PUT", base, token, payload) }.getOrElse { Pair(-1, it.javaClass.simpleName + ": " + (it.message ?: "")) }
            pc = r.first; pb = r.second
            if (pc in 200..201 || pc in listOf(401, 403, 404, 409, 422)) break
            if (attempt == 1) Thread.sleep(3000)
        }
        return when (pc) { 200, 201 -> null; 404 -> "repositório não encontrado (ou o token não enxerga ele)"; 401, 403 -> "sem permissão (token)"; 409, 422 -> "conflito ao gravar ($pc): tente de novo"
            -1 -> "sem conexão com o GitHub (${pb.take(80)}); ${data.size / 1024} KB"
            else -> "HTTP $pc (${data.size / 1024} KB) ${shortMsg(pb)}" }
    }

    /** Resposta de erro legível: mensagem do JSON da API, ou o título de uma página HTML (nunca o HTML cru). */
    internal fun shortMsg(b: String): String {
        runCatching { JSONObject(b).optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it.take(120) }
        Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)?.replace("&middot;", "·")?.trim()?.takeIf { it.isNotBlank() }?.let { return "\"$it\" (resposta da rede, não da API)" }
        return b.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim().take(120)
    }

    /**
     * O destino TEM de ser privado: consulta o repositório antes de qualquer envio (JSON, texto, ZIP; manual, forçado ou automático).
     * Devolve null se confirmado privado, ou o motivo do bloqueio (público, consulta falhou ou visibilidade não confirmada).
     */
    internal fun privateBlock(repo: String, token: String): String? {
        val (code, body) = runCatching { http("GET", "https://api.github.com/repos/$repo", token, null) }.getOrElse { return "Envio bloqueado: não consegui confirmar se $repo é privado (${it.javaClass.simpleName}). Nada foi enviado." }
        if (code != 200) return "Envio bloqueado: não consegui confirmar se $repo é privado (HTTP $code ${shortMsg(body)}). Nada foi enviado."
        val priv = runCatching { JSONObject(body).let { if (it.has("private")) it.optBoolean("private") else null } }.getOrNull()
        return when (priv) {
            true -> null
            false -> "Envio bloqueado: o repositório $repo é PÚBLICO. O diagnóstico traz dados do seu jogo; torne o repositório privado no GitHub (Settings → Danger zone) ou use outro. Nada foi enviado."
            else -> "Envio bloqueado: a resposta do GitHub não informa se $repo é privado. Nada foi enviado."
        }
    }

    /** Envia os dois arquivos. [force] ignora a checagem de "nada mudou". Devolve a mensagem de resultado (também guardada em STATUS). */
    suspend fun run(ctx: Context, force: Boolean = false): String {
        if (!ready(ctx)) return "Falta o repositório (dono/nome) e o token."
        val repo = Settings.get(ctx, REPO, ""); val token = Settings.get(ctx, TOKEN, "")
        privateBlock(repo, token)?.let { Settings.put(ctx, STATUS, it); runCatching { Diag.log("Diagnóstico no GitHub: $it") }; return it }
        val last = runCatching { JSONObject(Settings.get(ctx, LAST, "{}")) }.getOrDefault(JSONObject())
        val rootJson = DiagExport.buildJson(ctx)
        val txt = EngineReport.load(ctx).toByteArray(Charsets.UTF_8)
        val files = listOf(FILE_JSON to rootJson.toString().toByteArray(Charsets.UTF_8), FILE_TXT to txt)   // compacto: ~20% menor que com recuo
        val sent = ArrayList<String>(); val same = ArrayList<String>()
        for ((name, data) in files) {
            // o carimbo de hora do diagnóstico muda sempre: compara sem a 1ª chave "at"
            val h = sha(if (name == FILE_JSON) data.toString(Charsets.UTF_8).replaceFirst(Regex("\"at\"\\s*:\\s*\\d+"), "").toByteArray() else data)
            if (!force && last.optString(name) == h) { same.add(name); continue }
            val err = put(repo, token, name, data)
            if (err != null) return ("Não enviou $name: $err").also { Settings.put(ctx, STATUS, it) }
            last.put(name, h); sent.add(name)
        }
        // o .zip (JSON + texto do motor + registro + as telas mais recentes) vai sempre que algum dos dois mudou, ou no envio forçado
        if (sent.isNotEmpty() || force) {
            val zf = runCatching { DiagExport.buildZip(ctx, rootJson, "git", ZIP_IMAGES, mapOf("diagnostico-motor.txt" to txt), "diagnostico.zip") }.getOrNull()
            if (zf != null) {
                val err = put(repo, token, FILE_ZIP, zf.first.readBytes()); zf.first.delete()
                if (err != null) { Settings.put(ctx, LAST, last.toString()); return ("Enviou o JSON e o texto, mas não o zip: $err").also { Settings.put(ctx, STATUS, it) } }
                sent.add(FILE_ZIP)
            }
        }
        Settings.put(ctx, LAST, last.toString())
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date())
        val msg = if (sent.isEmpty()) "Nada mudou desde o último envio ($fmt)" else "Enviado $fmt: ${sent.joinToString()}"
        Settings.put(ctx, STATUS, msg); Diag.log("Diagnóstico no GitHub: $msg")
        return msg
    }

    fun schedule(ctx: Context) = runCatching {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!enabled(ctx)) { wm.cancelUniqueWork("diag_git"); return@runCatching }
        val req = PeriodicWorkRequestBuilder<DiagGitWork>(3, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork("diag_git", ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class DiagGitWork(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = runCatching {
        if (!DiagGit.enabled(applicationContext)) return Result.success()
        val m = DiagGit.run(applicationContext)
        if (m.startsWith("Não enviou") && (m.contains("HTTP 5") || m.contains("conflito"))) Result.retry() else Result.success()
    }.getOrElse { Result.retry() }
}

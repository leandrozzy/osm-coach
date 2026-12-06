package com.osmaicoach.collector

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Busca SEMANAL de dicas novas (suporte oficial do OSM, fórum oficial, Reddit; YouTube só título/canal de links achados). Descobre publicações
 * por pesquisa (rodízio de formação × estilo, priorizando lacunas contra humanos), sem depender da bolha, sem notificação e sem enviar nada
 * da conta/diagnóstico. Falha/offline/403/429/CAPTCHA: registra a fonte e mantém a última base válida (nunca contorna). Dica nova é ALTERNATIVA
 * para avaliar: nunca muda o plano já marcado nem vira preset. Agendador: `tick` (monitor em primeiro plano + abertura do app) com estado
 * persistente (`nextAt`): a semana pendente é recuperada ao abrir, sem duplicar; o Android pode adiar. Botão manual usa o mesmo fluxo.
 */
object TipsWeekly {
    const val KIND = "tipsweekly"
    const val WEEK_MS = 7L * 86_400_000L
    const val MAX_CALLS = 14
    const val QUERIES_PER_CYCLE = 3
    @Volatile var running = false

    class Found(val url: String, val source: String, val kind: String, val title: String?, val author: String?, val published: String?, val text: String)
    class Src(val id: String, val label: String, val tried: Long, val ok: Long?, val err: String?, val found: Int)
    class State(val lastTry: Long, val lastOk: Long?, val nextAt: Long, val fails: Int, val newLast: Int, val newTotal: Int, val cursor: Int, val review: Int, val verifiedAny: Boolean, val sources: List<Src>, val swept: Int = 0, val sweeps: Int = 0) {
        fun toJson() = JSONObject().put("lastTry", lastTry).put("lastOk", lastOk ?: JSONObject.NULL).put("nextAt", nextAt).put("fails", fails).put("newLast", newLast)
            .put("newTotal", newTotal).put("cursor", cursor).put("review", review).put("verifiedAny", verifiedAny).put("swept", swept).put("sweeps", sweeps)
            .put("sources", JSONArray(sources.map { JSONObject().put("id", it.id).put("label", it.label).put("tried", it.tried).put("ok", it.ok ?: JSONObject.NULL).put("err", it.err ?: JSONObject.NULL).put("found", it.found) }))
        companion object {
            val EMPTY = State(0L, null, 0L, 0, 0, 0, 0, 0, false, emptyList())
            fun fromJson(j: JSONObject?): State = if (j == null) EMPTY else State(j.optLong("lastTry"), if (j.isNull("lastOk")) null else j.optLong("lastOk"), j.optLong("nextAt"), j.optInt("fails"),
                j.optInt("newLast"), j.optInt("newTotal"), j.optInt("cursor"), j.optInt("review"), j.optBoolean("verifiedAny"),
                j.optJSONArray("sources")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Src(it.optString("id"), it.optString("label"), it.optLong("tried"), if (it.isNull("ok")) null else it.optLong("ok"), if (it.isNull("err")) null else it.optString("err"), it.optInt("found")) } } ?: emptyList(), j.optInt("swept"), j.optInt("sweeps"))
        }
    }

    // ------------------------------------------------------------------ agenda (pura, testável sem esperar 7 dias)
    /** Hora de buscar? `force` (botão) ignora a janela; senão só quando `nextAt` venceu (semana pendente recuperada UMA vez). */
    fun due(st: State, now: Long, force: Boolean): Boolean = force || now >= st.nextAt

    /** Próxima janela: sucesso = +7 dias; falha temporária = espera progressiva (6 h, 12 h, 24 h… até 3 dias). */
    fun nextAfter(now: Long, anyVerified: Boolean, fails: Int): Long =
        if (anyVerified) now + WEEK_MS else now + minOf(3L * 86_400_000L, 6L * 3_600_000L shl minOf(fails, 4).coerceAtLeast(0))

    // ------------------------------------------------------------------ consultas (rodízio do catálogo)
    fun catalog(): List<Pair<String, String>> = Formations.OSM.flatMap { f -> Osm.STYLES.map { s -> f to s } }

    /** Consultas deste ciclo: 1 das lacunas (se houver) + as próximas do rodízio. */
    fun queries(cursor: Int, priority: List<Pair<String, String>> = emptyList(), n: Int = QUERIES_PER_CYCLE): List<String> {
        val cat = catalog(); if (cat.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        priority.firstOrNull()?.let { out.add(it) }
        var i = 0
        while (out.size < n && i < cat.size) { val c = cat[(cursor + i) % cat.size]; if (c !in out) out.add(c); i++ }
        return out.map { (f, s) -> "$f $s" }
    }

    // ------------------------------------------------------------------ leitura das respostas (JSON público das fontes)
    private fun clean(html: String) = WebKnow.toText(html).replace(Regex("\\s+"), " ").trim()

    /** Help Center do suporte OSM (Zendesk): artigos com `html_url`, `title`, `body`, `updated_at`. Fonte OFICIAL. */
    fun parseZendesk(json: String): List<Found> {
        val a = runCatching { JSONObject(json).optJSONArray("results") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val url = o.optString("html_url").takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            Found(url.substringBefore("?"), "Suporte OSM", "oficial", o.optString("title").ifBlank { null }, null, o.optString("updated_at").ifBlank { o.optString("created_at") }.ifBlank { null }, clean(o.optString("body")))
        }
    }

    /** Reddit r/onlinesoccermanager (busca pública em JSON). Relato de jogador. */
    fun parseReddit(json: String): List<Found> {
        val a = runCatching { JSONObject(json).optJSONObject("data")?.optJSONArray("children") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optJSONObject("data") }.mapNotNull { d ->
            val link = d.optString("permalink").takeIf { it.startsWith("/r/") } ?: return@mapNotNull null
            val pub = d.optLong("created_utc", 0L).takeIf { it > 0 }?.let { java.time.Instant.ofEpochSecond(it).toString() }
            Found("https://www.reddit.com$link", "Reddit", "relato", d.optString("title").ifBlank { null }, d.optString("author").ifBlank { null }, pub, d.optString("title") + ". " + d.optString("selftext"))
        }
    }

    /** Fórum oficial (NodeBB `/api/search`). Relato de jogador. */
    fun parseForum(json: String): List<Found> {
        val a = runCatching { JSONObject(json).optJSONArray("posts") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val pid = o.optInt("pid", 0).takeIf { it > 0 } ?: return@mapNotNull null
            val pub = o.optLong("timestamp", 0L).takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).toString() }
            Found("https://forum.onlinesoccermanager.com/post/$pid", "Fórum OSM", "relato", o.optJSONObject("topic")?.optString("title")?.ifBlank { null }, o.optJSONObject("user")?.optString("username")?.ifBlank { null }, pub, clean(o.optString("content")))
        }
    }

    /** Links do YouTube citados nas fontes (só título/canal por oEmbed; conteúdo do vídeo NÃO é lido). */
    fun youtubeLinks(text: String): List<String> =
        Regex("(?:youtube\\.com/watch\\?v=|youtu\\.be/)([\\w-]{6,})").findAll(text).map { "https://www.youtube.com/watch?v=" + it.groupValues[1] }.distinct().toList()

    /** CAPTCHA/login/limite: respeita e registra (nunca contorna). */
    fun blocked(code: Int, body: String?): String? = when {
        code <= 0 -> "sem rede"
        code == 403 -> "acesso negado (HTTP 403); não contornado"
        code == 401 -> "pede login (HTTP 401); não contornado"
        code == 429 -> "limite de acesso (HTTP 429); tentarei depois"
        code !in 200..299 -> "indisponível (HTTP $code)"
        body != null && Regex("captcha|verify you are human|/login\\?", RegexOption.IGNORE_CASE).containsMatchIn(body.take(4000)) -> "pede CAPTCHA/login; não contornado"
        else -> null
    }

    // ------------------------------------------------------------------ processamento puro
    class Outcome(val tips: List<Tips.Tip>, val newCount: Int, val copies: Int, val reviewMarked: Int)

    private fun norm(s: String) = Txt.key(s).take(160)

    /** Achados → dicas: formação/estilo só na MESMA frase (Tips.extract); vídeo só título; duplicata por URL e por conteúdo copiado conta UMA vez. */
    fun toTips(found: List<Found>, now: Long): List<Tips.Tip> {
        val out = ArrayList<Tips.Tip>()
        for (f in found.sortedBy { if (it.kind == "oficial") 0 else 1 }) {
            if (f.kind == "titulo") { out.add(Tips.Tip(f.url, f.source, f.title, f.author, f.published, now, null, null, null, null, "Só título e canal foram acessados; o conteúdo do vídeo NÃO foi visto", "titulo")); continue }
            for ((form, style, ex) in Tips.extract(f.text)) out.add(Tips.Tip(f.url, f.source, f.title, f.author, f.published, now, form, style, null, ex,
                if (style != null) "A fonte cita $form com $style; é candidato, sem prova de resultado" else "A fonte cita a formação $form; estilo não indicado na mesma frase", f.kind))
        }
        return out
    }

    /**
     * Junta o que foi achado à base: duplicata (mesma URL+trecho, ou trecho copiado em outra URL) vale uma; nada some quando a fonte falha
     * (só entram os achados). Mudança OFICIAL (trecho novo/alterado de fonte oficial) marca para REVISÃO as dicas de comunidade da mesma formação.
     */
    fun process(old: List<Tips.Tip>, found: List<Tips.Tip>): Outcome {
        fun key(t: Tips.Tip) = t.url + "|" + (t.formation ?: "") + "|" + (t.playStyle ?: "") + "|" + norm(t.excerpt ?: "").take(40)
        val have = old.map { key(it) }.toSet()
        val seenText = HashSet<String>(old.mapNotNull { it.excerpt?.let { e -> norm(e) } })
        val accepted = ArrayList<Tips.Tip>(); var copies = 0
        for (t in found) {
            val k = key(t)
            if (k in have) { accepted.add(t); continue }   // já conhecida: renova a conferência
            val ex = t.excerpt?.let { norm(it) }
            if (ex != null && ex in seenText) { copies++; continue }   // texto copiado de outra fonte: não conta em dobro
            if (ex != null) seenText.add(ex)
            accepted.add(t)
        }
        val byUrl = accepted.groupBy { it.url }
        val merged = Tips.merge(old, byUrl)
        val newCount = accepted.count { key(it) !in have }
        // mudança oficial: trecho oficial novo → revisão das dicas de comunidade da mesma formação
        val officialNew = accepted.filter { it.kind == "oficial" && key(it) !in have }
        var marked = 0
        val final = merged.map { t ->
            if (t.kind != "oficial" && !t.review && officialNew.any { o -> o.formation != null && o.formation == t.formation }) { marked++; Tips.Tip(t.url, t.source, t.title, t.author, t.publishedAt, t.verifiedAt, t.formation, t.playStyle, t.context, t.excerpt, t.demonstrates, t.kind, true) } else t
        }
        return Outcome(final, newCount, copies, marked)
    }

    // ------------------------------------------------------------------ execução
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    class Result(val message: String, val ran: Boolean, val partial: Boolean = false)

    /** Roda uma busca (agenda ou botão: mesma fila, nunca duas em paralelo). `fetch` injetável para teste. */
    suspend fun run(repo: Repo, force: Boolean, now: Long = System.currentTimeMillis(), fetch: (String) -> Pair<Int, String?> = { WebKnow.httpGet(it) },
                    pauseMs: Long = 400L, maxBatches: Int = 45): Result {
        var r = runOnce(repo, force, false, now, fetch); var n = 1
        // varredura COMPLETA do catálogo (formações × estilos): continua em lotes, cursor gravado a cada lote (se o app/Android interromper, retoma de onde parou)
        while (r.ran && r.partial && n < maxBatches) { kotlinx.coroutines.delay(pauseMs); r = runOnce(repo, force, true, now, fetch); n++ }
        return r
    }

    private suspend fun runOnce(repo: Repo, force: Boolean, cont: Boolean, now: Long, fetch: (String) -> Pair<Int, String?>): Result {
        val st0 = State.fromJson(repo.dao.plan(0, KIND)?.json?.let { runCatching { JSONObject(it) }.getOrNull() })
        if (!cont && !due(st0, now, force)) return Result("Ainda não é hora (próxima janela estimada).", false)
        if (!Tips.lock.tryLock()) return Result("Já existe uma atualização em andamento.", false)
        running = true
        try {
            // fora do pré-jogo: não busca nas 3 h antes de um jogo (a rede/cota fica para o app) — o botão manual ignora
            if (!force && !cont && (1..4).any { s -> repo.fieldMap(s)[K.MATCH_AT]?.value?.toLongOrNull()?.let { it > now && it - now <= 3L * 3_600_000L } == true }) return Result("Jogo próximo: adiado.", false)
            val prio = runCatching { gaps(repo) }.getOrDefault(emptyList())
            val qs = queries(st0.cursor, prio)
            val srcs = LinkedHashMap<String, Src>().also { m -> st0.sources.forEach { m[it.id] = it } }
            val found = ArrayList<Found>(); var calls = 0; var anyOk = false
            val okQ = HashSet<String>()   // combinações REALMENTE verificadas (alguma fonte respondeu sem erro para essa consulta)
            fun note(id: String, label: String, err: String?, n: Int) { val p = srcs[id]; if (err == null) anyOk = true
                srcs[id] = Src(id, label, now, if (err == null) now else p?.ok, err, n) }
            data class Source(val id: String, val label: String, val url: (String) -> String, val parse: (String) -> List<Found>)
            val sources = listOf(
                Source("oficial", "Suporte oficial do OSM", { q -> "https://support.onlinesoccermanager.com/api/v2/help_center/articles/search.json?locale=pt-br&query=${enc(q)}" }, ::parseZendesk),
                Source("forum", "Fórum oficial", { q -> "https://forum.onlinesoccermanager.com/api/search?term=${enc(q)}&in=titlesposts" }, ::parseForum),
                Source("reddit", "Reddit r/onlinesoccermanager", { q -> "https://www.reddit.com/r/onlinesoccermanager/search.json?q=${enc(q)}&restrict_sr=1&sort=new&limit=10" }, ::parseReddit)
            )
            val cfg = TipsSources.load(repo)
            val custom = cfg.filter { it.custom && it.on }.map { c ->
                Source(c.id, c.label, { q -> c.url.replace("{q}", enc(q)) }, { body -> TipsSources.parsePage(c.url, c.label, body) })
            }
            val active = (sources.filter { s -> cfg.any { it.id == s.id && it.on } } + custom)
            for (s in active) {
                var err: String? = null; var n = 0
                val hasQ = cfg.firstOrNull { it.id == s.id }?.let { !it.custom || it.url.contains("{q}") } ?: true
                // orçamento POR FONTE: nenhuma fonte do fim da lista fica sem consulta porque as anteriores gastaram as chamadas
                val budget = maxOf(1, (MAX_CALLS - 3) / maxOf(1, active.size))
                var mine = 0
                for (q in (if (hasQ) qs else qs.take(1))) {
                    if (calls >= MAX_CALLS || mine >= budget) break
                    calls++; mine++
                    val (code, body) = fetch(s.url(q))
                    err = blocked(code, body)
                    if (err != null) break   // fonte bloqueada: para de insistir nela neste ciclo
                    okQ.add(q)
                    val l = s.parse(body ?: ""); n += l.size; found.addAll(l)
                }
                // fonte sem NENHUMA consulta neste ciclo (orçamento esgotado) = "não consultada", nunca "sem novidades"
                note(s.id, s.label, if (mine == 0 && err == null) "não consultada nesta janela" else err, n)
            }
            // YouTube: só título/canal dos links citados nas fontes (até 3)
            var yt = 0; var ytErr: String? = null
            for (u in found.flatMap { youtubeLinks(it.text) }.distinct().take(3)) {
                if (calls >= MAX_CALLS) break
                calls++
                val (code, body) = fetch("https://www.youtube.com/oembed?format=json&url=" + enc(u))
                ytErr = blocked(code, body); if (ytErr != null) break
                Tips.parseVideo(u, body ?: "", now)?.let { v -> found.add(Found(v.url, "YouTube", "titulo", v.title, v.author, null, "")); yt++ }
            }
            if (yt > 0 || ytErr != null) note("youtube", "YouTube (só título/canal)", ytErr, yt)
            val (oldTips, oldSt) = Tips.load(repo)
            val out = process(oldTips, toTips(found, now))
            if (anyOk) repo.dao.putPlan(PlanEntity(0, Tips.KIND, Tips.save(out.tips, oldSt.associateBy { it.url }, now), now))
            val fails = if (anyOk) 0 else st0.fails + 1
            val size = maxOf(1, catalog().size)
            // cobertura = combinações da rotação VERIFICADAS em sequência (consulta que nenhuma fonte respondeu não conta nem avança o cursor)
            val rot = qs.drop(if (prio.isNotEmpty()) 1 else 0).takeWhile { it in okQ }.size
            val cursor = if (anyOk) (st0.cursor + rot) % size else st0.cursor
            val swept0 = if (anyOk) st0.swept + rot else st0.swept
            val complete = anyOk && swept0 >= size
            val swept = if (complete) 0 else swept0
            val partial = anyOk && !complete
            val next = if (partial) now + 3_600_000L else nextAfter(now, anyOk, fails)   // varredura incompleta: retoma em 1 h; completa: +7 dias
            val st = State(now, if (anyOk) now else st0.lastOk, next, fails, out.newCount, st0.newTotal + out.newCount, cursor, st0.review + out.reviewMarked, anyOk, srcs.values.toList(), swept, st0.sweeps + if (complete) 1 else 0)
            repo.dao.putPlan(PlanEntity(0, KIND, st.toJson().toString(), now))
            UiBus.bump()
            return Result(summary(st, out), true, partial)
        } finally { running = false; Tips.lock.unlock() }
    }

    fun summary(st: State, out: Outcome?): String = when {
        !st.verifiedAny -> "Não foi possível verificar: nenhuma fonte respondeu. Mantive a última base válida."
        st.swept > 0 -> "Busca parcial: ${st.swept} de ${catalog().size} combinações verificadas; continuo na próxima janela."
        (out?.newCount ?: st.newLast) == 0 -> {
            val bad = st.sources.filter { it.err != null }
            if (bad.isEmpty()) "Nenhuma novidade: todas as fontes consultadas responderam e não há dica nova."
            else "Nenhuma novidade nas fontes que responderam; sem verificar: " + bad.joinToString(", ") { it.label + " (" + it.err + ")" } + "."
        }
        else -> "${out?.newCount ?: st.newLast} dica(s) nova(s) como alternativa" + (if ((out?.reviewMarked ?: 0) > 0) "; ${out!!.reviewMarked} marcada(s) para revisão por mudança oficial" else "") + "."
    }

    /** Lacunas contra humanos: combinações (formação do rival × estilo) com MENOS jogos confirmados no histórico. */
    private suspend fun gaps(repo: Repo): List<Pair<String, String>> {
        val games = (1..4).flatMap { runCatching { SlotCharts.load(repo, it).second }.getOrDefault(emptyList()) }.filter { it.human == true && it.rivalFormation != null && it.rivalStyle != null }
        val have = games.groupingBy { it.rivalFormation!! to it.rivalStyle!! }.eachCount()
        return catalog().sortedBy { have[it] ?: 0 }.take(1)
    }

    /** Chamada do monitor/abertura: roda em segundo plano, 1 vez por janela; falha nunca derruba. */
    fun tick(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        AppScope.scope.launch(Dispatchers.IO) { runCatching { Diag.log("Dicas semanais: " + run(Repo(app), force = false).message) } }
    }

    suspend fun state(repo: Repo): State = State.fromJson(repo.dao.plan(0, KIND)?.json?.let { runCatching { JSONObject(it) }.getOrNull() })
}

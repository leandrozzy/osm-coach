package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject

/**
 * Fontes da busca automática de dicas (plano global `tipsrc`): as 3 do app (suporte oficial, fórum, Reddit) podem ser desligadas ou
 * excluídas; o usuário inclui, altera e exclui as suas (URL com `{q}` = a busca; sem `{q}` a página é lida inteira). O app só LÊ
 * (nunca contorna login/CAPTCHA) e mostra por fonte o que funcionou ou não (estado em [TipsWeekly]).
 */
object TipsSources {
    const val KIND = "tipsrc"
    class Item(val id: String, val label: String, val url: String, val on: Boolean, val custom: Boolean)

    val BUILTIN = listOf(
        Item("oficial", "Suporte oficial do OSM", "", true, false),
        Item("forum", "Fórum oficial", "", true, false),
        Item("reddit", "Reddit r/onlinesoccermanager", "", true, false)
    )

    suspend fun load(repo: Repo): List<Item> {
        val j = repo.dao.plan(0, KIND)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        return parse(j)
    }

    fun parse(j: JSONObject?): List<Item> {
        val off = j?.optJSONArray("off")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
        val gone = j?.optJSONArray("gone")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
        val built = BUILTIN.filter { it.id !in gone }.map { Item(it.id, it.label, it.url, it.id !in off, false) }
        val cust = j?.optJSONArray("custom")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val u = o.optString("url"); if (!valid(u)) null else Item(o.optString("id"), o.optString("label").ifBlank { host(u) }, u, o.optBoolean("on", true), true)
        } } ?: emptyList()
        return built + cust
    }

    fun valid(u: String) = u.trim().startsWith("https://") && u.trim().length in 12..300 && !u.contains(' ')
    fun host(u: String) = u.substringAfter("//").substringBefore('/').removePrefix("www.")

    fun toJson(items: List<Item>): JSONObject {
        val keep = items.filter { !it.custom }.map { it.id }.toSet()
        return JSONObject()
            .put("off", JSONArray(items.filter { !it.custom && !it.on }.map { it.id }))
            .put("gone", JSONArray(BUILTIN.map { it.id }.filter { it !in keep }))
            .put("custom", JSONArray(items.filter { it.custom }.map { JSONObject().put("id", it.id).put("label", it.label).put("url", it.url).put("on", it.on) }))
    }

    suspend fun save(repo: Repo, items: List<Item>) {
        repo.dao.putPlan(PlanEntity(0, KIND, toJson(items).toString(), System.currentTimeMillis())); UiBus.bump()
    }

    /** Página qualquer em achados: título do <title>, texto limpo; formação/estilo só entram se aparecerem na MESMA frase (Tips.extract). */
    fun parsePage(url: String, label: String, html: String): List<TipsWeekly.Found> {
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)?.trim()?.take(140)
        val text = WebKnow.toText(html).replace(Regex("\\s+"), " ").trim().take(60_000)
        if (text.length < 80) return emptyList()
        return listOf(TipsWeekly.Found(url.substringBefore("?").substringBefore("#"), label, "relato", title, null, null, text))
    }
}

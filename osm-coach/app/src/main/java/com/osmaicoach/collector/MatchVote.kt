package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject

/** Voto entre leituras do horário do jogo (contagem do Pré-jogo). Função pura, testada. */
object MatchVote {
    data class Entry(val at: Long, val n: Int, val ts: Long)
    private const val TOL_MS = 6 * 60_000L
    private const val KEEP_MS = 12 * 3600_000L
    private const val CAP = 4

    fun parse(j: JSONObject?): List<Entry> {
        val a = j?.optJSONArray("l") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> Entry(o.optLong("at"), o.optInt("n", 1), o.optLong("ts")) } }
    }

    fun toJson(l: List<Entry>): JSONObject = JSONObject().put("l", JSONArray().also { a -> l.forEach { a.put(JSONObject().put("at", it.at).put("n", it.n).put("ts", it.ts)) } })

    /** Soma a leitura [at]; devolve a lista nova e o horário que vale (mais votado; empate = o guardado [cur], se for um dos empatados, senão a leitura mais recente). */
    fun add(old: List<Entry>, at: Long, cur: Long?, now: Long): Pair<List<Entry>, Long> {
        var live = old.filter { now - it.ts < KEEP_MS && it.at > now }
        // o horário JÁ guardado também é um voto: a 1ª leitura divergente (OCR perdeu um dígito) não o derruba sozinha (auditoria 544–566)
        if (cur != null && cur > now && live.none { Math.abs(it.at - cur) <= TOL_MS }) live = live + Entry(cur, 1, now)
        val hit = live.firstOrNull { Math.abs(it.at - at) <= TOL_MS }
        val list = if (hit != null) live.map { if (it === hit) Entry(at, minOf(CAP, it.n + 1), now) else it } else live + Entry(at, 1, now)
        val top = list.maxOf { it.n }
        val best = list.filter { it.n == top }
        val chosen = best.firstOrNull { cur != null && Math.abs(it.at - cur) <= TOL_MS }?.at ?: best.maxByOrNull { it.ts }!!.at
        return list to chosen
    }
}

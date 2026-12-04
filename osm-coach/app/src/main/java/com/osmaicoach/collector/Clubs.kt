package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject

/**
 * Cadastro de CLUBES da temporada, um por slot (plano `clubs`): cada clube tem um ID estável, o nome canônico, as grafias já vistas
 * (variantes de OCR) e de onde veio. Os clubes não mudam durante a temporada (só os treinadores), então o que já foi reconhecido
 * (Calendário, meu time, escudos) é REUSADO para reconhecer a Classificação, os Resultados e a Copa: uma grafia nova que parece um clube
 * conhecido vira só mais uma variante (nunca um clube novo), e, com a lista fechada, nome que não bate com nenhum é descartado.
 */
object Clubs {
    class Club(val id: String, var name: String, val aliases: MutableList<String>, var seen: Int, var trusted: Boolean, val src: MutableSet<String>, var at: Long)

    /** Mínimo de clubes confirmados para a lista valer como filtro (liga pequena tem ≥8). */
    const val ACTIVE_MIN = 8
    /** Clube só visto na Classificação precisa de leituras repetidas para valer como confirmado (um erro de OCR não vira clube). */
    const val SEEN_CONFIRM = 3

    fun parse(j: JSONObject?): MutableList<Club> {
        val out = ArrayList<Club>()
        val a = j?.optJSONArray("list") ?: return out
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val al = ArrayList<String>(); o.optJSONArray("al")?.let { for (k in 0 until it.length()) al.add(it.optString(k)) }
            val sr = LinkedHashSet<String>(); o.optJSONArray("src")?.let { for (k in 0 until it.length()) sr.add(it.optString(k)) }
            out.add(Club(o.optString("id"), o.optString("name"), al, o.optInt("seen", 1), o.optBoolean("trusted"), sr, o.optLong("at")))
        }
        return out
    }

    fun toJson(l: List<Club>): JSONObject = JSONObject().put("list", JSONArray().also { a ->
        for (c in l) a.put(JSONObject().put("id", c.id).put("name", c.name).put("al", JSONArray(c.aliases)).put("seen", c.seen)
            .put("trusted", c.trusted).put("src", JSONArray(c.src.toList())).put("at", c.at))
    })

    /** Texto que não pode ser clube: placar/botão/mensagem da bolha/cabeçalho. */
    fun junk(name: String): Boolean {
        val n = name.trim()
        return n.count { it.isLetter() } < 3 || n.length > 40 || LeagueResults.junkName(n) || Overlay.own(n) || Overlay.isChip(n)
    }

    fun same(a: String, b: String): Boolean {
        if (Txt.key(a) == Txt.key(b)) return true
        if (CrestAdmin.sameReading(a, b) || CrestAdmin.droppedStroke(a, b) || CrestAdmin.droppedStroke(b, a)) return true
        val la = CrestAdmin.look(a); val lb = CrestAdmin.look(b)
        if (la.length < 6 || lb.length < 6) return false
        fun suffix(s: String) = s.takeLastWhile { it == 'i' }.length
        return suffix(la) == suffix(lb) && Txt.sim(la, lb) >= 0.88
    }

    fun find(l: List<Club>, name: String): Club? =
        l.firstOrNull { c -> same(c.name, name) || c.aliases.any { same(it, name) } }

    fun confirmed(l: List<Club>): List<Club> = l.filter { it.trusted || it.seen >= SEEN_CONFIRM }
    fun active(l: List<Club>): Boolean = confirmed(l).size >= ACTIVE_MIN

    /** Registra uma leitura. Devolve o clube (novo ou já conhecido) ou null se o texto não é nome de clube. */
    fun learn(l: MutableList<Club>, name: String, src: String, trusted: Boolean, now: Long): Club? {
        val n = name.trim()
        if (junk(n)) return null
        val c = find(l, n)
        if (c != null) {
            c.seen++; c.src.add(src); c.at = now
            if (!same(c.name, n) || Txt.key(c.name) != Txt.key(n)) { if (n !in c.aliases && n != c.name && c.aliases.size < 8) c.aliases.add(n) }
            // grafia de fonte confiável (Calendário/meu time) vence a lida por OCR
            if (trusted && !c.trusted) { if (c.name != n && c.name !in c.aliases && c.aliases.size < 8) c.aliases.add(c.name); c.name = n }
            if (trusted) c.trusted = true
            return c
        }
        val id = "c" + ((l.mapNotNull { it.id.removePrefix("c").toIntOrNull() }.maxOrNull() ?: 0) + 1).toString().padStart(2, '0')
        return Club(id, n, ArrayList(), 1, trusted, linkedSetOf(src), now).also { l.add(it) }
    }

    /** Nome canônico do clube já conhecido (ou null). */
    fun canon(l: List<Club>, name: String): String? = find(l, name)?.name

    /** Linhas da tabela: grafia canônica; com a lista fechada, linha de clube desconhecido sai; repetidas pelo mesmo clube ficam só com a mais recente. */
    fun fixRows(l: List<Club>, rows: List<League.Row>): List<League.Row> {
        val act = active(l)
        val out = LinkedHashMap<String, League.Row>()
        for (r in rows) {
            if (junk(r.club)) continue
            val c = find(l, r.club)
            if (c == null && act) continue
            val nm = c?.name ?: r.club
            val key = c?.id ?: Txt.key(nm)
            val row = if (nm == r.club) r else r.copy(club = nm)
            val old = out[key]
            if (old == null || (row.at ?: 0L) >= (old.at ?: 0L)) out[key] = row
        }
        return out.values.toList()
    }
}

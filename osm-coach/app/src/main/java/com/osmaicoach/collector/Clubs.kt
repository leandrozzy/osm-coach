package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * Cadastro de CLUBES da temporada, um por slot (plano `clubs`): cada clube tem um ID estável, o nome canônico, as grafias já vistas
 * (variantes de OCR) e de onde veio. Os clubes não mudam durante a temporada (só os treinadores), então o que já foi reconhecido
 * (Calendário, meu time, escudos) é REUSADO para reconhecer a Classificação, os Resultados e a Copa: uma grafia nova que parece um clube
 * conhecido vira só mais uma variante (nunca um clube novo), e, com a lista fechada, nome que não bate com nenhum é descartado.
 */
object Clubs {
    class Club(val id: String, var name: String, val aliases: MutableList<String>, var seen: Int, var trusted: Boolean, val src: MutableSet<String>, var at: Long,
               val votes: MutableMap<String, Int> = LinkedHashMap(), var nick: String? = null)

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
            val vt = LinkedHashMap<String, Int>(); o.optJSONObject("vt")?.let { v -> v.keys().forEach { k -> vt[k] = v.optInt(k, 1) } }
            out.add(Club(o.optString("id"), o.optString("name"), al, o.optInt("seen", 1), o.optBoolean("trusted"), sr, o.optLong("at"), vt, o.optString("nick").takeIf { it.isNotBlank() }))
        }
        return out
    }

    fun toJson(l: List<Club>): JSONObject = JSONObject().put("list", JSONArray().also { a ->
        for (c in l) a.put(JSONObject().put("id", c.id).put("name", c.name).put("al", JSONArray(c.aliases)).put("seen", c.seen)
            .put("trusted", c.trusted).put("src", JSONArray(c.src.toList())).put("at", c.at).put("vt", JSONObject(c.votes as Map<*, *>)).put("nick", c.nick ?: ""))
    })

    /** Texto que não pode ser clube: placar/botão/mensagem da bolha/cabeçalho. */
    fun junk(name: String): Boolean {
        val n = name.trim()
        return n.count { it.isLetter() } < 3 || n.length > 40 || LeagueResults.junkName(n) || Overlay.own(n) || Overlay.isChip(n)
    }

    /** Clube com ano no nome ("College 1975"): o OCR lê só os 2 últimos dígitos ("College 75"). Mesma base + ano de 4 dígitos que termina no número curto de 2. */
    internal fun sameYearName(a: String, b: String): Boolean {
        val rx = Regex("^(.*\\D)\\s*'?(\\d{2,4})$")
        val x = rx.find(a.trim()) ?: return false; val y = rx.find(b.trim()) ?: return false
        if (Txt.key(x.groupValues[1]) != Txt.key(y.groupValues[1]) || Txt.key(x.groupValues[1]).length < 4) return false
        val (p, q) = x.groupValues[2] to y.groupValues[2]
        return p != q && minOf(p.length, q.length) == 2 && maxOf(p.length, q.length) == 4 && (if (p.length == 4) p.endsWith(q) else q.endsWith(p))
    }

    fun same(a: String, b: String): Boolean {
        if (Txt.key(a) == Txt.key(b)) return true
        if (sameYearName(a, b)) return true
        if (CrestAdmin.sameReading(a, b) || CrestAdmin.droppedStroke(a, b) || CrestAdmin.droppedStroke(b, a)) return true
        val la = CrestAdmin.look(a); val lb = CrestAdmin.look(b)
        if (la.length < 6 || lb.length < 6) return false
        fun suffix(s: String) = s.takeLastWhile { it == 'i' }.length
        return suffix(la) == suffix(lb) && Txt.sim(la, lb) >= 0.88
    }

    fun find(l: List<Club>, name: String): Club? =
        l.firstOrNull { c -> same(c.name, name) || c.aliases.any { same(it, name) } }
            ?: stripStray(name)?.let { sn -> l.firstOrNull { c -> same(c.name, sn) || c.aliases.any { same(it, sn) } } }
            ?: stripGluedDigits(name)?.let { sn -> l.firstOrNull { c -> same(c.name, sn) || c.aliases.any { same(it, sn) } } }

    /** Número do brasão colado na frente do nome ("75College"): vale só para achar um clube JÁ conhecido. */
    internal fun stripGluedDigits(n: String): String? =
        Regex("^\\d{1,4}\\s*(?=[A-ZÀ-Ý][a-zà-ÿ]{3,})").find(n.trim())?.let { n.trim().substring(it.value.length).takeIf { r -> r.length >= 4 } }

    /** Letra solta colada na frente do nome ("D Europa", "DEuropa": o OCR lê o ícone/brasão ao lado como letra): vale só para achar um clube JÁ conhecido. */
    internal fun stripStray(n: String): String? =
        Regex("^[A-Za-z]\\s?(?=[A-ZÀ-Ý][a-zà-ÿ]{2,})").find(n.trim())?.let { n.trim().substring(it.value.length).takeIf { r -> r.length >= 4 } }

    /**
     * Nome com que um clube lido entra na Base Mundial: lixo nunca; cadastro com 8+ clubes confirmados = a grafia do cadastro (acaba "Eurapa Point"/"Europa Point"
     * duplicados); nome fora do cadastro entra como foi lido (o cadastro pode estar incompleto), só lixo é descartado.
     */
    fun baseCanon(reg: List<Club>): (String, String) -> String? = { name, _ ->
        if (junk(name) || junkLike(name)) null
        else if (reg.size < 8) name
        else find(reg, name)?.name ?: name
    }

    fun confirmed(l: List<Club>): List<Club> = l.filter { it.trusted || it.seen >= SEEN_CONFIRM }
    fun active(l: List<Club>, exp: Int?): Boolean = carouselActive(l, exp)

    /** Nº de clubes da liga pelo total de rodadas (38 rodadas = 20 clubes); sem liga normal (Copa/Batalha/desconhecido) = null: a lista nunca fecha. */
    fun expected(f: Map<String, StoredField>, reg: List<Club>? = null): Int? {
        if (f[K.COMP_TYPE]?.value == "Batalha") return null
        val t = f[K.ROUND_TOTAL]?.value?.filter { it.isDigit() }?.toIntOrNull() ?: return null
        if (t !in 14..90) return null
        // o total do Hub pode somar as fases da copa (3ª divisão alemã: 38 + 5 = 43): candidatos = liga pura + até 6 rodadas de copa;
        // só vale o candidato que o cadastro já confirmou (nunca chuta; faltando clubes a lista segue ABERTA)
        val cands = (0..6).filter { (t - it) % 2 == 0 && t - it >= 14 }.map { (t - it) / 2 + 1 }.toSet()
        val have = reg?.count { ("carrossel" in it.src && it.votes.values.sum() >= 2) || it.src.size >= 2 } ?: return if (t % 2 == 0) t / 2 + 1 else null
        return have.takeIf { it in cands }
    }

    /** Numeral do time reserva lido com ruído ("Sturm Graz Il", "Rapid Wien I|"): vira II. Um "I" sozinho fica. */
    fun clean(n: String): String {
        val t = n.trim().replace(Regex("\\s+[|!]+$"), "")   // só barras no fim = borda da linha, não numeral
        // numeral solto no fim ("Hoffenheim l", "Stuttgart I|"): os clubes reservas do OSM são "II"
        Regex("^(.*[A-Za-zÀ-ÿ])\\s+([Il|!])$").find(t)?.let { return it.groupValues[1] + " II" }
        // "III" escrito certo (só I) fica como está: é outro time reserva; ruído (l, |, 1, !) misturado vira II
        return Regex("^(.*\\S)\\s+([Il1|!]{2,})$").find(t)?.takeIf { it.groupValues[2].any { c -> c != 'I' } }?.let { it.groupValues[1] + " II" } ?: t
    }

    /** Texto com cara de lixo de OCR (letras demais estranhas, pontuação, "vs"): nunca vira clube nem fica no cadastro. */
    fun junkLike(n: String): Boolean {
        val t = n.trim()
        if (t.count { it.isLetter() } < 4) return true
        if (t.any { it in "!?|@#$%&*<>" && !(it == '|' && t.endsWith("|")) }) return true
        if (t.any { it.isLetter() && it.code > 0x24F }) return true
        if (Regex("(?i)\\bvs\\b").containsMatchIn(t)) return true
        return false
    }

    /** Registra uma leitura. Devolve o clube (novo ou já conhecido) ou null se o texto não é nome de clube.
     *  src: "carrossel" (topo do Calendário), "calendario" (cartão), "time" (meu time), "classificacao". Fontes confiáveis não contam `seen` de novo (o plano não é regravado à toa). */
    fun learn(l: MutableList<Club>, name: String, src: String, trusted: Boolean, now: Long, nick: String? = null): Club? {
        val n = clean(name)
        if (junk(n) || junkLike(n)) return null
        // apelido de treinador de OUTRO clube nunca é clube (o carrossel tem o apelido logo abaixo do nome)
        if (!trusted && l.any { o -> o.nick?.let { k -> Txt.sim(Txt.key(k), Txt.key(n)) >= 0.85 } == true }) return null
        // "Sturm Graz ||" = numeral II (o corte de barras no fim de `clean` o apagaria): se o texto cru bate com um clube conhecido, é ele
        val c = find(l, n) ?: find(l, name.trim())
        if (c != null) {
            var changed = false
            if (src == "carrossel") {
                c.votes.merge(n, 1, Int::plus); changed = true
                val best = c.votes.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length }).first()
                if (best.value >= 2 && best.key != c.name) { if (c.name !in c.aliases && c.aliases.size < 8) c.aliases.add(c.name); c.name = best.key; changed = true }
                if (nick != null && c.nick != nick) { c.nick = nick; changed = true }
            }
            if (src !in c.src) { c.src.add(src); changed = true }
            if (trusted && !c.trusted) { c.trusted = true; changed = true }
            if (!trusted && src == "classificacao" && c.seen < SEEN_CONFIRM) { c.seen++; changed = true }   // para de contar: o plano não é regravado a cada leitura
            if (!changed) return c
            if (!same(c.name, n) || Txt.key(c.name) != Txt.key(n)) { if (n !in c.aliases && n != c.name && c.aliases.size < 8) c.aliases.add(n) }
            // grafia de fonte confiável (Calendário/meu time) vence a lida por OCR
            if (trusted && src != "carrossel" && c.src.none { it == "carrossel" } && c.name != n && !same(c.name, n)) { if (c.name !in c.aliases && c.aliases.size < 8) c.aliases.add(c.name); c.name = n }
            c.at = now
            return c
        }
        val id = "c" + ((l.mapNotNull { it.id.removePrefix("c").toIntOrNull() }.maxOrNull() ?: 0) + 1).toString().padStart(2, '0')
        return Club(id, n, ArrayList(), 1, trusted, linkedSetOf(src), now, if (src == "carrossel") linkedMapOf(n to 1) else LinkedHashMap(), nick).also { l.add(it) }
    }

    /** O carrossel de clubes do Calendário já tem clubes suficientes: é a lista oficial da competição. */
    fun carouselActive(l: List<Club>, exp: Int?): Boolean = exp != null && exp >= ACTIVE_MIN && l.count { ("carrossel" in it.src && it.votes.values.sum() >= 2) || it.src.size >= 2 } >= exp

    /** Clube do carrossel lido ≥2 vezes ou confirmado por outra fonte (Calendário/Classificação): um nome lido UMA vez só ("r Kickers" cortado na borda, apelido) não conta. */
    fun carouselClubs(l: List<Club>): List<Club> = l.filter { "carrossel" in it.src && (it.votes.values.sum() >= 2 || it.src.size >= 2) }

    /**
     * Limpeza (uma vez e a cada gravação): com a lista do carrossel completa, só ficam clubes vindos dele, do Calendário ou do meu time;
     * sem ela, saem os que não são confiáveis, foram vistos <3 vezes e têm cara de lixo. Nunca apaga clube válido.
     * Devolve os nomes removidos (para o log).
     */
    fun prune(l: MutableList<Club>, exp: Int? = null): List<String> {
        val gone = ArrayList<String>()
        // nomes antigos com numeral sujo ("Stuttgart I|", "Hoffenheim l") são regravados limpos
        for (c in l) { val n = clean(c.name); if (n != c.name) { if (c.name !in c.aliases && c.aliases.size < 8) c.aliases.add(c.name); c.name = n } }
        val closed = carouselActive(l, exp)
        // nome cortado ("VfB Stuttgart" do carrossel, sem o "II") de uma fonte só: é prefixo de outro clube, não clube novo. NÃO vale se o maior é o MEU time (Europa × Europa Point são dois clubes da liga: 11/12)
        val keys = l.map { it to Txt.key(it.name) }
        l.removeAll { c -> val k = Txt.key(c.name)
            // clube CONFIRMADO (carrossel com 2+ leituras, ou confiável) ou com apelido DIFERENTE do maior são dois clubes (Europa × Europa Point), mesmo sem a origem "time" (auditoria 544–566)
            val confirmed = c.votes.values.sum() >= 2 || "time" in c.src
            (!confirmed && c.src.size < 2 && keys.any { (o, ok) -> o !== c && ok.length > k.length && ok.startsWith(k) && "time" !in o.src && !(c.nick != null && o.nick != null && Txt.sim(Txt.key(c.nick!!), Txt.key(o.nick!!)) < 0.85) }).also { if (it) gone.add(c.name + " (nome cortado)") } }
        val it = l.iterator()
        while (it.hasNext()) {
            val c = it.next()
            val sources = c.src.count { s -> s == "carrossel" || s == "calendario" || s == "classificacao" || s == "time" }
            val confirmedCar = "carrossel" in c.src && (c.votes.values.sum() >= 2 || c.src.size >= 2)
            val nickOfOther = l.any { o -> o !== c && o.nick?.let { k -> Txt.sim(Txt.key(k), Txt.key(c.name)) >= 0.85 } == true }
            // com a lista do carrossel fechada: só fica quem o carrossel confirmou ou quem ≥2 fontes distintas confirmam (uma fonte só = ARY, "i OI!", "Uzm Vs Iri")
            // conservador: clube visto por ≥2 fontes nunca sai por parecer apelido; a regra da lista fechada só vale com o total de clubes da liga já completo
            val drop = Txt.norm(c.name).contains("descanso") || (junk(c.name) && c.src.size < 2 && !c.trusted) || junkLike(c.name) || (nickOfOther && c.src.size < 2) || (closed && l.size > exp!! && !confirmedCar && sources < 2)
            if (drop) { gone.add(c.name); it.remove() }
        }
        // grafias que ficaram iguais depois de limpar viram um clube só
        val seen = ArrayList<Club>()
        val dup = l.iterator()
        while (dup.hasNext()) { val c = dup.next(); val o = seen.firstOrNull { same(it.name, c.name) }; if (o == null) seen.add(c) else { o.src.addAll(c.src); o.seen = maxOf(o.seen, c.seen); c.votes.forEach { (k, v) -> o.votes.merge(k, v, Int::plus) }; if (o.nick == null) o.nick = c.nick; dup.remove(); gone.add(c.name + " (repetido)") } }
        return gone
    }

    /** Carrossel de clubes do topo do Calendário: uma linha de nomes (colunas espaçadas) e, logo abaixo de cada um, o apelido do treinador. */
    class Entry(val name: String, val nick: String?)
    fun readCarousel(o: OcrResult): List<Entry> {
        val jorn = o.lines.filter { Regex("jornada\\s*\\d").containsMatchIn(Txt.norm(it.text)) }
        val cutoff = (jorn.minOfOrNull { it.yc } ?: 1f) - 0.12f
        // x 0,05–0,95: nome cortado na borda do carrossel ("r Kickers") tem o centro colado na borda
        val cand = o.lines.filter { it.yc in 0.14f..cutoff && it.xc in 0.05f..0.95f && Txt.letters(it.text) >= 3 && !junk(it.text.trim()) && Money.extract(it.text) == null }
        if (cand.size < 2) return emptyList()
        // apelido = linha com OUTRA linha logo acima na mesma coluna; o nome é a que não tem
        fun above(ln: OcrLine) = cand.any { it !== ln && abs(it.xc - ln.xc) <= 0.045f && ln.yc - it.yc in 0.02f..0.07f }
        val names = cand.filter { !above(it) }
        val groups = ArrayList<MutableList<OcrLine>>()
        for (ln in names.sortedBy { it.yc }) { val g = groups.lastOrNull(); if (g != null && ln.yc - g.last().yc <= 0.035f) g.add(ln) else groups.add(arrayListOf(ln)) }
        val row = groups.maxByOrNull { it.size }?.takeIf { it.size >= 2 } ?: return emptyList()
        val out = ArrayList<Entry>()
        for (ln in row.sortedBy { it.xc }) {
            val nm = clean(ln.text)
            if (junkLike(nm)) continue
            val nick = cand.firstOrNull { it !== ln && it !in row && abs(it.xc - ln.xc) <= 0.045f && it.yc - ln.yc in 0.02f..0.07f }?.text?.trim()
            out.add(Entry(nm, nick))
        }
        return out
    }

    /** Nome canônico do clube já conhecido (ou null). */
    fun canon(l: List<Club>, name: String): String? = find(l, name)?.name

    /** Linhas da tabela: grafia canônica; com a lista fechada, linha de clube desconhecido sai; repetidas pelo mesmo clube ficam só com a mais recente. */
    fun fixRows(l: List<Club>, rows: List<League.Row>, exp: Int? = null): List<League.Row> {
        val act = active(l, exp)
        val out = LinkedHashMap<String, League.Row>()
        for (r in rows) {
            val c0 = find(l, r.club)
            if (junk(r.club) && c0 == null) continue
            val c = c0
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

package com.osmaicoach.collector

import org.json.JSONArray
import org.json.JSONObject

/**
 * Tática SUGERIDA × tática REALMENTE JOGADA (24/11).
 *
 * A recomendação do app (plano `tactic` / `tlog_R*`) fica separada do que foi aplicado no OSM. O que foi aplicado vem de leituras da tela de Tática
 * (origem "tela"), da formação mostrada no Resultado (origem "resultado") ou da confirmação manual do usuário (origem "manual"), sempre com a hora.
 * O que o OCR não confirmou fica DESCONHECIDO (nunca é completado com o valor da recomendação).
 *
 * Classificação do jogo: "alterou" (basta UMA divergência comprovada), "seguiu" (TODOS os campos comparados confirmados e iguais) ou "nao_confirmado".
 * A partida é identificada por slot + competição + total de rodadas + rodada + rival (não só o número da rodada).
 */
object PlayedTactic {
    const val SEGUIU = "seguiu"
    const val ALTEROU = "alterou"
    const val NAO = "nao_confirmado"

    /** Campos comparados, na ordem da tabela da aba Tática (sem "lados" nem "bolas paradas"). */
    val FIELDS = listOf("formation", "playStyle", "pressure", "mentality", "tempo", "marking", "offside", "tackle", "advAttack", "advMid", "advDef")
    /** Campos que a sugestão precisa TER (e o jogo confirmar) para valer "seguiu": formação, estilo de jogo e os 3 controles (auditoria 544–566: só a formação não basta). */
    val CORE = listOf("formation", "playStyle", "pressure", "mentality", "tempo")
    val LABEL = mapOf(
        "formation" to "Formação", "playStyle" to "Estilo de jogo", "pressure" to "Pressão", "mentality" to "Estilo", "tempo" to "Temporização",
        "marking" to "Marcação", "offside" to "Impedimento", "tackle" to "Desarme", "advAttack" to "Avançados", "advMid" to "Médios", "advDef" to "Defesas"
    )
    val SLIDERS = setOf("pressure", "mentality", "tempo")
    /** Controles 0–100: até 5 pontos de diferença contam como o mesmo valor (o usuário arrasta o controle, não digita). */
    const val SLIDER_TOL = 5

    /** Valores que o usuário pode confirmar à mão em cada campo (sliders: número 0–100). */
    fun options(field: String): List<String> = when (field) {
        "formation" -> Formations.ALL
        "playStyle" -> Osm.STYLES
        "marking" -> Osm.MARKING
        "tackle" -> Osm.TACKLES
        "offside" -> listOf("Sim", "Não")
        "advAttack" -> Osm.ATTACK
        "advMid" -> Osm.MIDFIELD
        "advDef" -> Osm.DEFENSE
        else -> emptyList()
    }

    /** Valor canônico de um campo ("4-3-3 A", "Jogo de passe", "70"…); null = ilegível/desconhecido. */
    fun norm(field: String, raw: String?): String? {
        val v = raw?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
        return when (field) {
            "formation" -> Formations.canonical(v)
            "playStyle" -> Osm.style(v)
            "marking" -> Osm.marking(v)
            "tackle" -> Osm.tackle(v)
            "offside" -> when (Txt.norm(v)) { "sim", "yes" -> "Sim"; "nao", "no" -> "Não"; else -> null }
            "advAttack" -> Osm.attack(v)
            "advMid" -> Osm.midfield(v)
            "advDef" -> Osm.defense(v)
            in SLIDERS -> v.toDoubleOrNull()?.toInt()?.takeIf { it in 0..100 }?.toString()
            else -> null
        }
    }

    fun same(field: String, a: String, b: String): Boolean =
        if (field in SLIDERS) Math.abs(a.toInt() - b.toInt()) <= SLIDER_TOL else a == b

    // ------------------------------------------------------------------ identidade da partida
    /** slot | competição | total de rodadas | rodada | rival. Competição nova (ou outro slot) = partida diferente, mesmo com a mesma rodada. */
    fun matchId(slot: Int, comp: String?, total: String?, round: Int?, rival: String?): String {
        // o sufixo do tipo (#copa/#batalha) NUNCA entra no corte de 40 letras: nome longo de competição não pode colidir Copa com Liga
        val raw = comp ?: ""
        val tag = TAGS.firstOrNull { raw.endsWith(it) } ?: ""
        val name = raw.removeSuffix(tag)
        return listOf(slot.toString(), Txt.key(name).take(40) + Txt.key(tag), total?.filter { it.isDigit() }.orEmpty(), (round ?: -1).toString(), Txt.key(rival ?: "").take(40)).joinToString("|")
    }
    private val TAGS = listOf("#copa", "#batalha")

    /** O registro pertence à edição ATUAL? Com `eid` gravado vale a igualdade; legado (sem `eid`) só se foi escrito depois do início da edição. */
    fun fits(rec: JSONObject?, eid: String?, since: Long): Boolean {
        if (rec == null) return true
        val re = rec.optString("eid")
        if (re.isNotBlank()) return eid == null || re == eid
        return since <= 0L || rec.optLong("at", 0L) >= since
    }
    private suspend fun edInfo(repo: Repo, slot: Int): Pair<String?, Long> {
        val j = repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        return (j?.optString("id")?.takeIf { it.isNotBlank() }) to (j?.optLong("since", 0L) ?: 0L)
    }

    /** Sufixo do tipo de competição: Copa e Batalha nunca se misturam com a Liga contra o mesmo clube/rodada (Liga mantém o id antigo). */
    fun typeTag(f: Map<String, StoredField>): String = when (f[K.COMP_TYPE]?.value) { "Copa" -> "#copa"; "Batalha" -> "#batalha"; else -> "" }

    fun matchId(slot: Int, f: Map<String, StoredField>): String =
        matchId(slot, (f[K.COMPETITION]?.value ?: f[K.HUB_TITLE]?.value).orEmpty() + typeTag(f), f[K.ROUND_TOTAL]?.value, f[K.ROUND]?.value?.filter { it.isDigit() }?.toIntOrNull(), f[K.RIVAL_TEAM]?.value)

    fun kind(id: String): String = "played_" + Integer.toHexString(id.hashCode())

    // ------------------------------------------------------------------ registro do que foi jogado
    /** Junta leituras ao registro da partida (cada campo guarda valor, origem e hora). Valores ilegíveis são ignorados, nunca preenchidos. */
    fun merge(old: JSONObject?, id: String, round: Int?, rival: String?, seen: Map<String, String>, src: String, now: Long): JSONObject {
        val j = old ?: JSONObject().put("id", id)
        j.put("round", round ?: -1).put("rival", rival ?: "")
        val fields = j.optJSONObject("fields") ?: JSONObject().also { j.put("fields", it) }
        for ((k, raw) in seen) {
            if (k !in FIELDS) continue
            val v = norm(k, raw) ?: continue
            val prev = fields.optJSONObject(k)
            // manual vale mais que leitura automática: uma leitura de tela não apaga a sua confirmação (a menos que a tela traga outro valor, que é mais recente)
            if (prev != null && prev.optString("src") == "manual" && src != "manual" && prev.optString("v") == v) continue
            fields.put(k, JSONObject().put("v", v).put("src", src).put("at", now))
        }
        j.put("at", now)
        return j
    }

    suspend fun record(repo: Repo, slot: Int, seen: Map<String, String>, src: String, now: Long = System.currentTimeMillis()) {
        if (seen.isEmpty()) return
        val f = repo.fieldMap(slot)
        val id = matchId(slot, f)
        val k = kind(id)
        val (eid, since) = edInfo(repo, slot)
        // mesmo time/competição/rodada/rival em OUTRA edição: registro novo (nunca mescla leitura de outra edição)
        val old = repo.dao.plan(slot, k)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { fits(it, eid, since) }
        val round = f[K.ROUND]?.value?.filter { it.isDigit() }?.toIntOrNull()
        val merged = merge(old, id, round, f[K.RIVAL_TEAM]?.value, seen, src, now)
        eid?.let { merged.put("eid", it) }
        repo.dao.putPlan(PlanEntity(slot, k, merged.toString(), now))
        UiBus.bump()
    }

    suspend fun current(repo: Repo, slot: Int): JSONObject? {
        val f = repo.fieldMap(slot)
        val id = matchId(slot, f)
        val round = f[K.ROUND]?.value?.filter { it.isDigit() }?.toIntOrNull()
        val (eid, since) = edInfo(repo, slot)
        val rec = repo.dao.plan(slot, kind(id))?.json?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { fits(it, eid, since) }
        return carryFrom(rec, id, round, otherRecords(repo, slot))
    }

    private suspend fun otherRecords(repo: Repo, slot: Int): List<JSONObject> =
        run { val (eid, since) = edInfo(repo, slot); repo.dao.plansOf(slot).filter { it.kind.startsWith("played_") }.mapNotNull { runCatching { JSONObject(it.json) }.getOrNull() }.filter { fits(it, eid, since) } }

    /**
     * REGRA (25/11, pedido do usuário): a tática fica como está até o usuário mudar. Campo que NÃO foi lido nesta partida vale o valor da ÚLTIMA LEITURA daquele campo
     * (mesmo slot e mesma competição, em rodada igual ou anterior): "se não leu mais, não mudei". Continua sendo SÓ leitura real (tela/Resultado/confirmação manual): nunca vem da
     * sugestão. O valor emprestado é marcado `carried` (origem "última leitura") e uma leitura nova da partida sempre vence. Sem nenhuma leitura anterior, o campo segue desconhecido.
     */
    fun carryFrom(rec: JSONObject?, id: String, round: Int?, others: List<JSONObject>): JSONObject? {
        val prefix = id.substringBeforeLast('|').substringBeforeLast('|') + "|"
        val prev = others.filter { it.optString("id").startsWith(prefix) && it.optString("id") != id && (round == null || round < 0 || it.optInt("round", -1) <= round) }
        if (prev.isEmpty()) return rec
        val out = rec?.let { JSONObject(it.toString()) } ?: JSONObject().put("id", id).put("round", round ?: -1)
        val fields = out.optJSONObject("fields") ?: JSONObject().also { out.put("fields", it) }
        for (f in FIELDS) {
            if (fields.optJSONObject(f) != null) continue
            val best = prev.mapNotNull { it.optJSONObject("fields")?.optJSONObject(f) }.filter { it.optString("v").isNotBlank() }.maxByOrNull { it.optLong("at") } ?: continue
            fields.put(f, JSONObject(best.toString()).put("carried", true).put("from", best.optString("src")).put("src", "última leitura"))
        }
        return out
    }

    /** Registro da partida de um jogo já jogado (usa a identidade guardada no tlog: rodada, rival e a competição atual do slot). */
    suspend fun forLog(repo: Repo, slot: Int, round: Int, rival: String?, type: String? = null): JSONObject? {
        val f = repo.fieldMap(slot)
        val comp = f[K.COMPETITION]?.value ?: f[K.HUB_TITLE]?.value
        // O TIPO vem do jogo do relatório/tlog (não da tela aberta): Copa lê só o registro de Copa, Liga só o de Liga. Sem tipo informado (legado) vale o antigo.
        val tags = if (!type.isNullOrBlank()) listOf(when (type) { MatchIdentity.COPA -> "#copa"; MatchIdentity.BATALHA -> "#batalha"; else -> "" })
                   else listOf(typeTag(f), "").distinct()
        for (tag in tags) {
            val id = matchId(slot, comp.orEmpty() + tag, f[K.ROUND_TOTAL]?.value, round, rival)
            val (eid, since) = edInfo(repo, slot)
            val rec = repo.dao.plan(slot, kind(id))?.json?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { fits(it, eid, since) }
            if (rec != null) return carryFrom(rec, id, round, otherRecords(repo, slot))
        }
        val id = matchId(slot, comp.orEmpty() + tags.first(), f[K.ROUND_TOTAL]?.value, round, rival)
        // A leitura foi gravada quando o nome da competição estava sujo pelo OCR ("Brasileirãão", vazio) e o id (que leva o nome) não bate mais:
        // acha a MESMA partida pelo slot + rodada + rival + tipo (Liga/Copa/Batalha), na edição atual
        val others = otherRecords(repo, slot)
        for (tag in tags) fuzzyRecord(others, slot, round, rival, tag, comp.orEmpty())?.let { return carryFrom(it, id, round, others) }
        return carryFrom(null, id, round, others)
    }

    /**
     * Confirmação em 1 toque ("Joguei a sugerida inteira"): grava como MANUAL todos os campos da tática sugerida (plano `tactic` deste jogo).
     * Só vale se o plano é DESTE jogo (rodada e rival iguais aos lidos); senão não grava nada. Depois reavalia jogos já com resultado.
     * Devolve a mensagem para o usuário (sempre diz se gravou ou por que não).
     */
    suspend fun confirmSuggested(repo: Repo, slot: Int): String {
        val pe = repo.dao.plan(slot, "tactic") ?: return "Não há tática sugerida neste slot: nada foi confirmado."
        val plan = runCatching { JSONObject(pe.json) }.getOrNull() ?: return "Não há tática sugerida neste slot: nada foi confirmado."
        val f = repo.fieldMap(slot)
        // MESMA partida (edição, rodada, rival e horário) conferida AGORA, imediatamente antes de gravar (auditoria 544–566)
        val since = repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optLong("since", 0L) }.getOrNull() } ?: 0L
        if (since > 0L && pe.at < since) return "A tática sugerida é de uma edição anterior: nada foi confirmado."
        val round = f[K.ROUND]?.value?.filter { it.isDigit() }?.toIntOrNull() ?: return "Não li a rodada do jogo atual: nada foi confirmado."
        val planRound = plan.optInt("forRound", -1).takeIf { it > 0 } ?: return "A tática sugerida não diz a rodada: nada foi confirmado."
        if (round != planRound) return "A tática sugerida é da rodada $planRound e o jogo atual é a $round: nada foi confirmado."
        val rv = f[K.RIVAL_TEAM]?.value ?: return "Não li o rival do jogo atual: nada foi confirmado."
        val pr = plan.optString("rival")
        if (pr.isBlank() || pr == "?" || SlotMatcher.nameSim(Txt.key(rv), Txt.key(pr)) < 0.8) return "A tática sugerida é contra $pr e o rival atual é $rv: nada foi confirmado."
        val at = f[K.MATCH_AT]?.value?.toLongOrNull(); val pat = plan.optLong("matchAt", 0L)
        if (at != null && pat > 0 && kotlin.math.abs(at - pat) > 3 * 3600_000L) return "A tática sugerida é de outro horário de jogo: nada foi confirmado."
        val sug = suggestedFields(plan)
        val missing = CORE.filter { !sug.containsKey(it) }
        if (missing.isNotEmpty()) return "A tática sugerida não tem ${missing.joinToString { LABEL[it] ?: it }}: nada foi confirmado."
        record(repo, slot, sug, "manual")
        val fixed = runCatching { repairUnconfirmed(repo, slot) }.getOrDefault(0)
        runCatching { Diag.log("Tática jogada S$slot: você confirmou a sugerida inteira (${sug.size} campos)" + if (fixed > 0) "; $fixed jogo(s) já com resultado reavaliado(s)" else "") }
        return "✅ Confirmado: você jogou a tática sugerida inteira (${sug.size} campos)."
    }

    /**
     * Reavalia os logs da edição atual que ficaram "não confirmado"/parcial porque a leitura da tela de Tática foi gravada com o nome da competição sujo (id diferente).
     * Só MELHORA: o log só muda se agora a partida é achada e o veredito fica melhor (seguiu, ou alterou com todos os campos lidos). Idempotente; devolve quantos mudaram.
     */
    suspend fun repairUnconfirmed(repo: Repo, slot: Int): Int {
        var n = 0
        for (p in repo.dao.tacticLogs(slot)) {
            if (!p.kind.startsWith("tlog_R")) continue
            val t = runCatching { JSONObject(p.json) }.getOrNull() ?: continue
            if (t.isNull("result") || !t.has("usage") || fullyConfirmed(t)) continue
            val round = t.optInt("round", -1).takeIf { it > 0 } ?: continue
            val played = forLog(repo, slot, round, t.optString("rival").ifBlank { null }, t.optString("mtype").ifBlank { null }) ?: continue
            val copy = JSONObject(t.toString())
            val v = applyToLog(copy, played, emptyMap())
            if (v.usage == NAO || !v.fullApplied) continue
            repo.dao.putPlan(PlanEntity(slot, p.kind, copy.toString(), p.at)); n++
        }
        if (n > 0) runCatching { Diag.log("Tática jogada S$slot: $n jogo(s) reavaliado(s) com a leitura da tela de Tática achada pelo rival/rodada (nome da competição lido sujo)") }
        return n
    }

    private fun collapse(s: String) = Txt.key(s).replace(Regex("(.)\\1+"), "$1")

    /** Registro da MESMA partida gravado com outro nome de competição (OCR): mesmo slot, rodada, rival e tipo. Vários = o mais parecido na competição, depois o com mais campos. */
    internal fun fuzzyRecord(others: List<JSONObject>, slot: Int, round: Int, rival: String?, tag: String, comp: String): JSONObject? {
        val rk = Txt.key(rival ?: "").take(40)
        if (rk.isBlank()) return null
        val want = collapse(comp)
        val tk = Txt.key(tag)
        val cands = others.filter { r ->
            val parts = r.optString("id").split("|")
            if (parts.size < 5 || parts[0] != slot.toString() || parts[3] != round.toString() || parts[4] != rk) return@filter false
            val isTag = tk.isNotEmpty() && parts[1].endsWith(tk)
            val otherTag = listOf("copa", "batalha").any { t -> parts[1].endsWith(t) } && !isTag
            if (tk.isNotEmpty()) isTag else !otherTag
        }
        if (cands.isEmpty()) return null
        return cands.maxWithOrNull(compareBy<JSONObject> { if (collapse(it.optString("id").split("|")[1]) == want + tk) 1 else 0 }
            .thenBy { it.optJSONObject("fields")?.length() ?: 0 })
    }

    /** Atalho para testes de integração (chamada bloqueante de [forLog]). */
    fun forLogBlocking(repo: Repo, slot: Int, round: Int, rival: String?, type: String?): JSONObject? = kotlinx.coroutines.runBlocking { forLog(repo, slot, round, rival, type) }

    /** Campos LIDOS neste jogo (herdados da leitura anterior ficam de fora: valem só como "última conhecida", nunca como aplicação confirmada). */
    fun readNow(played: JSONObject?): Map<String, String> = FIELDS.mapNotNull { f -> cell(played, f)?.takeIf { !it.optBoolean("carried") }?.optString("v")?.takeIf { it.isNotBlank() }?.let { f to it } }.toMap()

    fun cell(played: JSONObject?, field: String): JSONObject? = played?.optJSONObject("fields")?.optJSONObject(field)

    // ------------------------------------------------------------------ classificação
    class Diff(val field: String, val suggested: String, val played: String)
    class Verdict(val usage: String, val diffs: List<Diff>, val unknown: List<String>, val compared: Int) {
        /** Configuração INTEIRA lida neste jogo (nenhum campo desconhecido): só então o resultado pode ser creditado à aplicada. */
        val fullApplied: Boolean get() = compared > 0 && unknown.isEmpty() && usage != NAO
        fun text(): String = when (usage) {
            SEGUIU -> "Seguiu a sugestão (todos os $compared campos confirmados)"
            ALTEROU -> "Alterou: " + diffs.joinToString("; ") { "${LABEL[it.field]} ${it.played} (sugerido ${it.suggested})" }
            else -> "Não confirmado: " + (if (unknown.isEmpty()) "sem campos para comparar" else "falta confirmar " + unknown.joinToString(", ") { LABEL[it] ?: it })
        }
    }

    /** Campos da sugestão que existem (têm valor legível). */
    fun suggestedFields(sug: JSONObject): Map<String, String> = FIELDS.mapNotNull { f -> norm(f, sug.opt(f)?.toString())?.let { f to it } }.toMap()

    /**
     * Compara a SUGESTÃO com o que foi jogado. [extra] = confirmações de outras fontes (ex.: formação lida no Resultado).
     * "alterou": uma divergência comprovada basta. "seguiu": todos os campos comparados confirmados e iguais. Senão "nao_confirmado".
     */
    fun classify(sug: JSONObject, played: JSONObject?, extra: Map<String, String> = emptyMap()): Verdict {
        val want = suggestedFields(sug)
        val diffs = ArrayList<Diff>(); val unknown = ArrayList<String>()
        for ((f, sv) in want) {
            val pv = cell(played, f)?.takeIf { !it.optBoolean("carried") }?.optString("v")?.takeIf { it.isNotBlank() } ?: extra[f]?.let { norm(f, it) }
            if (pv == null) { unknown.add(f); continue }
            if (!same(f, sv, pv)) diffs.add(Diff(f, sv, pv))
        }
        val usage = when {
            diffs.isNotEmpty() -> ALTEROU
            // crédito integral só com a formação sugerida E lida neste jogo (sugestão parcial nunca vira "seguiu")
            CORE.all { want.containsKey(it) } && unknown.isEmpty() -> SEGUIU
            else -> NAO
        }
        return Verdict(usage, diffs, unknown, want.size)
    }

    // ------------------------------------------------------------------ uso no tlog (aprendizado)
    /**
     * Uso registrado no jogo: o campo `usage` quando existe; registro ANTIGO (sem o campo) só conta como "alterou" se já tinha evidência de troca
     * (`deviated`); sem evidência nunca conta como "seguiu".
     */
    fun usageOf(log: JSONObject): String = when {
        log.has("usage") -> log.optString("usage")
        log.optBoolean("deviated", false) -> ALTEROU
        else -> NAO
    }

    /**
     * O resultado deste jogo pode ser atribuído à tática registrada? Registro novo "nao_confirmado" NÃO pode (a configuração jogada é desconhecida).
     * Registro antigo (sem `usage`) continua valendo como antes, para não apagar o histórico de aprendizado; ele só não conta como "seguiu".
     */
    fun attributable(log: JSONObject): Boolean = !(log.has("usage") && log.optString("usage") == NAO)

    /**
     * Pode ALIMENTAR o aprendizado (bonificar, punir ou vetar formação/estilo/slider)? Exige partida inequívoca (identidade `eid`+`cid`+`mtype`),
     * resultado confirmado e configuração jogada INTEIRA confirmada neste jogo. Legado sem `usage`, parcial, herdada de outro jogo e só sugerida
     * ficam de fora (continuam no total descritivo de resultados, via [attributable]).
     */
    fun learnable(log: JSONObject): Boolean =
        MatchIdentity.hasIdentity(log) && !log.isNull("result") && log.optString("result") in listOf("V", "E", "D") && fullyConfirmed(log) && !log.optBoolean("ambiguous", false)

    /** Motivo curto de exclusão do aprendizado (para o diagnóstico mostrar o denominador). null = entra. */
    fun excludedReason(log: JSONObject): String? = when {
        log.isNull("result") || log.optString("result") !in listOf("V", "E", "D") -> "sem resultado confirmado"
        !MatchIdentity.hasIdentity(log) -> "partida sem identidade confirmada"
        !log.has("usage") -> "registro legado (sem leitura da tática jogada)"
        usageOf(log) == NAO -> "tática jogada não confirmada"
        !fullyConfirmed(log) -> "configuração jogada só parcial"
        else -> null
    }

    /** Previsão registrada na geração só mede a SUGERIDA se o jogo foi "seguiu" (novo) ou é registro antigo sem usage (não conta como nada além do que já era). */
    fun confirmedOrLegacy(log: JSONObject): Boolean = !log.has("usage") || log.optString("usage") == SEGUIU

    /** Atribuição estrita (comparar sugerida × jogada): só "seguiu" ou "alterou" comprovados. */
    fun confirmed(log: JSONObject): Boolean = usageOf(log).let { it == SEGUIU || it == ALTEROU }

    /** Configuração aplicada INTEIRA confirmada (seguiu; ou alterou com todos os campos lidos neste jogo): condição para creditar resultado à aplicada em comparações. Divergência isolada não basta. */
    fun fullyConfirmed(log: JSONObject): Boolean = usageOf(log).let { it == SEGUIU || (it == ALTEROU && log.optBoolean("appliedFull", false)) }

    /**
     * Aplica a classificação ao tlog: guarda a sugestão original (`sug`) uma vez, o veredito (`usage`, `usageDiffs`, `usageUnknown`) e, quando alterou,
     * troca no registro a configuração pela JOGADA (mantendo `gen*` com a sugerida), como já fazia o aprendizado.
     */
    fun applyToLog(t: JSONObject, played: JSONObject?, extra: Map<String, String> = emptyMap()): Verdict {
        val sug = t.optJSONObject("sug") ?: JSONObject().also { s ->
            // a sugestão original é o que o app gerou: se o registro já foi trocado por uma versão anterior do app, usa os gen*
            for (f in FIELDS) {
                val gen = t.optString("gen" + f.replaceFirstChar { it.uppercase() }).takeIf { it.isNotBlank() }
                val cur = if (gen != null) gen else t.opt(f)?.toString()
                if (cur != null && cur != "null") s.put(f, cur)
            }
            t.put("sug", s)
        }
        val v = classify(sug, played, extra)
        t.put("usage", v.usage)
        t.put("appliedFull", v.fullApplied)
        t.put("usageDiffs", JSONArray(v.diffs.map { "${it.field}:${it.suggested}>${it.played}" }))
        t.put("usageUnknown", JSONArray(v.unknown))
        t.put("deviated", v.usage == ALTEROU)
        if (v.usage == ALTEROU) {
            for (d in v.diffs) {
                t.put("gen" + d.field.replaceFirstChar { it.uppercase() }, d.suggested)
                if (d.field in SLIDERS) t.put(d.field, d.played.toInt()) else t.put(d.field, d.played)
            }
        }
        return v
    }
}

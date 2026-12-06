package com.osmaicoach.collector

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.withLock

/**
 * "Jogo decisivo": segunda opinião da IA sobre a tática JÁ montada pelo app para ESTE jogo.
 * - snapshot da partida (rival + tática-base do MESMO jogo); sem tática-base do jogo: não consulta, diz o que falta;
 * - a IA devolve JSON (veredito + até 2 ajustes por campo); o app monta "atual → sugerido" com a SUA tática-base e valida cada campo
 *   (catálogo do OSM, 0–100 inteiros, desarme do árbitro, formação que o elenco monta, sem BC);
 * - resposta inválida/antiga NUNCA vira recomendação nem mostra texto bruto; só metadados sanitizados vão ao registro;
 * - nada é aplicado no OSM nem entra no aprendizado (sugestão ≠ tática jogada com resultado).
 */
object Decisive {
    enum class Kind { MANTENHA, AJUSTE, FALTA, INVALIDA, ANTIGA, ERRO }
    data class Change(val campo: String, val atual: String, val sugerido: String, val motivo: String)
    /**
     * Simulador do app (WinModel) para a tática atual × a sugerida, com UM contexto congelado. Três medidas SEPARADAS:
     * chance de vencer, pontos esperados (3·V + empate·valor) e chance de derrota. [notEvaluated] = campos que o simulador não usa.
     */
    data class Cmp(val baseW: Int, val baseD: Int, val baseL: Int, val basePts: Double, val newW: Int, val newD: Int, val newL: Int, val newPts: Double,
                   val notEvaluated: List<String> = emptyList()) {
        val delta get() = newPts - basePts
        val dW get() = newW - baseW
        val dL get() = newL - baseL
        val better get() = delta >= 0.05 && dW >= 0 && dL <= 0
        val worse get() = delta <= -0.05 && dW <= 0 && dL >= 0
        /** Medidas em conflito (ex.: vence mais, mas perde mais): depende do objetivo; não declara vencedor. */
        val mixed get() = !better && !worse && (kotlin.math.abs(delta) >= 0.05 || kotlin.math.abs(dW) >= 2 || kotlin.math.abs(dL) >= 2)
        val label get() = if (better) "MELHOR NO MODELO" else if (worse) "PIOR NO MODELO" else if (mixed) "DEPENDE DO OBJETIVO" else "PRATICAMENTE IGUAL"
        val objective get() = "Critério: pontos de liga esperados (3 por vitória + empate). Em Copa/Batalha o empate pode valer outra coisa; confira a chance de vencer e a de perder abaixo."
    }

    /** Campos que o simulador NÃO usa (mudar só isso não altera a previsão). */
    val NOT_MODELED = setOf("Defesas")

    /** Cópia do plano com os ajustes aplicados (formação nova recalcula a escalação com o elenco). Puro em relação ao banco. */
    fun withChanges(plan: JSONObject, changes: List<Change>, mine: List<PlayerEntity>): JSONObject? {
        val p = JSONObject(plan.toString())
        val byLabel = FIELDS.values.associate { it.second to it.first }
        for (c in changes) {
            val pk = byLabel[c.campo] ?: continue
            if (pk == "formation") {
                val (rows, _) = TacticEngine.lineup(Formations.base(c.sugerido), mine) ?: return null
                p.put("formation", c.sugerido); p.put("lineup", Director.lineupJson(rows))
            } else {
                val num = c.sugerido.trim().toIntOrNull()
                if (p.opt(pk) is Number && num != null) p.put(pk, num) else p.put(pk, c.sugerido)
            }
        }
        return p
    }

    /** Calcula, ANTES de mostrar, a comparação (mesmo modelo do app, um único contexto). null = sem dados ou nada avaliável. */
    suspend fun compare(repo: Repo, slot: Int, plan: JSONObject, changes: List<Change>, mine: List<PlayerEntity>): Cmp? {
        val skipped = changes.map { it.campo }.filter { it in NOT_MODELED }
        if (changes.all { it.campo in NOT_MODELED }) return null   // só campos fora do modelo: não há o que comparar
        val p2 = withChanges(plan, changes, mine) ?: return null
        val (a, b) = Director.winProbs(repo, slot, listOf(plan, p2)).let { it[0] to it[1] }
        if (a == null || b == null) return null
        return Cmp(a.win, a.draw, a.loss, a.points, b.win, b.draw, b.loss, b.points, skipped)
    }

    data class Result(
        val kind: Kind, val headline: String, val changes: List<Change> = emptyList(), val reason: String? = null, val risk: String? = null,
        val missing: String? = null, val by: String? = null, val rival: String? = null, val slot: Int = 0, val cmp: Cmp? = null,
        val mid: String? = null, val stamp: String? = null, val referee: String? = null, val ctx: String? = null
    ) {
        val ok get() = kind == Kind.MANTENHA || kind == Kind.AJUSTE
        fun copyText(): String = buildString {
            append(headline); reason?.let { append("\n").append(it) }
            for (c in changes) append("\n• ${c.campo}: ${c.atual} → ${c.sugerido} — ${c.motivo}")
            risk?.let { append("\nRisco: ").append(it) }; missing?.let { append("\nFalta: ").append(it) }
        }
    }

    private val inFlight = ConcurrentHashMap.newKeySet<Int>()
    private val BC_RX = Regex("boss ?coin|\\bbc\\b|amistoso|est[aá]gio|treino secreto|olheiro|venda instant|comprar|gastar", RegexOption.IGNORE_CASE)

    /** Campos que a IA pode ajustar → (chave no plano, rótulo do OSM). */
    private val FIELDS = linkedMapOf(
        "formacao" to ("formation" to "Formação"), "estilo_de_jogo" to ("playStyle" to "Estilo de jogo"), "pressao" to ("pressure" to "Pressão"),
        "estilo" to ("mentality" to "Estilo"), "temporizacao" to ("tempo" to "Temporização"), "marcacao" to ("marking" to "Marcação"),
        "fora_de_jogo" to ("offside" to "Fora-de-jogo"), "desarme" to ("tackle" to "Desarme"), "atacantes" to ("advAttack" to "Atacantes"),
        "meias" to ("advMid" to "Meias"), "defesas" to ("advDef" to "Defesas")
    )

    /** Só o que decide o jogo; sem idades, mercado, nicks de terceiros, outros slots ou identificadores. */
    fun slim(ctx: JSONObject): JSONObject {
        val o = JSONObject()
        for (k in listOf("regras_especiais_da_liga", "situacao_nas_regras", "batalha", "treino_secreto_rival", "elenco_rival_lido")) if (ctx.has(k)) o.put(k, ctx.get(k))
        ctx.optJSONObject("campos")?.let { c ->
            val f = JSONObject()
            for (k in c.keys()) { val kl = k.lowercase(); if (listOf("nick", "login", "account", "email", "token", "user").any { kl.contains(it) }) continue; f.put(k, c.get(k)) }
            o.put("campos", f)
        }
        ctx.optJSONArray("meu_elenco")?.let { a ->
            val out = JSONArray()
            for (i in 0 until a.length()) { val p = a.getJSONObject(i); out.put(JSONObject().put("nome", p.opt("nome")).put("pos", p.opt("pos")).put("forca", p.opt("forca")).put("treinando", p.opt("treinando"))) }
            o.put("meu_elenco", out)
        }
        return o
    }

    fun prompt(context: JSONObject, plan: JSONObject?, allowedTackles: List<String>, refereeNow: String?): String =
        "Você é o diretor técnico do OSM 26 (Online Soccer Manager). JOGO DECISIVO: o usuário não pode perder. Dê uma SEGUNDA OPINIÃO sobre a tática já montada, " +
            "usando SOMENTE os dados abaixo (\"NI\" = desconhecido). Responda APENAS um JSON, sem texto fora dele, neste formato: " +
            "{\"veredito\":\"MANTER\" ou \"AJUSTAR\",\"motivo_geral\":\"1 frase ancorada nos dados lidos\",\"ajustes\":[{\"campo\":\"<um de ${FIELDS.keys.joinToString("|")}>\",\"valor\":<novo valor>,\"motivo\":\"1 frase com o dado lido\"}],\"risco\":\"1 frase\"}. " +
            "No máximo 2 ajustes (só os que realmente aumentam a chance de vencer; se a tática já é boa, MANTER com ajustes vazio). Não repita o valor atual. " +
            "Valores EXATOS: formacao ${Formations.ALL}; estilo_de_jogo ${Osm.STYLES}; marcacao ${Osm.MARKING}; desarme ${Osm.TACKLES}; fora_de_jogo \"Sim\"/\"Não\"; " +
            "atacantes ${Osm.ATTACK}; meias ${Osm.MIDFIELD}; defesas ${Osm.DEFENSE}; pressao, estilo e temporizacao são INTEIROS de 0 a 100 (os 3 sliders do OSM: Pressão, Estilo, Temporização). " +
            "Desarme só entre $allowedTackles (árbitro ${refereeNow ?: "não lido"}). NUNCA sugira nada que gaste Boss Coins. " +
            "Só use jogadores/posições de meu_elenco. Não invente número, lesão, cartão, resultado nem porcentagem de vitória.\n\n" +
            "TÁTICA MONTADA PELO APP PARA ESTE JOGO: ${plan?.let { JSONObject().apply { for ((_, v) in FIELDS) put(v.first, it.opt(v.first)) } } ?: "NI"}\n\nDADOS LIDOS: $context"

    private fun key(s: String?) = Txt.key(s ?: "")

    /** Impressão digital da tática-base (todos os campos que a consulta enxerga + escalação + rival + horário). */
    fun stamp(plan: JSONObject): String = (FIELDS.values.joinToString("|") { plan.opt(it.first)?.toString() ?: "" } + "#" + (plan.opt("lineup")?.toString() ?: "") + "#" +
        Txt.key(plan.optString("rival")) + "#" + plan.optLong("matchAt", 0L)).hashCode().toString()

    /**
     * Leitura crítica do jogo no momento da consulta: horário OBSERVADO (K.MATCH_AT), rival, árbitro, competição, rodada e edição.
     * Qualquer mudança invalida a resposta (antes de mostrar e antes de gravar), mesmo com o mesmo plano salvo.
     */
    suspend fun readCtx(repo: Repo, slot: Int, f: Map<String, StoredField>): String {
        val ed = repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optString("id") }.getOrNull() } ?: ""
        // formação, estilo e força do rival entram: mudar qualquer um invalida o comparativo
        val rv = listOf(K.RIVAL_FORMATION, K.RIVAL_STRENGTH, K.RIVAL_PLAN).joinToString("~") { key(f[it]?.value) }
        return listOf(f[K.MATCH_AT]?.value ?: "", key(f[K.RIVAL_TEAM]?.value), key(Director.refereeNow(f)), key(f[K.COMPETITION]?.value), f[K.ROUND]?.value ?: "", ed, rv).joinToString("|")
    }

    private val applyLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun planFor(repo: Repo, slot: Int, f: Map<String, StoredField>): JSONObject? {
        val pe = repo.dao.plan(slot, "tactic") ?: return null
        val plan = runCatching { JSONObject(pe.json) }.getOrNull() ?: return null
        // mesma edição: plano gerado ANTES do início da edição atual é de outra edição
        val since = repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optLong("since", 0L) }.getOrNull() } ?: 0L
        if (since > 0L && pe.at < since) return null
        // mesma partida: a rodada do plano precisa ser a rodada lida agora (plano da J23 não serve na J24 contra o mesmo rival)
        val roundNow = f[K.ROUND]?.value?.toIntOrNull()
        if (roundNow != null && plan.has("forRound") && !plan.isNull("forRound") && plan.optInt("forRound", -1) != roundNow) return null
        val rival = f[K.RIVAL_TEAM]?.value
        if (rival != null && key(plan.optString("rival")) != key(rival)) return null      // plano do rival anterior não vale
        val at = f[K.MATCH_AT]?.value?.toLongOrNull(); val pat = plan.optLong("matchAt", 0L)
        if (at != null && pat > 0 && kotlin.math.abs(at - pat) > 3 * 3600_000L) return null // horário do jogo diferente: outro jogo
        return plan
    }

    private fun int100(v: Any?): Int? = when (v) {
        is Int -> v; is Long -> v.takeIf { it in 0L..100L }?.toInt()
        is Double -> v.takeIf { it == Math.floor(it) }?.toInt()
        is String -> v.trim().toIntOrNull()
        else -> null
    }?.takeIf { it in 0..100 }

    /** Valida um ajuste; devolve o valor canônico ou null. */
    fun validValue(campo: String, v: Any?, allowedTackles: List<String>, playable: (String) -> Boolean): String? {
        val s = (v as? String)?.trim()
        fun exact(list: List<String>) = s?.let { x -> list.firstOrNull { Txt.norm(it) == Txt.norm(x) } }
        return when (campo) {
            "formacao" -> Formations.canonical(s)?.takeIf { it in Formations.ALL }?.takeIf { f -> playable(Formations.base(f)) }
            "estilo_de_jogo" -> exact(Osm.STYLES)
            "marcacao" -> exact(Osm.MARKING)
            "desarme" -> exact(Osm.TACKLES)?.takeIf { it in allowedTackles }
            "fora_de_jogo" -> exact(listOf("Sim", "Não"))
            "atacantes" -> exact(Osm.ATTACK); "meias" -> exact(Osm.MIDFIELD); "defesas" -> exact(Osm.DEFENSE)
            "pressao", "estilo", "temporizacao" -> int100(v)?.toString()
            else -> null
        }
    }

    /** Valida a resposta contra a tática-base. Puro (testável): `squadOk` diz se a formação é montável. */
    fun evaluate(raw: String?, plan: JSONObject, allowedTackles: List<String>, rival: String?, slot: Int, by: String?, validate: (String, Any?) -> String?): Result {
        val j = AiClient.parseJson(raw) ?: return Result(Kind.INVALIDA, "A IA não respondeu no formato esperado", rival = rival, by = by, slot = slot, reason = "Nada foi aplicado nem guardado como recomendação.")
        val ver = Txt.norm(j.optString("veredito"))
        if (ver != "manter" && ver != "ajustar") return Result(Kind.INVALIDA, "Resposta da IA sem veredito válido", rival = rival, by = by, slot = slot, reason = "Nada foi aplicado.")
        val reason = j.optString("motivo_geral").trim().takeIf { it.isNotBlank() }?.take(220)
        val risk = j.optString("risco").trim().takeIf { it.isNotBlank() }?.take(220)
        if (listOfNotNull(reason, risk).any { BC_RX.containsMatchIn(it) }) return Result(Kind.INVALIDA, "A IA sugeriu algo que gasta Boss Coins: descartado", rival = rival, by = by, slot = slot)
        val arr = j.optJSONArray("ajustes") ?: JSONArray()
        if (arr.length() > 2) return Result(Kind.INVALIDA, "A IA devolveu ajustes demais (máximo 2): descartado", rival = rival, by = by, slot = slot)
        val changes = ArrayList<Change>()
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: return Result(Kind.INVALIDA, "Ajuste ${i + 1} em formato inválido", rival = rival, by = by, slot = slot)
            val campo = a.optString("campo").trim().lowercase()
            val (pk, label) = FIELDS[campo] ?: return Result(Kind.INVALIDA, "Campo desconhecido no ajuste ${i + 1}", rival = rival, by = by, slot = slot)
            val novo = validate(campo, a.opt("valor")) ?: return Result(Kind.INVALIDA, "Valor inválido para $label (fora do catálogo, da faixa 0–100, do árbitro ou do elenco)", rival = rival, by = by, slot = slot)
            val motivo = a.optString("motivo").trim().take(200)
            if (motivo.isBlank() || BC_RX.containsMatchIn(motivo)) return Result(Kind.INVALIDA, "Ajuste de $label sem motivo válido", rival = rival, by = by, slot = slot)
            val atual = plan.opt(pk)?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: "NI"
            if (Txt.norm(atual) == Txt.norm(novo)) continue          // não muda nada
            if (changes.any { it.campo == label }) continue
            changes.add(Change(label, atual, novo, motivo))
        }
        return if (ver == "manter" || changes.isEmpty()) Result(Kind.MANTENHA, "Mantenha a tática montada", reason = reason, risk = risk, rival = rival, by = by, slot = slot)
        else Result(Kind.AJUSTE, "Ajuste ${changes.size} ${if (changes.size == 1) "ponto" else "pontos"}", changes, reason, risk, rival = rival, by = by, slot = slot)
    }

    suspend fun ask(ctx: Context, slot: Int): Result {
        if (!AiClient.hasAnyKey(ctx)) return Result(Kind.FALTA, "Falta configurar a IA", missing = "Coloque uma chave de IA em Ajustes → IA.", slot = slot)
        if (!inFlight.add(slot)) return Result(Kind.FALTA, "Já tem uma consulta em andamento neste slot", missing = "Aguarde a resposta.", slot = slot)
        try {
            val repo = Repo(ctx)
            val f = repo.fieldMap(slot)
            val rival = f[K.RIVAL_TEAM]?.value?.takeIf { FieldMerge.known(it) }
            if (rival == null) return Result(Kind.FALTA, "Falta ler o rival", missing = "Abra o Pré-jogo (ou a Análise do rival) deste slot no OSM.", slot = slot)
            val plan = planFor(repo, slot, f)
                ?: return Result(Kind.FALTA, "Falta a tática deste jogo", rival = rival, slot = slot, missing = "O app ainda não gerou a tática para $rival. Toque em ⚡ Gerar tática e depois peça a segunda opinião.")
            val referee = Director.refereeNow(f)
            val allowed = Osm.allowedTackles(referee)
            val mid = PlayedTactic.matchId(slot, f)
            val ctx0 = readCtx(repo, slot, f)
            val p = prompt(slim(Director.context(repo, slot)), plan, allowed, referee)
            val r = runCatching { AiClient.ask(ctx, p, null, 90000L) }.getOrNull()
            if (r == null || !r.ok || r.text.isNullOrBlank()) return Result(Kind.ERRO, "A IA não respondeu", rival = rival, slot = slot, reason = "Sem resposta agora (limite, rede ou tempo). A tática montada não mudou.")
            // revalida: a partida/tática mudou enquanto a IA respondia?
            val f2 = repo.fieldMap(slot)
            val plan2 = planFor(repo, slot, f2)
            if (PlayedTactic.matchId(slot, f2) != mid || plan2 == null || stamp(plan2) != stamp(plan) || plan2.optInt("pressure", -1) != plan.optInt("pressure", -1) || plan2.optInt("mentality", -1) != plan.optInt("mentality", -1) || plan2.optInt("tempo", -1) != plan.optInt("tempo", -1) || readCtx(repo, slot, f2) != ctx0)
                return Result(Kind.ANTIGA, "A resposta chegou depois de o jogo ou a tática mudar", rival = rival, slot = slot, reason = "Descartada: peça de novo para o jogo atual.")
            val mine = repo.dao.playersOf(slot).filter { it.owner == "MY" }
            var res = evaluate(r.text, plan, allowed, rival, slot, r.by) { campo, v -> validValue(campo, v, allowed) { b -> TacticEngine.lineup(b, mine) != null } }
            if (res.kind == Kind.AJUSTE) res = res.copy(cmp = runCatching { compare(repo, slot, plan, res.changes, mine) }.getOrNull())
            res = res.copy(mid = mid, stamp = stamp(plan), referee = referee, ctx = ctx0)
            runCatching { record(repo, slot, mid, rival, res, r.text.length) }
            return res
        } finally { inFlight.remove(slot) }
    }

    /** Registro (plano "decisive", últimos 12): só recomendação VALIDADA entra com texto; inválida/antiga = metadados sanitizados. Não alimenta o aprendizado. */
    private suspend fun record(repo: Repo, slot: Int, matchId: String, rival: String, res: Result, rawLen: Int) {
        val old = repo.dao.plan(slot, "decisive")?.json?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
        val e = JSONObject().put("at", System.currentTimeMillis()).put("mid", matchId).put("rival", rival).put("ai", res.by ?: "").put("estado", res.kind.name)
        if (res.ok) {
            e.put("titulo", res.headline).put("motivo", res.reason ?: "").put("risco", res.risk ?: "")
            val ch = JSONArray(); res.changes.forEach { ch.put(JSONObject().put("campo", it.campo).put("atual", it.atual).put("sugerido", it.sugerido).put("motivo", it.motivo)) }
            e.put("ajustes", ch)
            res.cmp?.let { c -> e.put("simulador", JSONObject().put("pts_atual", c.basePts).put("pts_sugerido", c.newPts).put("veredito", c.label)) }
        } else e.put("motivo_descarte", res.headline).put("tamanho_resposta", rawLen)
        val all = (0 until old.length()).map { old.getJSONObject(it) } + e
        val out = JSONArray(); all.takeLast(12).forEach { out.put(it) }
        repo.dao.putPlan(PlanEntity(slot, "decisive", out.toString(), System.currentTimeMillis()))
        Diag.log("Jogo decisivo S$slot: ${res.kind.name} (${res.headline}) • IA ${res.by ?: "?"}")
    }

    /**
     * "Usar no app": grava os ajustes VALIDADOS no plano `tactic` do app (a tática que o app recomenda), guardando o valor anterior em `decisive.prev`.
     * Só se o plano ainda é o da consulta (valor atual de cada campo igual ao mostrado). NÃO mexe no OSM (você muda lá à mão), não gasta BC e não vira
     * aprendizado: só vale como "jogada" se a leitura do OSM confirmar. Formação nova recalcula a escalação com o elenco.
     */
    suspend fun applyToPlan(ctx: Context, r: Result): String = applyLock.withLock {
        if (r.kind != Kind.AJUSTE || r.changes.isEmpty()) return@withLock "Nada a aplicar."
        val repo = Repo(ctx)
        val f = repo.fieldMap(r.slot)
        val stale = "O jogo ou o plano mudou: peça o Jogo decisivo de novo. Nada foi gravado."
        if (r.mid == null || r.stamp == null || r.ctx == null) return@withLock stale
        if (readCtx(repo, r.slot, f) != r.ctx) return@withLock "A leitura do jogo mudou (horário, rival, árbitro, competição ou edição) desde a consulta. Peça de novo. Nada foi gravado."
        if (PlayedTactic.matchId(r.slot, f) != r.mid) return@withLock stale                       // outro jogo (rival, rodada, horário, competição)
        val rivalNow = f[K.RIVAL_TEAM]?.value
        if (r.rival != null && key(rivalNow) != key(r.rival)) return@withLock stale
        val plan = planFor(repo, r.slot, f) ?: return@withLock stale
        if (stamp(plan) != r.stamp) return@withLock "A tática do app mudou desde a consulta. Peça de novo. Nada foi gravado."
        val refereeNow = Director.refereeNow(f)
        if (key(refereeNow) != key(r.referee)) return@withLock "O árbitro lido mudou desde a consulta. Peça de novo. Nada foi gravado."
        val allowed = Osm.allowedTackles(refereeNow)
        val mine = repo.dao.playersOf(r.slot).filter { it.owner == "MY" }
        val byLabel = FIELDS.entries.associate { it.value.second to (it.key to it.value.first) }
        for (c in r.changes) {                                                                       // revalida cada valor com o estado ATUAL
            val (campo, pk) = byLabel[c.campo] ?: return@withLock "Campo desconhecido (${c.campo}). Nada foi gravado."
            if (validValue(campo, c.sugerido, allowed) { b -> TacticEngine.lineup(b, mine) != null } == null) return@withLock "O valor de ${c.campo} deixou de ser válido (árbitro/elenco). Nada foi gravado."
            val cur = plan.opt(pk)?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: "NI"
            if (Txt.norm(cur) != Txt.norm(c.atual)) return@withLock "A tática do app mudou desde a consulta (${c.campo}: agora $cur). Peça de novo. Nada foi gravado."
        }
        val p2 = withChanges(plan, r.changes, mine) ?: return@withLock "Não consegui montar a escalação dessa formação com o elenco atual. Nada foi alterado."
        val prev = JSONObject(); val done = ArrayList<String>()
        for (c in r.changes) { val pk = byLabel[c.campo]?.second ?: continue; prev.put(pk, plan.opt(pk) ?: JSONObject.NULL); done.add("${c.campo}: ${c.atual} → ${c.sugerido}") }
        if (r.changes.any { it.campo == "Formação" }) prev.put("lineup", plan.opt("lineup") ?: JSONObject.NULL)
        p2.put("decisive", JSONObject().put("at", System.currentTimeMillis()).put("by", r.by ?: JSONObject.NULL).put("prev", prev).put("fields", JSONArray(done))
            .put("mid", r.mid).put("manual", r.cmp == null || !r.cmp.better)
            .put("sim", r.cmp?.let { JSONObject().put("pts_atual", it.basePts).put("pts_sugerido", it.newPts).put("veredito", it.label) } ?: JSONObject.NULL))
        repo.dao.putPlan(PlanEntity(r.slot, "tactic", p2.toString(), System.currentTimeMillis()))
        UiBus.bump()
        Diag.log("Jogo decisivo S${r.slot}: aplicado no app (${done.joinToString("; ")})" + if (r.cmp == null || !r.cmp.better) " [decisão manual]" else "")
        "✅ Tática do app atualizada: " + done.joinToString("; ") + ". Veja na aba Tática e mude no OSM à mão. Só conta como jogada se a leitura do OSM confirmar."
    }

    fun history(j: String?): List<String> = runCatching {
        val a = JSONArray(j ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map { e ->
            val d = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("pt", "BR")).format(java.util.Date(e.optLong("at")))
            val ch = e.optJSONArray("ajustes")?.let { x -> (0 until x.length()).joinToString("; ") { i -> x.getJSONObject(i).let { c -> "${c.optString("campo")} ${c.optString("atual")}→${c.optString("sugerido")}" } } }
            "$d vs ${e.optString("rival")} [${e.optString("estado")}] ${ch ?: e.optString("motivo_descarte")}"
        }
    }.getOrDefault(emptyList())
}

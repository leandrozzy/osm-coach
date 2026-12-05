package com.osmaicoach.collector

import android.content.Context
import org.json.JSONObject

/**
 * "Jogo decisivo": manda à IA (a que o usuário já configurou) tudo que o app LEU do rival e do meu time + a tática montada pelo app
 * e devolve sugestões de ajuste em texto. NUNCA aplica nada, não grava tática e não gasta BC; o usuário decide e muda no OSM.
 */
object Decisive {
    data class Result(val ok: Boolean, val text: String, val note: String? = null)

    fun prompt(context: JSONObject, plan: JSONObject?, allowedTackles: List<String>, refereeNow: String?): String =
        "Você é o diretor técnico do OSM 26 (Online Soccer Manager). Este é um JOGO DECISIVO: o usuário não pode perder. " +
            "Use SOMENTE os dados abaixo (\"NI\" = desconhecido: não presuma nada). Analise o rival e o meu time e a TÁTICA JÁ MONTADA pelo app " +
            "e diga em português do Brasil, curto (máx. 10 linhas), o que ajustar para aumentar a chance de VENCER. " +
            "Formato: 1) Veredito em 1 linha (manter a tática ou ajustar); 2) até 5 ajustes no formato \"campo: valor atual → valor sugerido — motivo\"; " +
            "3) 1 risco principal e como reduzi-lo. " +
            "Regras: nomes EXATOS do OSM — formações ${Formations.ALL}; estilo de jogo ${Osm.STYLES}; marcação ${Osm.MARKING}; desarme ${Osm.TACKLES}; " +
            "os 3 sliders são Pressão, Estilo e Temporização (números de 0 a 100). " +
            "Desarme só entre $allowedTackles (árbitro ${refereeNow ?: "não lido"}: azul Agressivo ou Extremo, verde Extremo, amarelo Normal, laranja/vermelho Cuidadoso). " +
            "NUNCA sugira nada que gaste Boss Coins (amistoso, estágio, treino secreto, olheiro, venda instantânea). " +
            "Só sugira jogadores/posições que existem em meu_elenco. Não invente número, lesão, cartão nem resultado. Se faltar dado para decidir, diga o que falta ler. " +
            "Não repita a tática inteira: só o que muda.\n\n" +
            "TÁTICA MONTADA PELO APP: ${plan?.toString() ?: "NI (ainda não gerada)"}\n\nDADOS LIDOS: $context"

    /** Guarda o pedido (plano "decisive" do slot, últimos 12) e registra no log: entra no diagnóstico (Export lê todos os planos) e no relatório do motor. */
    private suspend fun record(repo: Repo, slot: Int, f: Map<String, StoredField>, plan: JSONObject?, text: String, by: String?) {
        val old = repo.dao.plan(slot, "decisive")?.json?.let { runCatching { org.json.JSONArray(it) }.getOrNull() } ?: org.json.JSONArray()
        val e = JSONObject().put("at", System.currentTimeMillis()).put("rival", f[K.RIVAL_TEAM]?.value ?: "").put("round", f[K.ROUND_DONE]?.value ?: "")
            .put("ai", by ?: "").put("plan", plan?.let { JSONObject().put("formation", it.optString("formation")).put("playStyle", it.optString("playStyle")).put("tackle", it.optString("tackle")) } ?: JSONObject.NULL)
            .put("resposta", text.take(4000))
        val out = org.json.JSONArray(); val all = (0 until old.length()).map { old.getJSONObject(it) } + e
        all.takeLast(12).forEach { out.put(it) }
        repo.dao.putPlan(PlanEntity(slot, "decisive", out.toString(), System.currentTimeMillis()))
        Diag.log("Jogo decisivo S$slot: IA ${by ?: "?"} respondeu (${text.length} caracteres) sobre ${f[K.RIVAL_TEAM]?.value ?: "rival ?"}")
    }

    fun history(j: String?): List<String> = runCatching {
        val a = org.json.JSONArray(j ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map { e ->
            val d = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("pt", "BR")).format(java.util.Date(e.optLong("at")))
            "$d vs ${e.optString("rival")} (IA ${e.optString("ai")}): " + e.optString("resposta").replace("\n", " ").take(300)
        }
    }.getOrDefault(emptyList())

    suspend fun ask(ctx: Context, slot: Int): Result {
        if (!AiClient.hasAnyKey(ctx)) return Result(false, "", "Nenhuma IA configurada. Coloque uma chave em Ajustes → IA.")
        val repo = Repo(ctx)
        val f = repo.fieldMap(slot)
        if (f[K.RIVAL_TEAM] == null && f[K.RIVAL_FORMATION] == null) return Result(false, "", "Falta ler o rival (Pré-jogo ou Análise do rival) neste slot.")
        val referee = Director.refereeNow(f)
        val plan = repo.dao.plan(slot, "tactic")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val p = prompt(Director.context(repo, slot), plan, Osm.allowedTackles(referee), referee)
        val r = runCatching { AiClient.ask(ctx, p, null, 90000L) }.getOrNull() ?: return Result(false, "", "A IA não respondeu.")
        if (!r.ok || r.text.isNullOrBlank()) return Result(false, "", r.error ?: "A IA não respondeu.")
        runCatching { record(repo, slot, f, plan, r.text.trim(), r.by) }
        val note = if (plan == null) "O app ainda não gerou a tática deste jogo: a IA analisou só os dados lidos." else null
        return Result(true, r.text.trim(), listOfNotNull(note, r.by?.let { "Resposta de $it." }).joinToString(" ").ifBlank { null })
    }
}

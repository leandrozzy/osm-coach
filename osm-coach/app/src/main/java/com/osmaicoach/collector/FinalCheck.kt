package com.osmaicoach.collector

import org.json.JSONObject

/**
 * Checagem final do rival HUMANO perto do jogo (plano `finalcheck` por slot): guarda o que estava lido quando a janela abriu, pede o Relatório
 * do analista e, ao ler de novo, compara campo a campo e diz só o que mudou ("Mantenha" se nada mudou). A tática é regerada pelo `autoTactic`
 * (mesma assinatura `TacticDecision.SIG_KEYS`); aqui só se compara e se avisa. Treino secreto = relatório escondido (usa a previsão pelo apelido).
 */
object FinalCheck {
    val FIELDS = listOf(
        K.RIVAL_FORMATION to "formação", K.RIVAL_PLAN to "estilo de jogo", K.RIVAL_MARKING to "marcação", K.RIVAL_OFFSIDE to "fora-de-jogo", K.RIVAL_TACKLE to "desarme",
        K.RIVAL_PRESSURE to "pressão", K.RIVAL_MENTALITY to "estilo (controle)", K.RIVAL_TEMPO to "temporização"
    )
    /** Janela: do aviso "pre" do humano (12 min) até o jogo; abre um pouco antes para dar tempo de abrir o Relatório. */
    const val OPEN_MIN = 25L

    class Change(val label: String, val before: String, val after: String)
    class State(val kind: Kind, val title: String, val detail: String, val changes: List<Change> = emptyList())
    enum class Kind { ASK, SAME, CHANGED, SECRET }

    /** Compara o snapshot guardado com o que está lido agora. Slider muda só com diferença > 5. Campo ausente de um dos lados não conta como mudança. */
    fun diff(before: Map<String, String>, now: Map<String, String>): List<Change> = FIELDS.mapNotNull { (k, label) ->
        val b = before[k]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val a = now[k]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val sl = k in setOf(K.RIVAL_PRESSURE, K.RIVAL_MENTALITY, K.RIVAL_TEMPO)
        val differs = if (sl) { val x = b.toIntOrNull(); val y = a.toIntOrNull(); x != null && y != null && Math.abs(x - y) > PlayedTactic.SLIDER_TOL } else Txt.key(a) != Txt.key(b)
        if (differs) Change(label, b, a) else null
    }

    fun inWindow(matchAt: Long?, now: Long): Boolean = matchAt != null && now >= matchAt - OPEN_MIN * 60_000L && now < matchAt

    /** Estado da checagem (null = fora da janela, rival não é humano ou sem horário). Cria o snapshot na 1ª chamada da janela. */
    suspend fun state(repo: Repo, slot: Int, now: Long = System.currentTimeMillis()): State? {
        val f = repo.fieldMap(slot)
        if (f[K.RIVAL_HUMAN]?.value != "Sim") return null
        val matchAt = f[K.MATCH_AT]?.value?.toLongOrNull()
        if (!inWindow(matchAt, now)) return null
        val cur = FIELDS.mapNotNull { (k, _) -> f[k]?.value?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
        var snap = repo.dao.plan(slot, "finalcheck")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optLong("matchAt") == matchAt }
        if (snap == null) {
            snap = JSONObject().put("matchAt", matchAt).put("at", now).put("snap", JSONObject(cur as Map<*, *>))
            repo.dao.putPlan(PlanEntity(slot, "finalcheck", snap.toString(), now))
            Diag.log("Checagem final S$slot: leitura do rival guardada (${cur.size} campos) para comparar com o Relatório")
        }
        val snapAt = snap.optLong("at")
        val before = snap.optJSONObject("snap")?.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }.orEmpty()
        val sw = RivalPredict.of(repo.rivalProfile(slot)?.json?.let { runCatching { JSONObject(it) }.getOrNull() })?.switchRate
        val swNote = if (sw != null && sw >= 30) " Este apelido costuma trocar a tática perto do jogo ($sw% das vezes)." else ""
        if (f[K.RIVAL_SECRET]?.value == "Sim") {
            val g = RivalPredict.of(repo.rivalProfile(slot)?.json?.let { runCatching { JSONObject(it) }.getOrNull() })?.guesses?.firstOrNull()
            return State(Kind.SECRET, "🔒 Relatório do rival escondido (treino secreto)",
                "Não dá para conferir a troca.${g?.let { " Pelo histórico do apelido, o mais provável é ${it.formation}${it.style?.let { s -> " • $s" } ?: ""} (${it.share}%)." } ?: ""}$swNote")
        }
        // leitura nova = o Relatório foi lido DEPOIS do snapshot (alguma das leituras do rival foi atualizada)
        val read = FIELDS.any { (k, _) -> (f[k]?.updatedAt ?: 0L) > snapAt }
        if (!read) return State(Kind.ASK, "🔎 Checagem final do rival", "Abra Analista de Dados → Relatório do rival: ele pode ter trocado a tática agora.$swNote")
        val ch = diff(before, cur)
        return if (ch.isEmpty()) State(Kind.SAME, "✅ Rival igual: mantenha a tática", "O Relatório lido agora bate com a leitura de antes.")
        else State(Kind.CHANGED, "⚠ O rival mudou: " + ch.joinToString("; ") { "${it.label} ${it.before} → ${it.after}" },
            "A tática é gerada de novo sozinha; confira abaixo só o que muda (\"troque X para Y\").", ch)
    }

    fun hint(s: State): Playbook.Tip = Playbook.Tip(when (s.kind) { Kind.ASK -> "🔎"; Kind.SAME -> "✅"; Kind.SECRET -> "🔒"; Kind.CHANGED -> "⚠" }, s.title, s.detail,
        when (s.kind) { Kind.CHANGED -> 96; Kind.ASK -> 95; else -> 30 }, 4)
}

package com.osmaicoach.collector

import org.json.JSONObject

/**
 * UMA regra para "esta competição acabou" (77ª rodada). Reconhecer a tela NÃO dá permissão para encerrar:
 * exige (1) evidência POSITIVA de fim, (2) identidade do slot E da edição, (3) nenhuma prova de jogo futuro.
 * Tela herdada, último slot aberto e último resumo visto não provam nada.
 */
object SeasonGate {
    /** NAME = o nome do meu time (ou único slot) aparece na tela; SESSION = tela sem nome ligada a um fluxo já provado por NAME. */
    enum class Proof { NAME, SESSION }

    /** Fluxo confirmado: slot + edição provados por uma tela com nome. Invalida ao trocar de slot/edição, central, pré-jogo. */
    data class Session(val slot: Int, val eid: String, val at: Long)

    const val SESSION_MS = 180_000L

    /** Evidência positiva de fim. Classificação, diretoria, "classificação final", "nova época", "esta liga termina" NÃO bastam. */
    fun endEvidence(text: String): Boolean {
        val t = Txt.norm(text)
        return t.contains("epoca acabou") || t.contains("ultimo jogo ja foi realizado") ||
            (t.contains("a gozar") && t.contains("jogadores")) ||
            // resumo final real (print): campeão coroado + botão "Nova época" juntos; nenhum dos dois sozinho basta
            (t.contains("campeao da liga") && t.contains("nova epoca"))
    }

    /** Capturas antigas não provam a edição na qual foram gravadas: o fim e a diretoria são só do fluxo ao vivo. */
    fun canApplyReplayFrame(type: ScreenType, text: String): Boolean =
        type != ScreenType.OTHER_OSM || !SeasonScreens.isSeasonScreen(text)

    /** Atribuição que veio da sessão (não de evidência da própria tela). */
    fun inherited(reason: String): Boolean = reason.startsWith("herdado") || reason == "ignorada" || reason == "sem slot"

    /** Edição atual SEM criar (leitura não escreve). */
    suspend fun peekEdition(repo: Repo, slot: Int): String? =
        repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optString("id") }.getOrNull() }?.takeIf { it.isNotBlank() }

    /**
     * Slot da tela de fim de temporada. O NOME manda: se um único slot casa, é ele (mesmo que a navegação esteja noutro slot);
     * nomes de mais de um slot = ambíguo; atribuição de evidência outra que o nome = conflito (nada). Sem nome, só vale
     * uma sessão provada, da mesma edição, recente. Sem prova devolve null (nada é gravado).
     */
    suspend fun resolve(
        repo: Repo, byName: List<Int>, asgSlot: Int?, asgReason: String, session: Session?, now: Long
    ): Pair<Int, Proof>? {
        if (byName.size > 1) return null
        if (byName.size == 1) {
            val n = byName[0]
            if (asgSlot != null && asgSlot != n && !inherited(asgReason)) return null
            return n to Proof.NAME
        }
        val s = session ?: return null
        if (now - s.at > SESSION_MS) return null
        if (asgSlot != null && asgSlot != s.slot && !inherited(asgReason)) return null
        if (peekEdition(repo, s.slot) != s.eid) return null
        return s.slot to Proof.SESSION
    }

    /** Motivo (texto) pelo qual o fim NÃO pode valer, ou null se nada contradiz. Prova de jogo futuro/rodada pendente da MESMA edição. */
    fun contradiction(f: Map<String, StoredField>, ms: List<MatchEntity>, now: Long): String? {
        val total = f[K.ROUND_TOTAL]?.value?.toIntOrNull()
        val fut = ms.firstOrNull { m ->
            m.result == null && !Fixtures.void(m, ms, now) && (total == null || (m.round ?: 0) <= total) &&
                !Fixtures.started(m, now) && Fixtures.kickoff(m) != null
        }
        if (fut != null) return "há jogo futuro no calendário (rodada ${fut.round ?: "?"})"
        val at = f[K.MATCH_AT]?.value?.toLongOrNull()
        if (at != null && at > now - 3L * 3600000L) return "horário do próximo jogo conhecido"
        val done = f[K.ROUND_DONE]?.value?.toIntOrNull()
        val next = f[K.ROUND]?.value?.toIntOrNull()
        if (total != null && total > 0 && done != null && done < total && next != null && next in 1..total)
            return "rodada $next de $total ainda pendente (central $done/$total)"
        return null
    }

    /** O marcador legado `season.over` manda? Não manda se é de outra edição ou se há prova de jogo futuro. */
    fun legacyOverValid(season: JSONObject?, eidNow: String?, f: Map<String, StoredField>, ms: List<MatchEntity>, now: Long): Boolean {
        if (season == null || !season.optBoolean("over")) return false
        val oe = season.optString("overEid")
        if (oe.isNotBlank() && eidNow != null && oe != eidNow) return false
        return contradiction(f, ms, now) == null
    }
}

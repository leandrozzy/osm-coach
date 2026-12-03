package com.osmaicoach.collector

import org.json.JSONObject

/**
 * Identidade ÚNICA da partida para Calendário, Resultado, tática aplicada, Gráficos e Artes: slot + edição (competição + total de
 * rodadas) + tipo (Liga/Copa/Batalha) + rodada + rival. Liga e Copa podem ter a mesma rodada e o mesmo rival: o tipo separa.
 * Log antigo (sem `mtype`) só vincula a uma partida quando NÃO há ambiguidade; se houver, fica de fora das comparações que
 * exigem vínculo confirmado (o dado continua guardado).
 */
object MatchIdentity {
    const val LIGA = "Liga"; const val COPA = "Copa"; const val BATALHA = "Batalha"

    fun type(f: Map<String, StoredField>): String = when (f[K.COMP_TYPE]?.value) { "Copa" -> COPA; "Batalha" -> BATALHA; else -> LIGA }

    /** Carimba o log de tática com a identidade do jogo (campos novos: `mtype`, `mid`). */
    fun stamp(log: JSONObject, slot: Int, f: Map<String, StoredField>, round: Int?, rival: String?): JSONObject {
        log.put("mtype", type(f))
        log.put("mid", PlayedTactic.matchId(slot, f.toMutableMap().also { m -> rival?.let { r -> m[K.RIVAL_TEAM] = StoredField(r, 1.0, 0L) }; round?.let { r -> m[K.ROUND] = StoredField(r.toString(), 1.0, 0L) } }))
        return log
    }

    fun typeOfMatch(m: MatchEntity, slotMode: String): String = if (Fixtures.isCup(m)) COPA else if (slotMode == BATALHA) BATALHA else LIGA

    private fun sameRival(a: String?, b: String?) = a != null && b != null && Txt.sim(Txt.key(a), Txt.key(b)) >= 0.8

    /** Candidatas do log entre as partidas (mesma rodada e rival parecido). */
    fun candidates(log: JSONObject, matches: List<MatchEntity>): List<MatchEntity> =
        matches.filter { it.round != null && it.round == log.optInt("round", -1) && sameRival(log.optString("rival"), it.opponent) }

    enum class Link { CONFIRMED, AMBIGUOUS, NONE }

    /** Vínculo do log com UMA partida da lista. Com `mtype` no log o tipo tem de bater; sem `mtype` só vale se for a única candidata. */
    fun link(log: JSONObject, m: MatchEntity, matches: List<MatchEntity>, slotMode: String): Link {
        val cands = candidates(log, matches)
        if (m !in cands) return Link.NONE
        val mt = log.optString("mtype").takeIf { it.isNotBlank() }
        if (mt != null) return if (typeOfMatch(m, slotMode) == mt) Link.CONFIRMED else Link.NONE
        // legado: o marcador de batalha do log ainda precisa bater, e só uma candidata
        val battleOk = !(log.has("battle") && !log.isNull("battle")) || log.optBoolean("battle") == (typeOfMatch(m, slotMode) == BATALHA)
        if (!battleOk) return Link.NONE
        val same = cands.filter { c -> (!(log.has("battle") && !log.isNull("battle")) || log.optBoolean("battle") == (typeOfMatch(c, slotMode) == BATALHA)) }
        return if (same.size == 1) Link.CONFIRMED else Link.AMBIGUOUS
    }

    /** Chave de reserva quando o `tlog_R<rodada>` já guarda OUTRA partida (outro tipo) da mesma rodada: nada é sobrescrito. */
    fun displacedKind(mtype: String, round: Int) = "tlog_Q${mtype.lowercase()}_R$round"

    /** Grava o log de tática da rodada; se o que está lá é de outro tipo de partida, move-o para a reserva em vez de sobrescrever. */
    suspend fun putTlog(repo: Repo, slot: Int, round: Int?, log: JSONObject, now: Long) {
        val kind = "tlog_R${round ?: 0}"
        val old = repo.dao.plan(slot, kind)
        val oj = old?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val ot = oj?.optString("mtype")?.takeIf { it.isNotBlank() }
        val nt = log.optString("mtype").takeIf { it.isNotBlank() }
        if (old != null && ot != null && nt != null && ot != nt) repo.dao.putPlan(PlanEntity(slot, displacedKind(ot, round ?: 0), old.json, old.at))
        repo.dao.putPlan(PlanEntity(slot, kind, log.toString(), now))
    }
}

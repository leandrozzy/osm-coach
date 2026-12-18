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

    // ---------------------------------------------------------------- identidade estável (edição + partida canônica)
    /** Jogo do Calendário (já filtrado pela rodada) do tipo e rival do relatório; ambíguo/sem prova = null (nunca "o jogo da rodada"). */
    fun pickCalendar(inRound: List<MatchEntity>, cup: Boolean, opponent: String?): MatchEntity? {
        val ok = opponent?.let { Txt.key(it) }?.takeIf { it.length >= 3 }
        val typed = inRound.filter { Fixtures.isCup(it) == cup }
        val same = typed.filter { m -> ok != null && Fixtures.opponent(m)?.let { SlotMatcher.nameSim(Txt.key(it), ok) >= 0.8 } == true }
        return (if (same.size == 1) same[0] else null) ?: typed.singleOrNull()?.takeIf { ok == null || Fixtures.opponent(it) == null }
    }

    /** A tática (tipo gravado) pertence a este relatório? Sem tipo só vale se Liga e Copa não disputam o mesmo rival na rodada. */
    fun tlogTypeOk(mtype: String, repCup: Boolean, ambiguous: Boolean): Boolean =
        if (mtype.isBlank()) !ambiguous else (mtype == COPA) == repCup

    /** ID persistente da EDIÇÃO da competição do slot (plano `edition`). Muda só quando a edição é arquivada: mesmo clube/liga/total em outra edição NÃO é o mesmo ID. */
    suspend fun edition(repo: Repo, slot: Int, now: Long = System.currentTimeMillis()): String {
        repo.dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optString("id") }.getOrNull() }?.takeIf { it.isNotBlank() }?.let { return it }
        return renewEdition(repo, slot, now)
    }

    suspend fun renewEdition(repo: Repo, slot: Int, now: Long): String {
        val id = "e" + java.lang.Long.toString(now, 36) + slot
        repo.dao.putPlan(PlanEntity(slot, "edition", JSONObject().put("id", id).put("since", now).toString(), now))
        return id
    }

    /** ID canônico: slot + edição + tipo + rodada (+ fase/perna quando existir). Rival fica como validação (parecido não é identidade). */
    fun cid(slot: Int, eid: String, type: String, round: Int?, phase: String? = null): String =
        (listOf(slot.toString(), eid, type, "R" + (round ?: -1)) + listOfNotNull(phase?.takeIf { it.isNotBlank() }?.let { Txt.key(it).take(24) })).joinToString("|")

    /** Log com identidade completa (edição + cid + tipo): só esses podem alimentar o aprendizado. */
    fun hasIdentity(log: JSONObject): Boolean =
        (log.optString("eid").isNotBlank() && log.optString("cid").isNotBlank() && log.optString("mtype").isNotBlank()) ||
            // edição ARQUIVADA: o próprio arquivo (tlog_X…) separa a edição; basta o id da partida com tipo carimbado (logs a partir da 39ª rodada)
            (log.optBoolean("archived", false) && log.optString("mid").isNotBlank() && log.optString("mtype").isNotBlank())

    /**
     * Migração local versionada e idempotente (`idmig` v1): log SEM identidade da edição atual recebe `eid`/`cid`/`mtype` só se houver UMA partida
     * comprovada no Calendário (mesma rodada e rival, tipo coerente). Ambíguo ou sem partida fica guardado e consultável, fora do aprendizado.
     * Nunca apaga nem sobrescreve nada que já tem identidade. Devolve quantos logs foram carimbados.
     */
    suspend fun migrate(repo: Repo, slot: Int, now: Long = System.currentTimeMillis()): Int {
        if (repo.dao.plan(slot, "idmig")?.json?.contains("\"v\":1") == true) return 0
        val eid = edition(repo, slot, now)
        val f = repo.fieldMap(slot)
        val slotMode = if (f[K.COMP_TYPE]?.value == "Batalha") BATALHA else LIGA
        val ms = repo.dao.matchesOf(slot)
        var n = 0
        for (p in repo.dao.tacticLogs(slot)) {
            if (!p.kind.startsWith("tlog_R")) continue   // arquivadas (tlog_X…) e deslocadas (tlog_Q…) ficam como estão
            val j = runCatching { JSONObject(p.json) }.getOrNull() ?: continue
            if (hasIdentity(j)) continue
            val cands = candidates(j, ms).filter { c -> link(j, c, ms, slotMode) == Link.CONFIRMED }
            if (cands.size != 1) continue
            val m = cands.first()
            val type = j.optString("mtype").takeIf { it.isNotBlank() } ?: typeOfMatch(m, slotMode)
            j.put("mtype", type).put("eid", eid).put("cid", cid(slot, eid, type, m.round))
            repo.dao.putPlan(PlanEntity(slot, p.kind, j.toString(), p.at))
            n++
        }
        repo.dao.putPlan(PlanEntity(slot, "idmig", JSONObject().put("v", 1).put("stamped", n).put("at", now).toString(), now))
        return n
    }

    /** Chave de reserva quando o `tlog_R<rodada>` já guarda OUTRA partida (outro tipo) da mesma rodada: nada é sobrescrito. */
    fun displacedKind(mtype: String, round: Int) = "tlog_Q${mtype.lowercase()}_R$round"

    /** Grava o log de tática da rodada; se o que está lá é de outro tipo de partida, move-o para a reserva em vez de sobrescrever. */
    suspend fun putTlog(repo: Repo, slot: Int, round: Int?, log: JSONObject, now: Long) {
        val kind = "tlog_R${round ?: 0}"
        if (log.optString("eid").isBlank()) {
            val eid = edition(repo, slot, now)
            val t = log.optString("mtype").takeIf { it.isNotBlank() } ?: type(repo.fieldMap(slot)).also { log.put("mtype", it) }
            log.put("eid", eid).put("cid", cid(slot, eid, t, round, log.optString("phase")))
        }
        val old = repo.dao.plan(slot, kind)
        val oj = old?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val ot = oj?.optString("mtype")?.takeIf { it.isNotBlank() }
        val nt = log.optString("mtype").takeIf { it.isNotBlank() }
        if (old != null && ot != null && nt != null && ot != nt) repo.dao.putPlan(PlanEntity(slot, displacedKind(ot, round ?: 0), old.json, old.at))
        repo.dao.putPlan(PlanEntity(slot, kind, log.toString(), now))
    }
}

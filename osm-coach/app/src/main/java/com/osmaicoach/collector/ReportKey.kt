package com.osmaicoach.collector

/**
 * Chave do relatório de jogo (plano por slot). Liga mantém `mr_R<rodada>` (nada migra); Copa usa `mr_R<rodada>_copa`, então relatório de Liga e de Copa
 * da mesma rodada NUNCA se misturam. Relatório antigo de Copa gravado em `mr_R<rodada>` continua legível (o tipo vem do `mtype` do JSON).
 */
object ReportKey {
    private val RX = Regex("^mr_R(\\d+)(_copa)?$")
    fun key(round: Int, cup: Boolean) = if (cup) "mr_R${round}_copa" else "mr_R$round"
    fun round(kind: String): Int? = RX.find(kind)?.groupValues?.get(1)?.toIntOrNull()
    fun isCupKind(kind: String): Boolean = RX.find(kind)?.groupValues?.get(2) == "_copa"
    fun isReport(kind: String) = RX.matches(kind)

    /** Relatório gravado na chave simples `mr_R<n>` que na verdade é de Copa (tipo/fase no JSON). Sem tipo = Liga. */
    fun isCupJson(json: String): Boolean = runCatching {
        val o = org.json.JSONObject(json)
        o.optString("mtype") == MatchIdentity.COPA || o.optString("stage").isNotBlank()
    }.getOrDefault(false)

    /** Busca o relatório do jogo certo: o TIPO é conferido antes de devolver (a chave simples pode guardar relatório antigo de Copa). */
    suspend fun find(dao: CoachDao, slot: Int, round: Int, cup: Boolean): PlanEntity? {
        if (cup) {
            dao.plan(slot, key(round, true))?.let { return it }
            return dao.plan(slot, key(round, false))?.takeIf { isCupJson(it.json) }
        }
        return dao.plan(slot, key(round, false))?.takeIf { !isCupJson(it.json) }
    }

    /**
     * Antes de gravar um relatório de LIGA na chave simples: se ela guarda um relatório antigo de Copa, copia-o (aditivo) para `mr_R<n>_copa`
     * (sem sobrescrever o que já existe lá) para que a gravação da Liga nunca o apague nem herde seus campos.
     */
    suspend fun isolateLegacyCup(dao: CoachDao, slot: Int, round: Int) {
        val l = dao.plan(slot, key(round, false)) ?: return
        if (!isCupJson(l.json)) return
        if (dao.plan(slot, key(round, true)) == null) dao.putPlan(PlanEntity(slot, key(round, true), l.json, l.at))
    }
    suspend fun find(dao: CoachDao, slot: Int, m: MatchEntity): PlanEntity? = m.round?.let { find(dao, slot, it, Fixtures.isCup(m)) }
}

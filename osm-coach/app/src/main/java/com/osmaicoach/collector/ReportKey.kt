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

    /** Busca o relatório do jogo certo: chave nova; senão a antiga SÓ se o tipo gravado bate (ou não há tipo e o jogo é de liga). */
    suspend fun find(dao: CoachDao, slot: Int, round: Int, cup: Boolean): PlanEntity? {
        dao.plan(slot, key(round, cup))?.let { return it }
        val legacy = dao.plan(slot, key(round, false)) ?: return null
        val t = runCatching { org.json.JSONObject(legacy.json).optString("mtype") }.getOrDefault("")
        val legacyCup = t == MatchIdentity.COPA
        return if (legacyCup == cup && (t.isNotBlank() || !cup)) legacy else null
    }
    suspend fun find(dao: CoachDao, slot: Int, m: MatchEntity): PlanEntity? = m.round?.let { find(dao, slot, it, Fixtures.isCup(m)) }
}

package com.osmaicoach.collector

/**
 * Rebaixamento da liga UZM: só contam os clubes com o selo "UZM" na coluna Grupo (treinadores membros; bots e clubes sem selo ficam de fora);
 * descem os 3 últimos ENTRE os membros. A regra só vale se o MEU clube tem o selo. Só com a tabela inteira lida (posições 1..N seguidas e selo lido em todas as linhas).
 */
object Relegation {
    const val DOWN = 3

    /** A regra de descida entre membros UZM vale só na liga cujo nome tem "Uzm" (S3: Brasileirão Uzm). */
    fun appliesTo(competition: String?): Boolean = competition != null && Txt.norm(competition).contains("uzm")
    data class State(
        val members: Int, val myPos: Int, val myRank: Int, val myPts: Int, val inZone: Boolean,
        val edgeClub: String?, val edgePts: Int?, val gap: Int?, val left: Int?, val club: String
    )

    fun analyze(rows: List<League.Row>, myTeam: String?, roundTotal: Int?): State? {
        if (myTeam == null || rows.size < 6) return null
        val ranks = rows.mapNotNull { it.rank }.sorted()
        if (ranks.size != rows.size || ranks != (1..rows.size).toList()) return null   // tabela incompleta: nada de chute
        if (rows.any { it.uzm == null }) return null                                      // selo não lido em alguma linha
        val me = League.find(rows, myTeam) ?: return null
        if (me.uzm != true) return null                                                   // não sou membro: a regra não vale
        val members = rows.filter { it.uzm == true }.sortedBy { it.rank }
        if (members.size <= DOWN) return null
        val pos = members.indexOfFirst { it.rank == me.rank } + 1
        if (pos <= 0) return null
        val inZone = pos > members.size - DOWN
        val myPts = me.pts ?: return null
        // dentro da zona: quem está logo ACIMA dela (o último a salvo); fora: o 1º clube da zona (quem pode me ultrapassar)
        val edge = if (inZone) members[members.size - DOWN - 1] else members[members.size - DOWN]
        val gap = edge.pts?.let { if (inZone) it - myPts else myPts - it }
        val left = if (roundTotal != null && me.j != null) (roundTotal - me.j).takeIf { it >= 0 } else null
        return State(members.size, pos, me.rank ?: 0, myPts, inZone, edge.club, edge.pts, gap, left, me.club)
    }

    fun tip(st: State): Playbook.Tip {
        val faltam = st.left?.let { " Faltam $it jogos." } ?: ""
        return if (st.inZone) Playbook.Tip("🚨", "🚫 REBAIXAMENTO UZM: você é o ${st.members - st.myPos + 1}º de baixo entre os ${st.members} membros (${st.myRank}º na tabela, ${st.myPts} pts)",
            "Descem os $DOWN últimos clubes com selo UZM." + (st.gap?.let { " Para sair da zona faltam $it pt(s) para ${st.edgeClub} (${st.edgePts} pts)." } ?: "") + faltam +
                " Priorize vencer; contra quem também luta contra a queda, empate é pouco. Veja a aba Tática.", 97, 4)
        else Playbook.Tip("📜", "Liga UZM: ${st.myPos}º de ${st.members} membros, ${st.gap ?: "?"} pt(s) acima da zona de rebaixamento",
            "Descem os $DOWN últimos clubes com selo UZM. O 1º da zona é ${st.edgeClub} (${st.edgePts} pts).$faltam", if ((st.gap ?: 99) <= 3) 70 else 20, 4)
    }
}

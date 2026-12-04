package com.osmaicoach.collector

/**
 * Posição na liga SÓ pela tela Classificação do OSM (conferida com print real em 25/11): posição, pontos e jogos vêm direto da linha do seu clube;
 * nada é calculado a partir dos resultados das jornadas (essa conta foi retirada porque inventava jornadas e tratava a copa como liga).
 * Usa só a última "passada" de leitura (rolagens seguidas, ≤3 min) para nunca misturar tabela velha com nova.
 */
object Standings {
    class View(
        val rows: List<League.Row>,          // ordenadas pela posição lida
        val me: League.Row?,
        val readAt: Long,
        val missingRanks: List<Int>,         // posições sem linha lida (rolagem incompleta)
        val complete: Boolean,               // posições 1..N seguidas E a tabela fecha (Σ vitórias = Σ derrotas, Σ gols pró = Σ gols contra)
        val stale: Boolean,                  // você já jogou mais jogos de liga do que a tabela mostra
        val ifWin: Int?, val ifDraw: Int?, val ifLoss: Int?,
        /** posições 1..N seguidas, mas Σ vitórias ≠ Σ derrotas (ou gols): uma linha lida errado ou jogos contra clubes fora da tabela — NÃO prova que falta clube. */
        val sumsMismatch: Boolean = false, val sumV: Int? = null, val sumD: Int? = null,
        /** linhas que não cabem na tabela (pontos fora de ordem ou V/E/D/J/PTS que não fecham): provável erro de OCR; sem simulação enquanto houver. */
        val suspects: List<String> = emptyList()
    )

    const val PASS_MS = 20 * 60_000L   // a rolagem lenta leva minutos; vale por linha (cada clube com a própria hora), a posição repetida fica com a mais recente

    /** `leagueDone` = jogos da LIGA (sem copa) com resultado lido no calendário do slot, ou null se não sabe. */
    fun build(all: List<League.Row>, stAt: Long, myTeam: String?, leagueDone: Int?, hasNext: Boolean, battle: Boolean = false, expected: Int? = null): View? {
        val dedup = League.dedupe(all).filter { it.rank != null && it.pts != null }
        if (dedup.isEmpty()) return null
        val last = dedup.maxOf { it.at ?: 0L }
        val pass = dedup.filter { last - (it.at ?: 0L) <= PASS_MS }
        // ranks repetidos na passada = mistura: fica com a leitura mais recente de cada posição
        val byRank = pass.groupBy { it.rank!! }.mapValues { (_, l) -> l.maxByOrNull { it.at ?: 0L }!! }
        val rows = byRank.toSortedMap().values.toList()
        if (rows.size < 2) return null
        val top = maxOf(rows.maxOf { it.rank!! }, expected?.takeIf { it in 8..40 } ?: 0)   // lista oficial do carrossel: faltando as últimas posições a tabela NÃO está completa
        val missing = (1..top).filter { it !in byRank }
        // tabela completa fecha as contas: toda vitória é a derrota de alguém e todo gol marcado é sofrido por alguém. Faltando um clube, não fecha.
        val balanced = rows.all { it.v != null && it.d != null } && rows.sumOf { it.v!! } == rows.sumOf { it.d!! } &&
            (rows.any { it.gf == null || it.ga == null } || rows.sumOf { it.gf!! } == rows.sumOf { it.ga!! })
        // Batalha de Grupos: posições 1..N seguidas bastam (os jogos podem ser contra clubes fora da tabela lida); liga exige as contas fechando
        val contiguous = missing.isEmpty() && rows.first().rank == 1
        val suspects = suspectRows(rows)
        val complete = contiguous && (balanced || battle) && suspects.isEmpty()
        val me = League.find(rows, myTeam)
        val stale = me?.j != null && leagueDone != null && me.j < leagueDone
        fun rankWith(add: Int): Int? {
            me ?: return null; val p = me.pts ?: return null
            val r = 1 + rows.count { it !== me && (it.pts ?: 0) > p + add }
            val cur = me.rank ?: (1 + rows.count { it !== me && (it.pts ?: 0) > p })
            // pela tabela de agora, ganhar pontos nunca piora e perder nunca melhora (empate de pontos não gera "subir perdendo")
            return if (add > 0) minOf(r, cur) else maxOf(r, cur)
        }
        return View(rows, me, if (stAt > 0) stAt else last, missing, complete, stale, if (hasNext && suspects.isEmpty()) rankWith(3) else null, if (hasNext && suspects.isEmpty()) rankWith(1) else null, if (hasNext && suspects.isEmpty()) rankWith(0) else null,
            sumsMismatch = contiguous && !balanced, sumV = rows.mapNotNull { it.v }.takeIf { it.size == rows.size }?.sum(), sumD = rows.mapNotNull { it.d }.takeIf { it.size == rows.size }?.sum(), suspects = suspects)
    }

    /** Linhas suspeitas: fora da maior sequência de pontos não crescente (a tabela é ordenada por pontos) ou com J/V/E/D/PTS que não fecham. */
    fun suspectRows(rows: List<League.Row>): List<String> {
        val n = rows.size
        val pts = rows.map { it.pts ?: 0 }
        val best = IntArray(n) { 1 }; val prev = IntArray(n) { -1 }
        for (i in 0 until n) for (k in 0 until i) if (pts[k] >= pts[i] && best[k] + 1 > best[i]) { best[i] = best[k] + 1; prev[i] = k }
        val keep = HashSet<Int>()
        var c = (0 until n).maxByOrNull { best[it] } ?: -1
        while (c >= 0) { keep.add(c); c = prev[c] }
        val out = LinkedHashSet<String>()
        for (i in 0 until n) {
            val r = rows[i]
            val inconsistent = (r.v != null && r.e != null && r.d != null && r.v + r.e + r.d > 0 && ((r.j != null && r.j != r.v + r.e + r.d) || (r.pts != null && r.pts != 3 * r.v + r.e)))
            if (i !in keep || inconsistent) out.add(r.club)
        }
        return out.toList()
    }
}

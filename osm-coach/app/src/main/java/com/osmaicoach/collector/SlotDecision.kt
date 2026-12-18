package com.osmaicoach.collector

/**
 * Gráficos a serviço da DECISÃO (contra humanos). Só o que foi lido: zero lido é zero, ausente é "Sem leitura",
 * gols nunca substituem finalizações. Tudo é evidência OBSERVADA (nunca causa nem garantia).
 */
object SlotDecision {
    const val MIN_EACH = 3

    class Ppg(val n: Int, val w: Int, val e: Int, val d: Int, val fromRound: Int?, val toRound: Int?) {
        val ppg: Double get() = if (n == 0) 0.0 else (3.0 * w + e) / n
        val period: String get() = if (fromRound == null || toRound == null) "sem rodadas lidas" else if (fromRound == toRound) "J$fromRound" else "J$fromRound–J$toRound"
    }

    /** Pontos por jogo SÓ contra humano confirmado (bot e "não identificado" ficam de fora). Critério do projeto: V=3, E=1, D=0. */
    fun humanPpg(g: List<SlotCharts.Game>): Ppg {
        val l = g.filter { it.human == true && it.result != null }
        val rs = l.mapNotNull { it.round }
        return Ppg(l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, rs.minOrNull(), rs.maxOrNull())
    }

    class Shots(val n: Int, val forSum: Int, val againstSum: Int, val missing: Int) {
        val balance: Int get() = forSum - againstSum
    }

    /** Saldo de finalizações só nos jogos em que os DOIS lados foram lidos; os demais são contados como "sem leitura" (nunca zero, nunca gols). */
    fun shots(g: List<SlotCharts.Game>): Shots {
        val played = g.filter { it.result != null }
        val both = played.filter { it.shotsFor != null && it.shotsAgainst != null }
        return Shots(both.size, both.sumOf { it.shotsFor!! }, both.sumOf { it.shotsAgainst!! }, played.size - both.size)
    }

    /** Jogos comparáveis: o recorte exato do filtro, com resultado, mais recentes primeiro. Nunca amplia sozinho. */
    fun comparable(g: List<SlotCharts.Game>): List<SlotCharts.Game> = g.filter { it.result != null }.sortedByDescending { it.round ?: -1 }

    // ------------------------------------------------------------------ evidência por slider
    /** Campos de configuração (na ordem de `SlotCharts.configKey`): 0 formação, 1 estilo, 2 pressão, 3 mentalidade, 4 ritmo, 5.. demais. */
    val FIELD_NAMES = listOf("Formação", "Estilo", "Pressão", "Estilo (controle)", "Temporização", "Marcação", "Fora-de-jogo", "Desarme", "Ataque", "Meio", "Defesa")
    private val SLIDER_IDX = listOf(2, 3, 4)

    class Evidence(val field: String, val aLabel: String, val a: Ppg, val bLabel: String, val b: Ppg) {
        fun better(): Boolean = a.ppg - b.ppg >= 0.5
        fun text(): String = "$field $aLabel: ${f(a.ppg)} pts/jogo (${a.n} jogos) × $bLabel: ${f(b.ppg)} (${b.n} jogos). Evidência observada em jogos parecidos; não prova causa nem garante o resultado."
        private fun f(x: Double) = "%.2f".format(x).replace('.', ',')
    }

    /**
     * Compara grupos de jogos humanos com a configuração APLICADA e confirmada que diferem em UM único slider (pressão, mentalidade ou ritmo),
     * com tudo o mais igual e pelo menos 3 jogos de cada lado. Devolve só diferenças ≥ 0,5 pt/jogo; senão lista vazia (não força mudança).
     */
    fun sliderEvidence(g: List<SlotCharts.Game>): List<Evidence> {
        val elig = g.filter { it.human == true && it.applied && it.config != null && it.result != null }
        val groups = elig.groupBy { it.config!! }.filter { it.value.size >= MIN_EACH }
        val out = ArrayList<Evidence>()
        val keys = groups.keys.toList()
        for (i in keys.indices) for (j in i + 1 until keys.size) {
            val pa = keys[i].split(" • "); val pb = keys[j].split(" • ")
            if (pa.size != pb.size) continue
            val diff = pa.indices.filter { pa[it] != pb[it] }
            if (diff.size != 1 || diff[0] !in SLIDER_IDX) continue
            val ea = ppgOf(groups[keys[i]]!!); val eb = ppgOf(groups[keys[j]]!!)
            val (hi, lo, hiL, loL) = if (ea.ppg >= eb.ppg) listOf(ea, eb, pa[diff[0]], pb[diff[0]]) else listOf(eb, ea, pb[diff[0]], pa[diff[0]])
            val ev = Evidence(FIELD_NAMES.getOrElse(diff[0]) { "Campo" }, hiL as String, hi as Ppg, loL as String, lo as Ppg)
            if (ev.better()) out.add(ev)
        }
        return out.sortedByDescending { it.a.ppg - it.b.ppg }
    }
    private operator fun <T> List<T>.component4(): T = this[3]
    private fun ppgOf(l: List<SlotCharts.Game>): Ppg { val rs = l.mapNotNull { it.round }; return Ppg(l.size, l.count { it.result == "V" }, l.count { it.result == "E" }, l.count { it.result == "D" }, rs.minOrNull(), rs.maxOrNull()) }

    // ------------------------------------------------------------------ conclusão pós-jogo
    class Conclusion(val lines: List<String>, val missing: List<String>)

    /** Conclusão curta e verificável do ÚLTIMO jogo com resultado: aplicado, observado e se vale manter/testar. Um jogo isolado nunca vira regra. */
    fun conclusion(all: List<SlotCharts.Game>, last: SlotCharts.Game?): Conclusion {
        if (last == null || last.result == null) return Conclusion(listOf("Sem jogo com resultado lido ainda."), emptyList())
        val missing = ArrayList<String>()
        val lines = ArrayList<String>()
        val vs = "J${last.round ?: "?"} vs ${last.rival ?: "adversário"}"
        lines.add(when {
            last.applied && last.tactic != null -> "Aplicado ($vs): ${last.tactic} (confirmado nas telas lidas)."
            last.tactic != null -> "Sugerida: ${last.tactic}; o que foi APLICADO não foi confirmado (não conto como a tática usada)."
            else -> "Tática do jogo: sem registro."
        })
        if (!last.applied) missing.add("tela de Tática com a configuração inteira lida antes do jogo")
        val sc = if (last.gf != null && last.ga != null) "${last.gf}×${last.ga}" else null
        val shots = if (last.shotsFor != null && last.shotsAgainst != null) "finalizações ${last.shotsFor}×${last.shotsAgainst}" else null
        if (shots == null) missing.add(if (last.shotsFor == null && last.shotsAgainst == null) "finalizações (remates) do Resultado" else "finalizações de um dos lados")
        if (sc == null) missing.add("placar do Resultado")
        lines.add("Observado: " + listOfNotNull(when (last.result) { "V" -> "vitória"; "E" -> "empate"; else -> "derrota" }, sc, shots ?: "finalizações sem leitura").joinToString(", ") + ".")
        val same = all.filter { it.config != null && it.config == last.config && it.applied && it.human == true && it.result != null }
        lines.add(when {
            !last.applied || last.human != true -> "Para a próxima: sem vínculo confirmado com humano e tática aplicada, não tiro conclusão."
            same.size < MIN_EACH -> "Para a próxima: ${same.size} jogo(s) com esta configuração — amostra pequena; resultado isolado não vira regra. Mantenha e acompanhe."
            else -> { val p = ppgOf(same); "Para a próxima: esta configuração tem ${same.size} jogos humanos, ${"%.2f".format(p.ppg).replace('.', ',')} pts/jogo (${p.w}V ${p.e}E ${p.d}D)." + if (p.ppg >= 2.0) " Vale manter." else if (p.ppg <= 1.0) " Vale testar uma alteração." else " Sem sinal claro." }
        })
        return Conclusion(lines, missing)
    }
}

package com.osmaicoach.collector

import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * Diagnóstico do motor de táticas: TODOS os jogos lidos (edição atual e arquivadas, 4 slots), só com dado LIDO
 * (sem leitura = fica de fora, nunca zero). Texto simples para ler no celular e enviar para melhorar o motor.
 */
object EngineReport {
    private fun f2(d: Double) = "%.2f".format(d).replace('.', ',')
    private fun rowLine(r: SlotBi.Row) = "• ${r.label}: ${f2(r.ppg)} pts/jogo (${r.w}V ${r.e}E ${r.d}D, ${r.n} jogo${if (r.n != 1) "s" else ""}) — ${r.verdict}"

    private fun section(out: StringBuilder, title: String, rows: List<SlotBi.Row>, note: String? = null) {
        if (rows.isEmpty()) return
        out.append("\n").append(title).append("\n")
        for (r in rows) out.append(rowLine(r)).append("\n")
        note?.let { out.append("  ").append(it).append("\n") }
    }

    fun build(games: List<SlotCharts.Game>, lessons: List<String> = emptyList(), now: Long = System.currentTimeMillis()): String {
        val out = StringBuilder()
        val played = games.filter { it.result != null }
        out.append("DIAGNÓSTICO DO MOTOR — OSM AI Coach\n")
        out.append("Jogos com resultado lido: ${played.size} (de ${games.size} registros). Só o que foi lido; sem leitura = fora.\n")
        if (played.isEmpty()) { out.append("\nAinda não há jogos com resultado lido.\n"); return out.toString() }
        val k = SlotBi.kpi(played)
        out.append("\nGERAL\n• ${k.w}V ${k.e}E ${k.d}D • ${f2(k.ppg)} pts/jogo • aproveitamento ${k.rate}%\n")
        SlotBi.goalRates(played)?.let { out.append("• Gols: ${k.gf}–${k.ga} em ${it.n} jogos com placar (média ${f2(it.avgFor)} a favor, ${f2(it.avgAgainst)} contra); marcou em ${it.scored}, sem sofrer em ${it.cleanSheets}\n") }
        SlotBi.shotAverages(played)?.let { out.append("• Remates (jogos com os 2 lados lidos: ${it.n}): ${f2(it.forAvg)} a favor × ${f2(it.againstAvg)} contra por jogo\n") }
        for (m in played.map { it.mode }.distinct()) { val kk = SlotBi.kpi(played.filter { it.mode == m }); out.append("• $m: ${kk.w}V ${kk.e}E ${kk.d}D (${f2(kk.ppg)} pts/jogo, ${kk.n} jogos)\n") }
        val hb = SlotBi.humanBot(played)
        section(out, "HUMANO × CPU", hb)
        section(out, "CASA × FORA", SlotBi.homeAway(played))
        val (conf, sug) = SlotBi.tactics(played)
        section(out, "TÁTICAS JOGADAS (confirmadas na tela Tática)", conf, "Só aqui a tática é fato lido. n<3 não conclui nada.")
        section(out, "TÁTICAS SÓ SUGERIDAS (aplicação NÃO confirmada)", sug, "Pode ter sido outra tática no jogo; use como pista, não como prova.")
        section(out, "MINHA FORMAÇÃO (jogada confirmada)", SlotBi.byMyFormation(played))
        section(out, "CONTRA O ESTILO DO RIVAL", SlotBi.rivalStyles(played))
        section(out, "CONTRA A FORMAÇÃO DO RIVAL", SlotBi.byRivalFormation(played))
        section(out, "FORÇA RELATIVA DO RIVAL", SlotBi.byStrength(played))
        section(out, "POR SLOT", SlotBi.bySlot(played))
        val all = (conf + sug).filter { it.n >= 3 }
        out.append("\nO QUE FUNCIONOU (≥3 jogos, ≥2,0 pts/jogo)\n")
        all.filter { it.ppg >= 2.0 }.sortedByDescending { it.ppg }.also { l -> if (l.isEmpty()) out.append("• nada com amostra suficiente ainda\n") }.forEach { out.append(rowLine(it)).append("\n") }
        out.append("\nO QUE NÃO FUNCIONOU (≥3 jogos, ≤1,0 pts/jogo)\n")
        all.filter { it.ppg <= 1.0 }.sortedBy { it.ppg }.also { l -> if (l.isEmpty()) out.append("• nada com amostra suficiente ainda\n") }.forEach { out.append(rowLine(it)).append("\n") }
        val cv = SlotCharts.coverage(played)
        out.append("\nCOBERTURA DOS DADOS\n• ${cv.total} jogos com resultado • ${cv.withScore} com placar • ${cv.withStats} com remates • ${cv.withApplied} com tática jogada confirmada\n")
        val unknown = played.size - cv.withApplied
        if (unknown > 0) out.append("• $unknown jogo(s) sem tática confirmada: o motor não sabe com certeza o que foi jogado neles (abra a tela Tática do OSM antes dos jogos).\n")
        if (lessons.isNotEmpty()) { out.append("\nO QUE A IA APRENDEU (lições dos últimos jogos)\n"); lessons.forEach { out.append("• ").append(it).append("\n") } }
        out.append("\nLIMITES: amostra pequena; correlação não é causa; Liga, Copa e Batalha nunca são somadas na análise do motor.\n")
        return out.toString()
    }

    suspend fun load(ctx: Context): String {
        val repo = Repo(ctx)
        val games = ArrayList<SlotCharts.Game>(); val lessons = ArrayList<String>()
        for (s in 1..4) {
            runCatching { games += SlotCharts.load(repo, s).second }
            runCatching {
                repo.dao.plan(s, "lesson")?.json?.let { JSONObject(it) }?.let { j ->
                    val t = listOf(j.optString("text"), j.optJSONArray("avoid")?.let { a -> "evitar: " + (0 until a.length()).joinToString(", ") { a.optString(it) } }, j.optJSONArray("prefer")?.let { a -> "preferir: " + (0 until a.length()).joinToString(", ") { a.optString(it) } })
                        .filter { !it.isNullOrBlank() }.joinToString(" — ")
                    if (t.isNotBlank()) lessons.add("S$s: $t")
                }
            }
        }
        return build(games, lessons)
    }

    fun share(ctx: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico do motor — OSM Coach")
        ctx.startActivity(Intent.createChooser(send, "Enviar diagnóstico do motor").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

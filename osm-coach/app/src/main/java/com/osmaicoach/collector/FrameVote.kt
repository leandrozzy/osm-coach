package com.osmaicoach.collector

import kotlin.math.abs

/**
 * Votação entre quadros PARADOS (melhoria 1.4): com a tela sem mudar, lê 2–3 quadros seguidos e cada NÚMERO vale pela maioria antes de gravar.
 * Número que muda entre os quadros e não tem maioria some (fica "não lido"); número que só aparece em um quadro e não é contrariado fica como está.
 * Texto que não é número vem do 1º quadro. Puro (testável).
 */
object FrameVote {
    /** Tipos em que os números decidem algo (Classificação vem como OTHER_OSM: entra por [League.isStandingsScreen]). */
    val TYPES = setOf(ScreenType.RESULT, ScreenType.TACTIC, ScreenType.SQUAD, ScreenType.OTHER_OSM)
    const val DX = 0.02f
    const val DY = 0.012f
    const val EXTRA = 2

    private fun isNum(t: String) = t.trim().let { it.isNotEmpty() && it.length <= 6 && it.all { c -> c.isDigit() } }
    private fun near(a: OcrToken, b: OcrToken) = abs(a.xc - b.xc) <= DX && abs(a.yc - b.yc) <= DY

    class Merged(val ocr: OcrResult, val changed: Int, val dropped: Int)

    /** [readings] na ordem em que foram lidas; o 1º é a base. Precisa de ≥2 quadros para votar (com 2, discordância sem desempate vira "não lido"). */
    fun merge(readings: List<OcrResult>): Merged {
        val base = readings.first()
        if (readings.size < 2) return Merged(base, 0, 0)
        var changed = 0; var dropped = 0
        val repl = HashMap<OcrToken, String?>()     // token da base -> texto novo (null = remover)
        for (t in base.tokens) {
            if (!isNum(t.text)) continue
            val seen = ArrayList<String>(); seen.add(t.text.trim())
            for (r in readings.drop(1)) r.tokens.filter { isNum(it.text) && near(t, it) }.minByOrNull { abs(it.xc - t.xc) + abs(it.yc - t.yc) }?.let { seen.add(it.text.trim()) }
            if (seen.size < 2) continue                   // nenhum outro quadro tem o número ali: nada a votar
            val counts = seen.groupingBy { it }.eachCount()
            val top = counts.maxByOrNull { it.value }!!
            val tie = counts.values.count { it == top.value } > 1
            if (tie) { if (counts.size > 1) { repl[t] = null; dropped++ } }      // sem maioria: não lido
            else if (top.key != t.text.trim()) { repl[t] = top.key; changed++ }
        }
        if (repl.isEmpty()) return Merged(base, 0, 0)
        val toks = base.tokens.mapNotNull { t -> if (!repl.containsKey(t)) t else repl[t]?.let { OcrToken(it, t.l, t.t, t.r, t.b) } }
        val lines = base.lines.map { ln ->
            var text = ln.text
            val nt = ln.tokens.mapNotNull { t -> if (!repl.containsKey(t)) t else repl[t]?.let { OcrToken(it, t.l, t.t, t.r, t.b) } }
            for ((t, v) in repl) if (ln.tokens.contains(t)) text = text.replaceFirst(t.text, v ?: "")
            OcrLine(text.replace(Regex("\\s{2,}"), " ").trim(), ln.l, ln.t, ln.r, ln.b, nt)
        }
        return Merged(OcrResult(lines, toks), changed, dropped)
    }
}

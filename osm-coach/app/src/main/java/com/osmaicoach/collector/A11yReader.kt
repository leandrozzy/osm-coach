package com.osmaicoach.collector

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Leitura pela ACESSIBILIDADE (outra maneira além do OCR): o OSM expõe o texto exato dos nós com a posição (provado pelo `a11y_probe`),
 * então não há "5" lido como "E", nem imagem de fundo/banner ("25 ANNIVERSARY"), nem mensagem de outro app virando texto.
 * Converte os nós em um [OcrResult] (coordenadas 0..1 do quadro) e entra no lugar do OCR só quando o ajuste `a11y_mode` = "use";
 * no padrão ("log") só COMPARA com o OCR e registra no log para provar no aparelho. "off" desliga tudo.
 */
object A11yReader {
    const val MODE = "a11y_mode"
    const val MIN_LINES = 6

    class Node(val text: String, val l: Int, val t: Int, val r: Int, val b: Int)

    /** SEMPRE desligado: o modo "use" (12/11) juntava cartões lado a lado numa linha só e sujou nomes/clubes; o valor guardado é ignorado. */
    @Suppress("UNUSED_PARAMETER")
    fun mode(ctx: android.content.Context): String = "off"

    /** Percorre a janela do jogo (nunca o próprio app) e devolve os nós visíveis com texto. Chamar logo após o screenshot. */
    fun snapshot(root: AccessibilityNodeInfo?, ownPkg: String): List<Node>? {
        if (root == null) return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg == ownPkg || pkg.startsWith("com.android.systemui")) return null
        val out = ArrayList<Node>(); val seen = HashSet<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>(); stack.addLast(root)
        var total = 0
        while (stack.isNotEmpty() && total < A11yProbe.MAX_NODES) {
            val n = stack.removeLast(); total++
            if (!n.isVisibleToUser) continue
            val txt = n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (txt != null) {
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0 && seen.add("$txt|${r.left}|${r.top}")) out.add(Node(txt, r.left, r.top, r.right, r.bottom))
            }
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.addLast(it) }
        }
        return out
    }

    /** Nós → OcrResult normalizado por [w]×[h] (tamanho do screenshot). Palavras dividem a largura do nó em proporção ao tamanho. */
    fun toOcr(nodes: List<Node>, w: Int, h: Int): OcrResult {
        if (w <= 0 || h <= 0) return OcrResult(emptyList(), emptyList())
        val toks = ArrayList<OcrToken>()
        for (n in nodes) {
            val l = n.l.coerceIn(0, w); val r = n.r.coerceIn(0, w); val t = n.t.coerceIn(0, h); val b = n.b.coerceIn(0, h)
            if (r <= l || b <= t) continue
            val words = n.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val total = words.sumOf { it.length + 1 }.toFloat()
            var x = l.toFloat(); val span = (r - l).toFloat()
            for (wd in words) {
                val ww = span * (wd.length + 1) / total
                toks.add(OcrToken(wd, x / w, t.toFloat() / h, (x + ww) / w, b.toFloat() / h))
                x += ww
            }
        }
        // linhas: mesma altura do centro (metade da altura do menor token), da esquerda para a direita
        val sorted = toks.sortedWith(compareBy({ it.yc }, { it.l }))
        val rows = ArrayList<MutableList<OcrToken>>()
        for (tk in sorted) {
            val row = rows.lastOrNull()
            if (row != null && kotlin.math.abs(row.map { it.yc }.average().toFloat() - tk.yc) <= minOf(row.minOf { it.h }, tk.h) * 0.5f) row.add(tk) else rows.add(mutableListOf(tk))
        }
        val lines = rows.map { row ->
            val rs = row.sortedBy { it.l }
            OcrLine(joinRow(rs), rs.minOf { it.l }, rs.minOf { it.t }, rs.maxOf { it.r }, rs.maxOf { it.b }, rs)
        }
        return OcrResult(lines, lines.flatMap { it.tokens })
    }

    /** Une só o que o OCR também junta: "1", "-", "1" → "1-1". O resto fica separado por espaço. */
    fun joinRow(row: List<OcrToken>): String {
        val sb = StringBuilder()
        for ((i, t) in row.withIndex()) {
            if (i > 0) {
                val prev = row[i - 1].text
                val glue = (t.text == "-" || t.text == "–" || t.text == ":") && prev.last().isDigit() ||
                    (prev == "-" || prev == "–" || prev == ":") && t.text.first().isDigit() && i >= 2 && row[i - 2].text.last().isDigit()
                if (!glue) sb.append(' ')
            }
            sb.append(t.text)
        }
        return sb.toString()
    }

    fun usable(r: OcrResult) = r.lines.size >= MIN_LINES

    private fun key(s: String) = Txt.key(s)

    /** Linhas do OCR que não existem na acessibilidade (fundo, banner, troca letra↔número) e vice-versa; para o log de prova. */
    fun compare(ocr: OcrResult, a11y: OcrResult): String {
        val a = a11y.lines.map { key(it.text) }.filter { it.isNotEmpty() }.toSet()
        val o = ocr.lines.map { key(it.text) }.filter { it.isNotEmpty() }.toSet()
        val onlyOcr = ocr.lines.filter { key(it.text).let { k -> k.isNotEmpty() && k !in a && a.none { x -> x.contains(k) || k.contains(x) } } }
        val onlyA = a11y.lines.filter { key(it.text).let { k -> k.isNotEmpty() && k !in o && o.none { x -> x.contains(k) || k.contains(x) } } }
        return "a11y ${a11y.lines.size} linhas × OCR ${ocr.lines.size}: só no OCR ${onlyOcr.size}" +
            (if (onlyOcr.isNotEmpty()) " (${onlyOcr.take(3).joinToString(" | ") { it.text.take(30) }})" else "") +
            ", só na acessibilidade ${onlyA.size}" + (if (onlyA.isNotEmpty()) " (${onlyA.take(3).joinToString(" | ") { it.text.take(30) }})" else "")
    }
}

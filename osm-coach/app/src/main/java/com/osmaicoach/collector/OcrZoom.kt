package com.osmaicoach.collector

import android.graphics.Bitmap
import android.graphics.Color
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Segunda leitura AMPLIADA dos números (melhoria 1.1): quando a 1ª leitura não fecha a conta, recorta só a região, deixa em cinza com contraste
 * esticado (inverte quando o texto é claro sobre fundo escuro), amplia 3× e lê de novo. Só vale se a releitura passar nas MESMAS checagens do leitor
 * (J=V+E+D e Pts=3V+E na Classificação; faixa escrita = número no painel de Tática; placar "N-M" no Resultado); senão a 1ª leitura fica como está.
 */
object OcrZoom {
    const val SCALE = 3
    val fixes = AtomicInteger(0)
    val tries = AtomicInteger(0)

    // ---- imagem (puro: testável com IntArray)
    /** Luminância 0..255 de cada pixel ARGB. */
    fun gray(px: IntArray): IntArray = IntArray(px.size) { i -> val c = px[i]; ((0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c))).toInt().coerceIn(0, 255) }

    /** Estica o contraste (percentis 5–95) e inverte se o fundo é escuro (texto claro): o resultado é texto escuro em fundo claro. */
    fun stretch(gray: IntArray): IntArray {
        if (gray.isEmpty()) return gray
        val sorted = gray.sortedArray()
        val lo = sorted[(sorted.size * 0.05).toInt().coerceIn(0, sorted.size - 1)]
        val hi = sorted[(sorted.size * 0.95).toInt().coerceIn(0, sorted.size - 1)]
        val span = maxOf(1, hi - lo)
        val out = IntArray(gray.size) { i -> ((gray[i] - lo) * 255 / span).coerceIn(0, 255) }
        val dark = out.average() < 110.0          // maioria escura = fundo escuro com texto claro
        if (dark) for (i in out.indices) out[i] = 255 - out[i]
        return out
    }

    /** Recorta a região normalizada [l,t,r,b], aplica cinza+contraste e amplia [SCALE]×. */
    fun prepare(src: Bitmap, box: FloatArray): Bitmap? {
        val x0 = (box[0] * src.width).toInt().coerceIn(0, src.width - 2); val y0 = (box[1] * src.height).toInt().coerceIn(0, src.height - 2)
        val x1 = (box[2] * src.width).toInt().coerceIn(x0 + 2, src.width); val y1 = (box[3] * src.height).toInt().coerceIn(y0 + 2, src.height)
        val w = x1 - x0; val h = y1 - y0
        if (w < 4 || h < 4) return null
        val px = IntArray(w * h); src.getPixels(px, 0, w, x0, y0, w, h)
        val g = stretch(gray(px))
        val out = IntArray(w * h) { i -> Color.rgb(g[i], g[i], g[i]) }
        val small = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        val big = Bitmap.createScaledBitmap(small, w * SCALE, h * SCALE, true)
        if (big !== small) small.recycle()
        return big
    }

    /** Lê a região ampliada e devolve os tokens/linhas com as coordenadas de VOLTA no quadro inteiro. */
    suspend fun readRegion(src: Bitmap, box: FloatArray): OcrResult? {
        val big = prepare(src, box) ?: return null
        tries.incrementAndGet()
        val r = try { OcrEngine.read(big) } finally { big.recycle() }
        val bw = box[2] - box[0]; val bh = box[3] - box[1]
        fun mx(x: Float) = box[0] + x * bw
        fun my(y: Float) = box[1] + y * bh
        return OcrResult(
            r.lines.map { l -> OcrLine(l.text, mx(l.l), my(l.t), mx(l.r), my(l.b), l.tokens.map { t -> OcrToken(t.text, mx(t.l), my(t.t), mx(t.r), my(t.b)) }) },
            r.tokens.map { t -> OcrToken(t.text, mx(t.l), my(t.t), mx(t.r), my(t.b)) }
        )
    }

    // ---- checagens (as mesmas do leitor)
    private fun intOf(s: String): Int? = s.trim().takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() } }?.toIntOrNull()

    /** J=V+E+D e Pts=3V+E, 5 números lidos. */
    fun rowConfirmed(ints: List<Int>): Boolean = ints.size >= 5 && ints[0] <= 80 && ints[0] == ints[1] + ints[2] + ints[3] && ints[4] == 3 * ints[1] + ints[2]

    /** Aceita a releitura da linha? Só se fecha a conta; ou se a 1ª leitura não tinha solução única e a nova tem. */
    fun acceptRow(old: List<Int>, new: List<Int>): Boolean =
        rowConfirmed(new) || (!rowConfirmed(old) && League.solve(old) == null && new.size >= 4 && (League.ptsMissing(new, null) != null || League.solve(new) != null))

    private fun rowInts(tokens: List<OcrToken>, yc: Float): List<Int> =
        tokens.filter { abs(it.yc - yc) <= 0.045f && it.xc > 0.72f && it.xc < 0.94f }.sortedBy { it.xc }.mapNotNull { intOf(it.text) }

    /** Linhas da Classificação (yc do nome) cuja conta não fecha. */
    fun weakRows(o: OcrResult): List<Float> {
        val cand = o.lines.filter { it.l in 0.04f..0.40f && it.yc in 0.285f..0.955f && Txt.letters(it.text) >= 2 }.sortedBy { it.yc }
        val heads = ArrayList<OcrLine>()
        for (ln in cand) { val h = heads.lastOrNull(); if (h == null || ln.yc - h.yc > 0.062f) heads.add(ln) }
        return heads.map { it.yc }.filter { y -> val r = rowInts(o.tokens, y); !rowConfirmed(r) || League.goalsContradict(r, League.goalsAt(o.tokens, y)) }
    }

    private fun log(msg: String) { runCatching { Diag.log("Releitura ampliada: $msg") } }

    // ---- orquestração
    suspend fun refine(bmp: Bitmap, ocr: OcrResult, ctx: android.content.Context? = null): OcrResult {
        return try {
            var o = ocr
            if (League.isStandingsScreen(o)) o = refineStandings(bmp, o, ctx)
            o = refineTactic(bmp, o, ctx)
            o = refineScore(bmp, o, ctx)
            o
        } catch (e: Exception) { ocr }
    }

    private suspend fun refineStandings(bmp: Bitmap, o: OcrResult, ctx: android.content.Context?): OcrResult {
        var aiCalls = 0
        val weak = weakRows(o).take(6)      // teto por quadro: custo limitado
        if (weak.isEmpty()) return o
        var cur = o
        for (y in weak) {
            val old = rowInts(cur.tokens, y)
            val z = readRegion(bmp, floatArrayOf(0.70f, (y - 0.04f).coerceAtLeast(0f), 0.99f, (y + 0.04f).coerceAtMost(1f))) ?: continue
            val new = rowInts(z.tokens, y)
            val oldBad = League.goalsContradict(old, League.goalsAt(cur.tokens, y))
            val newGoals = League.goalsAt(z.tokens, y) ?: League.goalsAt(cur.tokens, y)
            val ok = if (oldBad) rowConfirmed(new) && new != old && !League.goalsContradict(new, newGoals) else acceptRow(old, new)
            if (!ok) {
                // 1.5: a releitura ampliada também não fecha → a IA com imagem julga SÓ este recorte (só se passar nas mesmas contas e não contradisser o lido)
                if (ctx != null && aiCalls < 2 && old.isNotEmpty()) {
                    aiCalls++
                    AiJudge.standingsRow(ctx, bmp, y, old)?.let { ai ->
                        val xs = listOf(0.76f, 0.80f, 0.84f, 0.88f, 0.92f)
                        val toks = ai.mapIndexed { i, v -> OcrToken(v.toString(), xs[i] - 0.012f, y - 0.01f, xs[i] + 0.012f, y + 0.01f) }
                        cur = OcrResult(cur.lines, cur.tokens.filterNot { abs(it.yc - y) <= 0.045f && it.xc > 0.72f && it.xc < 0.94f } + toks)
                    }
                }
                continue
            }
            val zt = z.tokens.filter { abs(it.yc - y) <= 0.045f && it.xc > 0.70f }
            cur = OcrResult(cur.lines, cur.tokens.filterNot { abs(it.yc - y) <= 0.045f && it.xc > 0.70f } + zt)
            fixes.incrementAndGet()
            log("Classificação, linha y=${"%.2f".format(y)}: $old → $new")
        }
        return cur
    }

    /** Painel de Tática: rótulo lido mas número da caixa à direita não veio → relê só a caixa. Só aceita se a faixa escrita bate com o número. */
    private suspend fun refineTactic(bmp: Bitmap, o: OcrResult, ctx: android.content.Context?): OcrResult {
        val aiBands = HashMap<String, String?>(); val aiLab = HashMap<String, Float>()
        val mid = o.lines.filter { it.xc in 0.42f..0.58f }
        val known = Parsers.tacticPanel(o)
        var cur = o
        val sliders = listOf(Triple("pressure", "pressao", { v: Int -> Osm.pressureLabel(v) }), Triple("mentality", "estilo", { v: Int -> Osm.mentalityLabel(v) }), Triple("tempo", "tempor", { v: Int -> Osm.tempoLabel(v) }))
        for ((key, word, labelOf) in sliders) {
            if (known.containsKey(key)) continue
            val lab = mid.filter { val n = Txt.norm(it.text).replace("?", "").trim(); if (key == "mentality") n == "estilo" else n.contains(word) && !n.contains("estilo de jogo") }.singleOrNull() ?: continue
            val sub = mid.filter { it !== lab && it.yc > lab.yc && it.yc - lab.yc <= 0.08f }.minByOrNull { it.yc - lab.yc } ?: continue
            val z = readRegion(bmp, floatArrayOf(0.86f, (lab.yc + 0.10f).coerceAtMost(0.98f), 1f, (lab.yc + 0.28f).coerceAtMost(1f))) ?: continue
            val box = z.tokens.mapNotNull { t -> intOf(t.text)?.takeIf { it in 0..100 && it.toString().length <= 3 }?.let { Pair(t, it) } }.minByOrNull { abs((it.first.yc - lab.yc) - 0.19f) }
            if (box == null || Txt.norm(sub.text).replace("?", "").trim() != Txt.norm(labelOf(box.second))) { aiBands[key] = sub.text; aiLab[key] = lab.yc; continue }   // faixa escrita ≠ número: descarta (a IA pode julgar depois)
            cur = OcrResult(cur.lines, cur.tokens + OcrToken(box.second.toString(), 0.93f, box.first.t, 0.97f, box.first.b))
            fixes.incrementAndGet()
            log("painel de Tática, $key = ${box.second} (faixa '${sub.text.trim()}' confere)")
        }
        if (ctx != null && aiBands.isNotEmpty()) {
            for ((k, v) in AiJudge.tactic(ctx, bmp, aiBands)) {
                val y = aiLab[k]?.plus(0.19f) ?: continue
                cur = OcrResult(cur.lines, cur.tokens + OcrToken(v.toString(), 0.93f, 0.93f.let { y - 0.012f }, 0.97f, y + 0.012f))
                fixes.incrementAndGet()
            }
        }
        return cur
    }

    private val RX_SCORE = Regex("^(\\d{1,2})\\s*[-–—]\\s*(\\d{1,2})$")

    /** Página de Resultado (cabeçalho Jornada/fase) sem placar lido: relê a região do placar. Aceita só "N-M" com os dois lados 0..15. */
    private suspend fun refineScore(bmp: Bitmap, o: OcrResult, ctx: android.content.Context?): OcrResult {
        val header = o.lines.any { it.yc < 0.2f && Txt.norm(it.text).let { n -> n.startsWith("jornada") || Fixtures.isStage(it.text) } }
        if (!header) return o
        val hasScore = o.lines.any { it.xc in 0.4f..0.6f && it.yc in 0.18f..0.34f && RX_SCORE.find(it.text.trim()) != null } ||
            o.tokens.count { t -> intOf(t.text)?.let { it in 0..15 } == true && t.yc in 0.19f..0.33f && t.xc in 0.40f..0.60f } >= 2
        if (hasScore) return o
        val z = readRegion(bmp, floatArrayOf(0.36f, 0.17f, 0.64f, 0.35f))
        val norm = Regex("\\s*[:|]\\s*")
        val line = z?.lines?.firstOrNull { RX_SCORE.find(it.text.trim().replace(norm, "-")) != null }
        val m = line?.let { RX_SCORE.find(it.text.trim().replace(norm, "-")) }
        if (m == null || m.groupValues[1].toInt() > 15 || m.groupValues[2].toInt() > 15) {
            // 1.5: a ampliação também não leu o placar → a IA julga só o recorte do placar (aceita só 0..15 e sem contradizer um lado já lido)
            if (ctx == null) return o
            val side = o.tokens.filter { t -> intOf(t.text)?.let { it in 0..15 } == true && t.yc in 0.19f..0.33f && t.xc in 0.40f..0.60f }
            val l = side.filter { it.xc < 0.5f }.maxByOrNull { it.xc }?.let { intOf(it.text) }; val r = side.filter { it.xc >= 0.5f }.minByOrNull { it.xc }?.let { intOf(it.text) }
            val ai = AiJudge.score(ctx, bmp, l, r) ?: return o
            fixes.incrementAndGet()
            return OcrResult(o.lines + OcrLine("${ai.first}-${ai.second}", 0.46f, 0.22f, 0.54f, 0.26f), o.tokens)
        }
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
        if (a > 15 || b > 15) return o
        fixes.incrementAndGet()
        log("placar do Resultado lido na ampliação: $a-$b")
        return OcrResult(o.lines + OcrLine("$a-$b", 0.46f, line!!.t, 0.54f, line.b), o.tokens)
    }
}

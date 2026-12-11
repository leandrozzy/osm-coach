package com.osmaicoach.collector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Banco de prints com a resposta certa (melhoria 1.3). Guarda o print original (PNG, resolução cheia) + o tipo da tela + os valores que o OCR leu;
 * o usuário corrige UMA vez o que está errado (a "verdade"); o botão "Testar leitura" relê todos os prints com o OCR ATUAL e mostra o % de acerto
 * por tela e por campo, e a diferença para o último teste. Tudo local (pasta `refbank/` do app); nada sai do aparelho.
 * Campos medidos: Classificação (nome/J/V/E/D/Pts/gols por linha), painel de Tática (sliders, marcação, fora-de-jogo), Resultado (times e placar).
 */
object RefBank {
    private const val DIR = "refbank"
    private const val LAST = "refbank_last.json"
    /** Pedido de captura: o PRÓXIMO print de tela com campos medidos que o Pipeline processar é guardado (e o pedido some). */
    val armed = AtomicBoolean(false)

    class Ref(val id: String, val type: String, val at: Long, val w: Int, val h: Int, val read: Map<String, String>, val truth: Map<String, String>?, val note: String)

    // ---- valores medidos (puro: só OcrResult)
    /** Tipo da tela de referência (null = tela sem campos medidos). */
    fun kindOf(ocr: OcrResult, type: ScreenType): String? = when {
        League.isStandingsScreen(ocr) -> "classificacao"
        Parsers.isTacticPanel(ocr) -> "tatica"
        type == ScreenType.RESULT || ocr.lines.any { l -> l.yc < 0.2f && Txt.norm(l.text).startsWith("jornada") } -> "resultado"
        else -> null
    }

    fun values(kind: String, ocr: OcrResult): Map<String, String> {
        val out = java.util.TreeMap<String, String>()
        when (kind) {
            "classificacao" -> League.readStandings(ocr)?.forEach { r ->
                val p = "p%02d".format(r.rank)
                out["$p.clube"] = r.club; out["$p.j"] = r.j.toString(); out["$p.v"] = r.v.toString(); out["$p.e"] = r.e.toString(); out["$p.d"] = r.d.toString(); out["$p.pts"] = r.pts.toString()
                r.gf?.let { out["$p.gp"] = it.toString() }; r.ga?.let { out["$p.gc"] = it.toString() }
            }
            "tatica" -> Parsers.tacticPanel(ocr).forEach { (k, v) -> out[k] = v }
            "resultado" -> Parsers.matchResult(ocr).matchReport?.let { m ->
                m.homeTeam?.let { out["casa"] = it }; m.awayTeam?.let { out["fora"] = it }
                m.scoreHome?.let { out["gols_casa"] = it.toString() }; m.scoreAway?.let { out["gols_fora"] = it.toString() }
                m.round?.let { out["rodada"] = it.toString() }
            }
        }
        return out
    }

    /** Nome do campo sem a posição (para somar por coluna): "p03.pts" → "pts". */
    fun fieldOf(key: String): String = key.substringAfter('.', key)

    // ---- pontuação (puro)
    class Score(val total: Int, val ok: Int, val byField: Map<String, Pair<Int, Int>>, val missing: List<String>, val wrong: List<String>) {
        val pct: Int get() = if (total == 0) 0 else Math.round(100.0 * ok / total).toInt()
    }

    private fun same(a: String, b: String) = Txt.key(a) == Txt.key(b)

    /** Compara a leitura com a verdade: campo da verdade ausente na leitura = "não lido"; valor diferente = "errado". Campo lido que não está na verdade não conta. */
    fun score(truth: Map<String, String>, read: Map<String, String>): Score {
        var ok = 0; val by = HashMap<String, IntArray>(); val miss = ArrayList<String>(); val wrong = ArrayList<String>()
        for ((k, tv) in truth) {
            val f = fieldOf(k); val c = by.getOrPut(f) { IntArray(2) }; c[1]++
            val rv = read[k]
            when {
                rv == null -> miss.add(k)
                same(rv, tv) -> { ok++; c[0]++ }
                else -> wrong.add("$k: leu '$rv', certo '$tv'")
            }
        }
        return Score(truth.size, ok, by.mapValues { Pair(it.value[0], it.value[1]) }, miss, wrong)
    }

    // ---- armazenamento
    private fun dir(ctx: Context) = File(ctx.filesDir, DIR).apply { mkdirs() }

    fun list(ctx: Context): List<Ref> = (dir(ctx).listFiles { f -> f.name.endsWith(".json") && f.name != LAST }?.toList().orEmpty()).mapNotNull { f ->
        runCatching {
            val j = JSONObject(f.readText())
            fun mp(o: JSONObject?) = o?.let { x -> x.keys().asSequence().associateWith { x.optString(it) } }
            Ref(j.getString("id"), j.getString("type"), j.optLong("at"), j.optInt("w"), j.optInt("h"), mp(j.optJSONObject("read")).orEmpty(), mp(j.optJSONObject("truth")), j.optString("note"))
        }.getOrNull()
    }.sortedByDescending { it.at }

    private fun write(ctx: Context, r: Ref) {
        val j = JSONObject().put("id", r.id).put("type", r.type).put("at", r.at).put("w", r.w).put("h", r.h).put("read", JSONObject(r.read as Map<*, *>)).put("note", r.note)
        r.truth?.let { j.put("truth", JSONObject(it as Map<*, *>)) }
        File(dir(ctx), r.id + ".json").writeText(j.toString())
    }

    fun png(ctx: Context, id: String) = File(dir(ctx), "$id.png")

    /** Guarda o print (PNG na resolução original) com os valores lidos agora. Devolve null se a tela não tem campos medidos. */
    fun capture(ctx: Context, bmp: Bitmap, ocr: OcrResult, type: ScreenType, now: Long = System.currentTimeMillis(), manual: Boolean = false): Ref? {
        val kind = kindOf(ocr, type) ?: (if (manual) "outro" else return null)
        val vals = values(kind, ocr)
        val id = "$kind-$now"
        File(dir(ctx), "$id.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val r = Ref(id, kind, now, bmp.width, bmp.height, vals, null, "")
        write(ctx, r)
        Diag.log("Print de referência guardado: $kind (${vals.size} campo(s) lidos, ${bmp.width}×${bmp.height})")
        return r
    }

    /** Confirma/corrige: [truth] vira a verdade do print (campos que o usuário não mexeu ficam como a leitura). */
    fun saveTruth(ctx: Context, id: String, truth: Map<String, String>) {
        val r = list(ctx).firstOrNull { it.id == id } ?: return
        write(ctx, Ref(r.id, r.type, r.at, r.w, r.h, r.read, truth.filterValues { it.isNotBlank() }, r.note))
    }

    fun label(kind: String) = when (kind) { "classificacao" -> "Classificação"; "tatica" -> "Painel de Tática"; "resultado" -> "Resultado"; "outro" -> "Outra tela (escolha o tipo)"; else -> kind }
    val KINDS = listOf("classificacao", "tatica", "resultado", "outro")

    /** Troca o tipo do print (o app pode ter classificado errado) e relê os valores com esse tipo; a verdade antiga é descartada. */
    suspend fun retype(ctx: Context, id: String, kind: String): Boolean {
        val r = list(ctx).firstOrNull { it.id == id } ?: return false
        val bmp = BitmapFactory.decodeFile(png(ctx, id).absolutePath) ?: return false
        return try {
            val ocr = OcrZoom.refine(bmp, OcrEngine.read(bmp))
            write(ctx, Ref(r.id, kind, r.at, r.w, r.h, values(kind, ocr), null, r.note))
            Diag.log("Print de referência $id: tipo trocado para $kind"); true
        } finally { bmp.recycle() }
    }

    /** Miniatura do print para conferir no diálogo (largura máx. 1000 px). */
    fun thumb(ctx: Context, id: String): Bitmap? = runCatching {
        val f = png(ctx, id).absolutePath
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f, o)
        val ss = (o.outWidth / 1000).coerceAtLeast(1)
        BitmapFactory.decodeFile(f, BitmapFactory.Options().apply { inSampleSize = ss })
    }.getOrNull()

    fun delete(ctx: Context, id: String) { File(dir(ctx), "$id.json").delete(); png(ctx, id).delete() }

    // ---- teste
    class Run(val at: Long, val prints: Int, val total: Int, val ok: Int, val byKind: Map<String, Pair<Int, Int>>, val byField: Map<String, Pair<Int, Int>>, val details: List<String>) {
        val pct: Int get() = if (total == 0) 0 else Math.round(100.0 * ok / total).toInt()
        fun toJson() = JSONObject().put("at", at).put("prints", prints).put("total", total).put("ok", ok)
            .put("kind", JSONObject(byKind.mapValues { JSONArray(listOf(it.value.first, it.value.second)) } as Map<*, *>))
            .put("field", JSONObject(byField.mapValues { JSONArray(listOf(it.value.first, it.value.second)) } as Map<*, *>))
            .put("details", JSONArray(details.take(40)))
    }

    fun lastRun(ctx: Context): Run? = runCatching {
        val j = JSONObject(File(dir(ctx), LAST).readText())
        fun pairs(o: JSONObject) = o.keys().asSequence().associateWith { o.getJSONArray(it).let { a -> Pair(a.getInt(0), a.getInt(1)) } }
        val d = j.optJSONArray("details")
        Run(j.getLong("at"), j.getInt("prints"), j.getInt("total"), j.getInt("ok"), pairs(j.getJSONObject("kind")), pairs(j.getJSONObject("field")), (0 until (d?.length() ?: 0)).map { d!!.getString(it) })
    }.getOrNull()

    /** Relê todos os prints COM VERDADE usando o OCR atual (mesma ordem do Pipeline: leitura + releitura ampliada) e mede o acerto. */
    suspend fun test(ctx: Context): Pair<Run, Run?> {
        val prev = lastRun(ctx)
        var total = 0; var ok = 0; var prints = 0
        val byKind = HashMap<String, IntArray>(); val byField = HashMap<String, IntArray>(); val details = ArrayList<String>()
        for (r in list(ctx)) {
            val truth = r.truth ?: continue
            val bmp = BitmapFactory.decodeFile(png(ctx, r.id).absolutePath) ?: continue
            try {
                val ocr = OcrZoom.refine(bmp, OcrEngine.read(bmp))
                val sc = score(truth, values(r.type, ocr))
                prints++; total += sc.total; ok += sc.ok
                byKind.getOrPut(r.type) { IntArray(2) }.also { it[0] += sc.ok; it[1] += sc.total }
                for ((f, p) in sc.byField) byField.getOrPut(f) { IntArray(2) }.also { it[0] += p.first; it[1] += p.second }
                details.addAll(sc.wrong.map { "${r.type} ${r.id.takeLast(6)} • $it" } + sc.missing.map { "${r.type} ${r.id.takeLast(6)} • $it: não lido" })
            } finally { bmp.recycle() }
        }
        val run = Run(System.currentTimeMillis(), prints, total, ok, byKind.mapValues { Pair(it.value[0], it.value[1]) }, byField.mapValues { Pair(it.value[0], it.value[1]) }, details)
        File(dir(ctx), LAST).writeText(run.toJson().toString())
        Diag.log("Teste de leitura: $prints print(s), ${run.pct}% de acerto (${ok} de $total campos)" + (prev?.let { " • antes ${it.pct}%" } ?: ""))
        return Pair(run, prev)
    }

    fun summaryText(run: Run, prev: Run?): String {
        val sb = StringBuilder("Acerto geral: ${run.pct}% (${run.ok} de ${run.total} campos em ${run.prints} print(s))")
        prev?.let { val d = run.pct - it.pct; sb.append(if (it.total == 0) "" else " • diferença para o último teste: ${if (d > 0) "+" else ""}$d pontos (antes ${it.pct}%)") }
        sb.append("\nPor tela:")
        for ((k, v) in run.byKind.entries.sortedBy { it.key }) sb.append("\n• $k: ${pct(v)}% (${v.first}/${v.second})" + (prev?.byKind?.get(k)?.let { " [antes ${pct(it)}%]" } ?: ""))
        sb.append("\nPor campo:")
        for ((k, v) in run.byField.entries.sortedBy { it.key }) sb.append("\n• $k: ${pct(v)}% (${v.first}/${v.second})" + (prev?.byField?.get(k)?.let { " [antes ${pct(it)}%]" } ?: ""))
        if (run.details.isNotEmpty()) { sb.append("\nErros:"); run.details.take(12).forEach { sb.append("\n– ").append(it) } }
        return sb.toString()
    }
    private fun pct(p: Pair<Int, Int>) = if (p.second == 0) 0 else Math.round(100.0 * p.first / p.second).toInt()
}

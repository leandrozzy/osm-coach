package com.osmaicoach.collector

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * IA com imagem só como JUIZ do que não fecha (melhoria 1.5): quando uma leitura falha nas checagens mesmo depois da releitura ampliada, manda só o RECORTE
 * dessa parte (linha da Classificação, painel de Tática, placar) para a IA com imagem já configurada (ordem do `AiClient`), pedindo JSON de esquema fixo.
 * A resposta só é aceita se passar nas MESMAS checagens do leitor e NÃO contradisser o que já foi lido com confiança; senão é descartada.
 * Teto de chamadas por dia (Ajustes), uma tentativa por recorte em 10 min, no máximo 2 por quadro e orçamento de tempo curto (nunca trava a leitura).
 */
object AiJudge {
    const val ON = "aijudge_on"
    const val CAP = "aijudge_cap"
    const val DEFAULT_CAP = 10
    private const val BUDGET_MS = 20_000L
    private val tried = HashMap<String, Long>()
    val fixes = java.util.concurrent.atomic.AtomicInteger(0)

    /** Padrão DESLIGADO: manda imagem à IA, então só com opção explícita (auditoria 544–566). */
    fun enabled(ctx: Context) = Settings.get(ctx, ON, "0") == "1"
    fun cap(ctx: Context) = Settings.get(ctx, CAP, DEFAULT_CAP.toString()).toIntOrNull()?.coerceIn(0, 200) ?: DEFAULT_CAP
    private fun dayKey() = "aijudge_n_" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    fun usedToday(ctx: Context) = Settings.get(ctx, dayKey(), "0").toIntOrNull() ?: 0
    private fun bump(ctx: Context) = Settings.put(ctx, dayKey(), (usedToday(ctx) + 1).toString())

    private fun budgetOk(ctx: Context, sig: String, now: Long): Boolean {
        if (!enabled(ctx) || usedToday(ctx) >= cap(ctx)) return false
        if (AiClient.providerOrder(ctx, true).isEmpty()) return false
        if (now - (tried[sig] ?: 0L) < 10 * 60_000L) return false
        tried[sig] = now
        if (tried.size > 200) tried.entries.removeAll { now - it.value > 10 * 60_000L }
        return true
    }

    private fun jpeg(bmp: Bitmap, box: FloatArray): ByteArray? {
        val x0 = (box[0] * bmp.width).toInt().coerceIn(0, bmp.width - 2); val y0 = (box[1] * bmp.height).toInt().coerceIn(0, bmp.height - 2)
        val x1 = (box[2] * bmp.width).toInt().coerceIn(x0 + 2, bmp.width); val y1 = (box[3] * bmp.height).toInt().coerceIn(y0 + 2, bmp.height)
        val crop = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val big = Bitmap.createScaledBitmap(crop, (x1 - x0) * 2, (y1 - y0) * 2, true)
        val out = ByteArrayOutputStream(); big.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (big !== crop) big.recycle(); crop.recycle()
        return out.toByteArray()
    }

    private suspend fun ask(ctx: Context, prompt: String, img: ByteArray): JSONObject? {
        bump(ctx)
        val r = AiClient.ask(ctx, prompt, img, BUDGET_MS)
        if (!r.ok) return null
        return AiClient.parseJson(r.text)
    }

    // ---- aceitação (puro: as mesmas checagens do leitor + sem contradizer o que foi lido)
    /** `old` = números já lidos (podem estar incompletos/errados); a IA só vale se fecha J=V+E+D e Pts=3V+E e se os números lidos aparecem nela, na ordem. */
    fun acceptRow(old: List<Int>, ai: List<Int>): Boolean {
        if (ai.size != 5 || !OcrZoom.rowConfirmed(ai)) return false
        var k = 0
        for (c in ai) if (k < old.size && old[k] == c) k++
        // um número lido que a IA não tem = contradiz a leitura; aceita só se TODOS os lidos estão na resposta
        return k == old.size
    }

    /** Placar "N-M" (0..15 cada). Se uma leitura parcial já tinha um dos lados, a IA não pode discordar dele. */
    fun acceptScore(oldLeft: Int?, oldRight: Int?, a: Int, b: Int): Boolean = a in 0..15 && b in 0..15 && (oldLeft == null || oldLeft == a) && (oldRight == null || oldRight == b)

    /** Slider só vale se a faixa escrita sob o rótulo bate com o número que a IA leu (a mesma checagem do leitor). */
    fun acceptSlider(v: Int, writtenBand: String?, labelOf: (Int) -> String): Boolean = v in 0..100 && writtenBand != null && Txt.norm(writtenBand).replace("?", "").trim() == Txt.norm(labelOf(v))

    // ---- usos
    suspend fun standingsRow(ctx: Context, bmp: Bitmap, yc: Float, old: List<Int>, now: Long = System.currentTimeMillis()): List<Int>? {
        if (!budgetOk(ctx, "row:${old.joinToString(",")}:${(yc * 100).toInt()}", now)) return null
        val img = jpeg(bmp, floatArrayOf(0f, (yc - 0.05f).coerceAtLeast(0f), 1f, (yc + 0.05f).coerceAtMost(1f))) ?: return null
        val j = ask(ctx, "Esta imagem é UMA linha da tabela de Classificação de um jogo de futebol (colunas: J jogos, V vitórias, E empates, D derrotas, Pts pontos, depois gols). " +
            "Leia SÓ os números J, V, E, D e Pts desta linha. Responda APENAS JSON: {\"j\":0,\"v\":0,\"e\":0,\"d\":0,\"pts\":0}. Se não conseguir ler com certeza, responda {}.", img) ?: return null
        val ai = listOf("j", "v", "e", "d", "pts").map { if (j.has(it)) j.optInt(it, -1) else -1 }
        if (ai.any { it < 0 } || !acceptRow(old, ai)) { Diag.log("IA como juiz: linha da Classificação recusada (resposta $ai não fecha a conta ou contradiz o lido $old)"); return null }
        fixes.incrementAndGet(); Diag.log("IA como juiz corrigiu a Classificação: $old → $ai")
        return ai
    }

    suspend fun score(ctx: Context, bmp: Bitmap, oldLeft: Int?, oldRight: Int?, now: Long = System.currentTimeMillis()): Pair<Int, Int>? {
        if (!budgetOk(ctx, "score:$oldLeft:$oldRight", now)) return null
        val img = jpeg(bmp, floatArrayOf(0.30f, 0.15f, 0.70f, 0.37f)) ?: return null
        val j = ask(ctx, "Esta imagem é o cabeçalho de uma partida de futebol de um jogo de celular. Leia o PLACAR (gols do time da esquerda e do time da direita). Responda APENAS JSON: {\"esq\":0,\"dir\":0}. Se não conseguir ler com certeza, responda {}.", img) ?: return null
        if (!j.has("esq") || !j.has("dir")) return null
        val a = j.optInt("esq", -1); val b = j.optInt("dir", -1)
        if (!acceptScore(oldLeft, oldRight, a, b)) { Diag.log("IA como juiz: placar recusado ($a-$b)"); return null }
        fixes.incrementAndGet(); Diag.log("IA como juiz leu o placar: $a-$b")
        return Pair(a, b)
    }

    /** Devolve slider→valor aceito (só os que passam na checagem da faixa escrita). [bands] = faixa lida sob cada rótulo (pode faltar). */
    suspend fun tactic(ctx: Context, bmp: Bitmap, bands: Map<String, String?>, now: Long = System.currentTimeMillis()): Map<String, Int> {
        if (bands.isEmpty() || !budgetOk(ctx, "tac:" + bands.keys.sorted().joinToString(","), now)) return emptyMap()
        val img = jpeg(bmp, floatArrayOf(0.30f, 0.20f, 1f, 0.95f)) ?: return emptyMap()
        val j = ask(ctx, "Esta imagem é o painel de tática de um jogo de futebol de celular. Há três controles deslizantes com um número (0 a 100) numa caixa à direita: Pressão, Estilo e Temporização. " +
            "Leia SÓ esses números. Responda APENAS JSON: {\"pressao\":0,\"estilo\":0,\"temporizacao\":0}; omita o que não conseguir ler com certeza.", img) ?: return emptyMap()
        val labels = mapOf<String, (Int) -> String>("pressure" to { v -> Osm.pressureLabel(v) }, "mentality" to { v -> Osm.mentalityLabel(v) }, "tempo" to { v -> Osm.tempoLabel(v) })
        val keys = mapOf("pressure" to "pressao", "mentality" to "estilo", "tempo" to "temporizacao")
        val out = HashMap<String, Int>()
        for ((k, jk) in keys) {
            if (k !in bands || !j.has(jk)) continue
            val v = j.optInt(jk, -1)
            if (acceptSlider(v, bands[k], labels.getValue(k))) out[k] = v
        }
        if (out.isNotEmpty()) { fixes.incrementAndGet(); Diag.log("IA como juiz leu o painel de Tática: $out") }
        return out
    }
}

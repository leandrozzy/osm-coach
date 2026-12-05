package com.osmaicoach.collector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File

/**
 * Escudos da BATALHA. Meu escudo: o padrão (UZMITÃO) ou o que o usuário escolheu em Ajustes (arquivo `battle_my_crest.png`).
 * Escudo do adversário: recortado do cabeçalho da tela de resultados da batalha (ao lado do "VS") e guardado por nome da equipe;
 * sem recorte confiável fica a inicial (nunca inventa escudo).
 */
object BattleCrops {
    private fun dir(ctx: Context) = File(ctx.filesDir, "battle_crests").apply { mkdirs() }
    fun myFile(ctx: Context) = File(dir(ctx), "my.png")
    fun teamFile(ctx: Context, team: String) = File(dir(ctx), "t_" + Txt.key(team).take(40) + ".png")

    fun myBitmap(ctx: Context): Bitmap? = myFile(ctx).takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    fun teamBitmap(ctx: Context, team: String): Bitmap? =
        teamFile(ctx, team).takeIf { team.isNotBlank() && it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }

    /** Escudo escolhido pelo usuário (arquivo original, reduzido a 256 px). */
    fun setMine(ctx: Context, uri: Uri): Boolean = runCatching {
        val src = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return false
        val s = 256f / maxOf(src.width, src.height)
        val out = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true) else src
        myFile(ctx).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        UiBus.bump(); true
    }.getOrDefault(false)

    fun resetMine(ctx: Context) { myFile(ctx).delete(); UiBus.bump() }

    /** Caixas relativas dos dois escudos do cabeçalho da batalha (esquerda, direita), a partir da linha do "VS". null = não é essa tela. */
    fun headerBoxes(o: OcrResult): Pair<FloatArray, FloatArray>? {
        val vs = o.lines.firstOrNull { Txt.norm(it.text).trim() == "vs" && it.xc in 0.40f..0.60f } ?: return null
        val half = 0.075f   // meia altura do escudo, em fração da altura da tela
        val y0 = (vs.yc - half).coerceAtLeast(0f); val y1 = (vs.yc + half).coerceAtMost(1f)
        return Pair(floatArrayOf(0.005f, y0, 0f, y1), floatArrayOf(0f, y0, 0.995f, y1))
    }

    /** Chamado a cada captura: se for o cabeçalho da batalha, recorta os dois escudos (uma vez por equipe; renova a cada 12 h). */
    fun fromScreen(ctx: Context, ocr: OcrResult, bmp: Bitmap) {
        val vs = Battle.parseVs(ocr).firstOrNull() ?: Battle.parse(ocr) ?: return
        val box = headerBoxes(ocr) ?: return
        val h = ((box.first[3] - box.first[1]) * bmp.height).toInt()
        if (h < 40) return
        fun cut(left: Boolean): Bitmap? {
            val y = (box.first[1] * bmp.height).toInt()
            val x = if (left) (0.005f * bmp.width).toInt() else (bmp.width - (0.005f * bmp.width).toInt() - h)
            if (x < 0 || y < 0 || x + h > bmp.width || y + h > bmp.height) return null
            val c = Bitmap.createBitmap(bmp, x, y, h, h)
            // só vale se tem conteúdo (não é um fundo liso)
            var min = 255; var max = 0
            for (i in 0 until 12) for (j in 0 until 12) { val p = c.getPixel(i * h / 12, j * h / 12); val l = (android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)) / 3; if (l < min) min = l; if (l > max) max = l }
            return if (max - min >= 40) c else null
        }
        val now = System.currentTimeMillis()
        for ((name, left) in listOf(vs.left to true, vs.right to false)) {
            if (name.isBlank()) continue
            val f = teamFile(ctx, name)
            if (f.exists() && now - f.lastModified() < 12 * 3600_000L) continue
            val c = runCatching { cut(left) }.getOrNull() ?: continue
            runCatching { f.outputStream().use { c.compress(Bitmap.CompressFormat.PNG, 100, it) }; UiBus.bump() }
        }
    }
}

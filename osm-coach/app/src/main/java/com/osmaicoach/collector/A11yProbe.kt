package com.osmaicoach.collector

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Teste da melhoria 1.2: o OSM expõe o TEXTO da interface pela acessibilidade? Só registra (nada é usado na leitura): ao tocar na bolha, percorre a árvore
 * da janela ativa e grava no diagnóstico (Ajustes → Dados → exportar; chave `a11y_probe` em "settings") quantos nós têm texto e os 30 primeiros com posição.
 */
object A11yProbe {
    const val KEY = "a11y_probe"
    const val MAX_NODES = 4000
    const val SAMPLE = 150

    class Result(val pkg: String?, val total: Int, val withText: Int, val withId: Int, val sample: List<JSONObject>, val truncated: Boolean) {
        fun verdict(): String = when {
            pkg == null -> "sem janela ativa (o OSM estava em primeiro plano?)"
            withText == 0 -> "o OSM NÃO expõe texto pela acessibilidade ($total nós, nenhum com texto): segue só o OCR"
            else -> "o OSM expõe texto: $withText de $total nós têm texto"
        }
        fun toJson(at: Long) = JSONObject().put("at", at).put("package", pkg ?: JSONObject.NULL).put("nodes", total).put("withText", withText).put("withViewId", withId)
            .put("truncated", truncated).put("verdict", verdict()).put("sample", JSONArray(sample))
    }

    fun scan(root: AccessibilityNodeInfo?): Result {
        if (root == null) return Result(null, 0, 0, 0, emptyList(), false)
        var total = 0; var withText = 0; var withId = 0; var truncated = false
        val sample = ArrayList<JSONObject>()
        val stack = ArrayDeque<AccessibilityNodeInfo>(); stack.addLast(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            total++
            if (total > MAX_NODES) { truncated = true; break }
            val txt = n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (n.viewIdResourceName != null) withId++
            if (txt != null) {
                withText++
                if (sample.size < SAMPLE) {
                    val r = Rect(); n.getBoundsInScreen(r)
                    sample.add(JSONObject().put("t", txt.take(80)).put("cls", n.className?.toString()?.substringAfterLast('.') ?: "").put("id", n.viewIdResourceName ?: JSONObject.NULL)
                        .put("l", r.left).put("t0", r.top).put("r", r.right).put("b", r.bottom))
                }
            }
            for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.addLast(it) }
        }
        return Result(root.packageName?.toString(), total, withText, withId, sample, truncated)
    }

    /** Roda o teste e grava o resultado (substitui o anterior) + uma linha no log. */
    fun run(ctx: Context, root: AccessibilityNodeInfo?) {
        val r = runCatching { scan(root) }.getOrElse { Result(null, 0, 0, 0, emptyList(), false).also { Diag.log("Teste de acessibilidade falhou: ${it}") } }
        runCatching { Settings.put(ctx, KEY, r.toJson(System.currentTimeMillis()).toString()) }
        Diag.log("Teste de acessibilidade: ${r.verdict()}")
    }
}

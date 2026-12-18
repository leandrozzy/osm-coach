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

    fun build(games: List<SlotCharts.Game>, lessons: List<String> = emptyList(), now: Long = System.currentTimeMillis(), learn: Pair<Int, Map<String, Int>>? = null, decisive: List<String> = emptyList(), tests: List<String> = emptyList()): String {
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
        out.append(oppSection(played))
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
        learn?.let { (ok, ex) ->
            out.append("\nAPRENDIZADO DO MOTOR (o que pode bonificar, punir ou vetar)\n• Entram: $ok registro(s) com partida inequívoca, resultado e tática jogada INTEIRA confirmada\n")
            if (ex.isNotEmpty()) out.append("• Ficam de fora (${ex.values.sum()}): " + ex.entries.sortedByDescending { it.value }.joinToString("; ") { "${it.key}: ${it.value}" } + "\n")
            out.append("• Os de fora continuam no total de resultados acima (descritivo), mas não influenciam formação, estilo nem slider.\n")
        }
        if (tests.isNotEmpty()) { out.append("\nTESTE CONTROLADO ENTRE DUAS TÁTICAS (empate técnico na simulação, só contra humano)\n"); tests.forEach { out.append("• ").append(it).append("\n") } }
        if (decisive.isNotEmpty()) { out.append("\nJOGO DECISIVO (pedidos à IA; só registro, NÃO pesa na tática até haver resultado confirmado)\n"); decisive.forEach { out.append("• ").append(it).append("\n") } }
        if (lessons.isNotEmpty()) { out.append("\nO QUE A IA APRENDEU (lições dos últimos jogos)\n"); lessons.forEach { out.append("• ").append(it).append("\n") } }
        out.append("\nLIMITES: amostra pequena; correlação não é causa; Liga, Copa e Batalha nunca são somadas na análise do motor.\n")
        return out.toString()
    }

    /** Cada tática (formação • estilo) separada por rival humano × CPU: jogos, pts/jogo e quantos com a tática jogada confirmada. */
    fun oppSection(played: List<SlotCharts.Game>): String {
        val rows = SlotBi.tacticsByOpponent(played)
        if (rows.isEmpty()) return ""
        val o = StringBuilder("\nTÁTICA × RIVAL HUMANO / CPU (jogos, pts/jogo, com tática jogada confirmada)\n")
        for (h in listOf(true, false)) {
            val l = rows.filter { it.human == h }; if (l.isEmpty()) continue
            o.append(if (h) "Contra HUMANO (${l.sumOf { it.n }} jogos, ${l.sumOf { it.conf }} confirmados)\n" else "Contra CPU (${l.sumOf { it.n }} jogos, ${l.sumOf { it.conf }} confirmados)\n")
            for (r in l) o.append("• ${r.tactic}: ${r.n} jogo${if (r.n != 1) "s" else ""}, ${f2(r.ppg)} pts/jogo (${r.w}V ${r.e}E ${r.d}D), ${r.conf} confirmado${if (r.conf != 1) "s" else ""}${if (r.n < 3) " — poucos jogos" else ""}\n")
        }
        o.append("  Rival não identificado (humano ou CPU) fica fora. Confirmado = tática jogada lida inteira neste jogo.\n")
        return o.toString()
    }

    fun oppJson(played: List<SlotCharts.Game>): org.json.JSONArray {
        val a = org.json.JSONArray()
        for (r in SlotBi.tacticsByOpponent(played)) a.put(JSONObject().put("tactic", r.tactic).put("rival", if (r.human) "humano" else "cpu").put("games", r.n).put("w", r.w).put("e", r.e).put("d", r.d).put("ptsPerGame", Math.round(r.ppg * 100) / 100.0).put("confirmed", r.conf))
        return a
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
        val dec = ArrayList<String>()
        for (s in 1..4) runCatching { Decisive.history(repo.dao.plan(s, "decisive")?.json).forEach { dec.add("S$s $it") } }
        val tests = ArrayList<String>()
        for (s in 1..4) runCatching {
            val a = org.json.JSONArray(repo.dao.plan(s, "exptest")?.json ?: "[]")
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { o -> tests.add("S$s J${o.optInt("round")} vs ${o.optString("rival")}: ${o.optString("a")} (já jogada ${o.optInt("usedA")}×) × ${o.optString("b")} (${o.optInt("usedB")}×) — diferença ${o.optDouble("gap")} pts; sugerida: ${o.optString("b")}") }
        }
        var ok = 0; val ex = java.util.TreeMap<String, Int>()
        for (s in 1..4) runCatching { for (p in repo.dao.tacticLogs(s)) {
            val j = runCatching { JSONObject(p.json) }.getOrNull() ?: continue
            if (p.kind.startsWith("tlog_X")) j.put("archived", true)
            if (j.isNull("result")) continue   // jogo ainda sem resultado não é "excluído": não entrou na conta
            val r = PlayedTactic.excludedReason(j); if (r == null) ok++ else ex[r] = (ex[r] ?: 0) + 1
        } }
        return build(games, lessons, learn = Pair(ok, ex), decisive = dec, tests = tests)
    }

    // ---- pasta PRÓPRIA (separada da do diagnóstico completo)
    private const val TREE = "engine_tree"
    private const val FOLDER = "OSM Coach Motor"

    fun folder(ctx: Context): android.net.Uri? = Settings.get(ctx, TREE, "").takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) }
        ?: DiagExport.folder(ctx)   // sem pasta própria: a mesma do diagnóstico normal

    fun setFolder(ctx: Context, tree: android.net.Uri?) {
        val old = Settings.get(ctx, TREE, "").takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) }   // só a própria (nunca solta a permissão da pasta do diagnóstico)
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (old != null && old != tree) runCatching { ctx.contentResolver.releasePersistableUriPermission(old, rw) }
        if (tree != null) ctx.contentResolver.takePersistableUriPermission(tree, rw)
        Settings.put(ctx, TREE, tree?.toString() ?: "")
    }

    fun folderLabel(ctx: Context): String {
        val t = folder(ctx) ?: return "Download/$FOLDER (padrão)"
        val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return t.toString()
        val path = id.substringAfter(':', "")
        return (if (id.substringBefore(':') == "primary") "" else "cartão/USB ${id.substringBefore(':')}: ") + path.ifBlank { "raiz" }
    }

    /** Salva o texto na pasta do motor (a escolhida, ou Download/OSM Coach Motor). Devolve onde salvou ou null. */
    fun save(ctx: Context, text: String): Pair<android.net.Uri, String>? {
        val name = "diagnostico-motor-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".txt"
        val r = ctx.contentResolver
        folder(ctx)?.let { tree ->
            runCatching {
                val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
                val doc = android.provider.DocumentsContract.createDocument(r, parent, "text/plain", name)
                if (doc != null) { r.openOutputStream(doc)?.use { it.write(text.toByteArray()) }; return Pair(doc, folderLabel(ctx)) }
            }
        }
        return runCatching {
            val v = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            }
            val u = r.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return null
            r.openOutputStream(u)?.use { it.write(text.toByteArray()) }
            Pair(u, "Download/$FOLDER" + if (folder(ctx) != null) " (a pasta escolhida não aceitou: escolha de novo)" else "")
        }.getOrNull()
    }

    fun share(ctx: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico do motor — OSM Coach")
        ctx.startActivity(Intent.createChooser(send, "Enviar diagnóstico do motor").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

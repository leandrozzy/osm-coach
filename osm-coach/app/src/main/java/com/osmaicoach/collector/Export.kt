package com.osmaicoach.collector

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Diagnóstico COMPLETO do app: todas as tabelas (campos, elenco, calendário, mercado, relatórios, táticas, sessões,
 * telas lidas, aprendizado), os ajustes (chaves de IA só pelos 4 últimos caracteres), a situação da IA, o registro em
 * arquivo com o texto lido em cada tela e as imagens guardadas. Vai num .zip (com o .json também solto) salvo na
 * pasta Download/OSM Coach do celular, e pode ser compartilhado depois.
 */
object DiagExport {
    data class Result(
        val zipName: String, val zipUri: Uri?, val jsonName: String, val jsonUri: Uri?, val fallback: File?,
        val images: Int, val bytes: Long, val where: String = "Download/OSM Coach", val engineName: String? = null, val engineUri: Uri? = null
    )

    // ---------------------------------------------------------------- pasta escolhida pelo usuário

    private const val TREE = "export_tree"

    /** Pasta escolhida uma vez (fica guardada até trocar); null = Download/OSM Coach. */
    fun folder(ctx: Context): Uri? = Settings.get(ctx, TREE, "").takeIf { it.isNotBlank() }?.let { Uri.parse(it) }

    /** Guarda a pasta escolhida no seletor do Android (com permissão permanente de gravar nela). */
    fun setFolder(ctx: Context, tree: Uri?) {
        val old = folder(ctx)
        if (old != null && old != tree) {
            runCatching {
                ctx.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        if (tree != null) {
            ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        Settings.put(ctx, TREE, tree?.toString() ?: "")
    }

    /** Nome legível da pasta ("Documents/OSM", "cartão SD: Backup"). */
    fun folderLabel(ctx: Context): String {
        val t = folder(ctx) ?: return "Download/$FOLDER (padrão)"
        val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return t.toString()
        val vol = id.substringBefore(':')
        val path = id.substringAfter(':', "")
        return (if (vol == "primary") "" else "cartão/USB $vol: ") + path.ifBlank { "raiz" }
    }

    private fun saveToTree(ctx: Context, tree: Uri, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri? {
        val resolver = ctx.contentResolver
        return try {
            val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
            val doc = android.provider.DocumentsContract.createDocument(resolver, parent, mime, name) ?: return null
            resolver.openOutputStream(doc)?.use { write(it) } ?: return null
            doc
        } catch (e: Exception) {
            Diag.lastError = "Salvar na pasta escolhida: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    /** Pasta escolhida (se houver e ainda tiver permissão); senão Download/OSM Coach. */
    private fun save(ctx: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Pair<Uri?, String> {
        val tree = folder(ctx)
        if (tree != null) {
            val u = saveToTree(ctx, tree, name, mime, write)
            if (u != null) return Pair(u, folderLabel(ctx))
        }
        return Pair(saveToDownloads(ctx, name, mime, write), "Download/$FOLDER" + if (tree != null) " (a pasta escolhida não aceitou: escolha de novo)" else "")
    }

    private const val FOLDER = "OSM Coach"
    private const val IMAGE_BUDGET = 150L * 1024 * 1024

    private val SECRETS = setOf(Settings.GEMINI_KEY, Settings.CLAUDE_KEY, Settings.COMPAT_KEY, Settings.MISTRAL_KEY, Settings.OPENROUTER_KEY)
    private val PREFS = listOf("ai_block", "ai_learn", "ai_test", "ai_usage", "collector_runtime", "formations", "health", "machine", "notifier", "push", "ui")

    private fun n(v: Any?): Any = v ?: JSONObject.NULL

    private fun prefsDump(ctx: Context, name: String): JSONObject {
        val out = JSONObject()
        for ((k, v) in ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
            out.put(k, if (v is Set<*>) JSONArray(v.map { it.toString() }) else v?.toString() ?: JSONObject.NULL)
        }
        return out
    }

    /** Ajustes sem as chaves: de cada chave só a quantidade e os 4 últimos caracteres (para eu ver qual estourou). */
    private fun settingsDump(ctx: Context): JSONObject {
        val out = JSONObject()
        for ((k, v) in ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).all) {
            if (k in SECRETS || k.endsWith("_key") || k.endsWith("_token") || k.endsWith("_secret")) {
                val keys = Settings.splitKeys(v?.toString() ?: "")
                out.put(k, JSONObject().put("count", keys.size).put("labels", JSONArray(keys.map { AiClient.keyLabel(it) })))
            } else out.put(k, v?.toString() ?: JSONObject.NULL)
        }
        return out
    }

    private fun json(raw: String): Any = runCatching { JSONObject(raw) }.getOrElse { raw.take(20000) }

    suspend fun buildJson(ctx: Context): JSONObject {
        val repo = Repo(ctx)
        val dao = repo.dao
        val now = System.currentTimeMillis()
        val root = JSONObject()
        root.put("at", now)
        root.put("lastError", n(Diag.lastError))
        val pkg = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        root.put(
            "app", JSONObject().put("version", n(pkg?.versionName)).put("build", n(pkg?.longVersionCode))
                .put("device", Build.MANUFACTURER + " " + Build.MODEL).put("android", Build.VERSION.SDK_INT)
        )
        root.put(
            "counters", JSONObject().put("valid", Diag.valid.get()).put("discarded", Diag.discarded.get()).put("dedup", Diag.dedup.get())
                .put("ocr", Diag.ocr.get()).put("parsed", Diag.parsed.get()).put("extracted", Diag.extracted.get())
                .put("unassigned", Diag.unassigned.get()).put("aiCalls", Diag.aiCalls.get())
                .put("serviceConnected", Diag.serviceConnected).put("currentType", Diag.currentType).put("currentSlot", Diag.currentSlot)
        )
        root.put(
            "ai", JSONObject().put("gemini", AiClient.geminiStatus(ctx)).put("geminiAvailable", AiClient.geminiAvailable(ctx))
                .put("order", JSONArray(AiClient.providerOrder(ctx, false))).put("orderImage", JSONArray(AiClient.providerOrder(ctx, true)))
                .put("usedToday", AiClient.usedToday(ctx)).put("blocks", AiClient.blockDump(ctx)).put("stage", AiStatus.stage)
        )
        root.put("settings", settingsDump(ctx))
        runCatching {
            val all = ArrayList<SlotCharts.Game>()
            val bySlot = JSONObject()
            for (sl in 1..4) { val g = SlotCharts.load(repo, sl).second.filter { it.result != null }; all += g; bySlot.put("S$sl", EngineReport.oppJson(g)) }
            root.put("tacticsByOpponent", JSONObject().put("all", EngineReport.oppJson(all)).put("bySlot", bySlot)
                .put("note", "rival humano × CPU; confirmed = jogos com a tática jogada confirmada; rival não identificado fica fora"))
        }
        val prefs = JSONObject()
        for (p in PREFS) prefs.put(p, prefsDump(ctx, p))
        root.put("prefs", prefs)

        val slots = JSONArray()
        for (slot in 1..4) {
            val s = JSONObject().put("slot", slot)
            val fields = JSONObject()
            for (f in dao.fieldsOf(slot)) {
                fields.put(f.fkey, JSONObject().put("v", f.fvalue).put("conf", f.conf).put("src", f.source).put("at", f.updatedAt))
            }
            s.put("fields", fields)
            val ms = JSONArray()
            for (m in dao.matchesOf(slot).sortedBy { it.round ?: 999 }) {
                ms.put(
                    JSONObject().put("key", m.mkey).put("label", m.label).put("round", n(m.round))
                        .put("date", n(m.date)).put("time", n(m.time))
                        .put("home", n(m.home)).put("score", if (m.scoreMine != null) "${m.scoreMine}-${m.scoreOpp}" else JSONObject.NULL)
                        .put("result", n(m.result)).put("opp", n(m.opponent))
                        .put("nick", n(m.opponentNick)).put("at", m.updatedAt)
                )
            }
            s.put("matches", ms)
            val plans = JSONObject()
            for (p in dao.plansOf(slot)) plans.put(p.kind, json(p.json))
            s.put("plans", plans)
            val players = JSONArray()
            val seen = runCatching { JSONObject(dao.plan(slot, "squadseen")?.json ?: "{}") }.getOrDefault(JSONObject())
            val all = dao.playersOf(slot)
            for (p in all.sortedWith(compareBy({ it.owner }, { it.cat ?: "?" }, { -(it.strength ?: 0) }))) {
                players.put(
                    JSONObject().put("owner", p.owner).put("key", p.nameKey).put("name", p.name).put("age", n(p.age))
                        .put("pos", n(p.posCode)).put("cat", n(p.cat)).put("str", n(p.strength))
                        .put("value", n(p.valueText)).put("training", n(p.training)).put("forSale", n(p.forSale))
                        .put("updatedAt", p.updatedAt).put("seenAt", seen.optLong(p.nameKey, 0L))
                )
            }
            s.put("players", players)
            val cats = JSONObject()
            for (c in listOf("ATA", "MEI", "DEF", "GOL")) cats.put(c, all.count { it.owner == "MY" && it.cat == c })
            cats.put("semSetor", all.count { it.owner == "MY" && it.cat == null })
            cats.put("total", all.count { it.owner == "MY" })
            s.put("squadCount", cats)
            val listings = JSONArray()
            for (l in dao.listingsOf(slot)) {
                listings.put(
                    JSONObject().put("name", l.name).put("age", n(l.age)).put("pos", n(l.posCode)).put("cat", n(l.cat))
                        .put("str", n(l.strength)).put("price", n(l.priceText)).put("club", n(l.club)).put("seller", n(l.sellerNick))
                        .put("seenAt", l.seenAt)
                )
            }
            s.put("listings", listings)
            val learn = JSONArray()
            for (l in dao.learningOf(slot)) learn.put("${l.at} ${l.kind}: ${l.text}")
            s.put("events", learn)
            slots.put(s)
        }
        root.put("slots", slots)

        val global = JSONObject()
        for (p in dao.plansOf(0)) global.put(p.kind, json(p.json))
        root.put("global", global)
        val snaps = JSONArray()
        for (x in dao.allSnapshots().take(400)) {
            snaps.put(JSONObject().put("kind", x.kind).put("slot", x.slotId).put("owner", n(x.owner)).put("json", json(x.json)).put("at", x.at))
        }
        root.put("snapshots", snaps)
        val sessions = JSONArray()
        for (x in dao.allSessions()) {
            sessions.put(JSONObject().put("id", x.id).put("startedAt", x.startedAt).put("endedAt", n(x.endedAt)).put("state", x.state))
        }
        root.put("sessions", sessions)
        val screens = JSONArray()
        for (x in dao.allScreens(4000)) {
            screens.put(
                JSONObject().put("id", x.id).put("session", x.sessionId).put("at", x.at).put("type", x.type).put("slot", x.slotId)
                    .put("slotConf", x.slotConf).put("ocrChars", x.ocrChars).put("extracted", x.extracted).put("ai", x.aiState)
                    .put("note", x.note).put("image", if (x.imagePath != null) imageName(x) else JSONObject.NULL)
            )
        }
        root.put("screens", screens)
        val learning = JSONArray()
        for (l in dao.allLearning(3000)) learning.put("${l.at} S${l.slotId} ${l.kind}: ${l.text}")
        root.put("learning", learning)
        root.put("pipeline", JSONArray(Diag.historyLines()))
        // log ao vivo persistente (decisões, avisos da bolha e o que o app pediu em "Para fazer"): sobrevive ao app fechar
        root.put("live", JSONArray(Diag.liveTail(3000)))
        return root
    }

    private fun imageName(s: ScreenEntity): String = "imagens/${s.at}_${s.type}_S${s.slotId}.jpg"

    /** Monta o .zip no cache do app. */
    internal suspend fun buildZip(ctx: Context, root: JSONObject, stamp: String, budget: Long = IMAGE_BUDGET, extra: Map<String, ByteArray> = emptyMap(), outName: String? = null): Pair<File, Int> {
        val dir = File(ctx.cacheDir, "diag").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val zip = File(dir, outName ?: "osm-coach-diagnostico-$stamp.zip")
        var images = 0
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("diagnostico.json"))
            z.write(root.toString(1).toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for (f in Diag.logFiles()) {
                z.putNextEntry(ZipEntry("registro/" + f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            var used = 0L
            for (s in Repo(ctx).dao.allScreens(4000)) {
                val f = s.imagePath?.let { File(it) }?.takeIf { it.exists() } ?: continue
                if (used + f.length() > budget) break
                z.putNextEntry(ZipEntry(imageName(s)))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
                used += f.length()
                images++
            }
            for ((n, b) in extra) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            z.putNextEntry(ZipEntry("LEIA-ME.txt"))
            z.write(
                ("Diagnóstico do OSM Coach gerado em $stamp.\n" +
                    "diagnostico.json: tudo o que o app guardou (campos, elenco, calendário, relatórios, táticas, telas, ajustes sem as chaves).\n" +
                    "registro/: o texto lido em cada tela (com a posição na tela) e os erros, inclusive de dias anteriores.\n" +
                    "imagens/: as telas guardadas (nome = instante_tipo_slot).\n").toByteArray(Charsets.UTF_8)
            )
            z.closeEntry()
        }
        return Pair(zip, images)
    }

    /** Grava na pasta Download/OSM Coach (sem pedir permissão: Android 10+). null se o sistema recusar. */
    private fun saveToDownloads(ctx: Context, name: String, mime: String, write: (java.io.OutputStream) -> Unit): Uri? {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { write(it) } ?: throw IllegalStateException("sem acesso ao arquivo")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Diag.lastError = "Salvar diagnóstico: " + (e.message ?: e.javaClass.simpleName)
            null
        }
    }

    suspend fun export(ctx: Context): Result {
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date())
        val root = buildJson(ctx)
        val (zip, images) = buildZip(ctx, root, stamp)
        val jsonName = "osm-coach-diagnostico-$stamp.json"
        val (jsonUri, _) = save(ctx, jsonName, "application/json") { it.write(root.toString(1).toByteArray(Charsets.UTF_8)) }
        val (zipUri, where) = save(ctx, zip.name, "application/zip") { out -> zip.inputStream().use { it.copyTo(out) } }
        // diagnóstico do motor de táticas: sai junto, na MESMA pasta
        val engineName = "diagnostico-motor-$stamp.txt"
        val engineUri = runCatching { EngineReport.load(ctx) }.getOrNull()?.let { t -> save(ctx, engineName, "text/plain") { it.write(t.toByteArray(Charsets.UTF_8)) }.first }
        val bytes = zip.length()
        // salvo na pasta Download: a cópia do cache não é mais necessária
        val fallback = if (zipUri == null) zip else {
            zip.delete()
            null
        }
        if (DiagGit.enabled(ctx)) runCatching { DiagGit.run(ctx) }   // exportou à mão: manda também ao GitHub (mesmos 2 arquivos, sobrescrevendo)
        Diag.log("Diagnóstico exportado: ${zip.name} (${bytes / 1024} KB, $images imagens)" + if (zipUri == null) " — só no cache" else "")
        return Result(zip.name, zipUri, jsonName, jsonUri, fallback, images, bytes, where, engineName.takeIf { engineUri != null }, engineUri)
    }

    /** Abre o "Compartilhar" do Android com o arquivo já salvo. */
    fun share(ctx: Context, r: Result) {
        val uri = r.zipUri ?: r.fallback?.let { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) } ?: return
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico OSM Coach")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Enviar diagnóstico").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun summary(r: Result): String {
        val size = if (r.bytes >= 1024 * 1024) "%.1f MB".format(r.bytes / 1048576.0) else "${r.bytes / 1024} KB"
        return if (r.zipUri != null) {
            "Salvo no celular em ${r.where}:\n• ${r.zipName} ($size, ${r.images} imagens)" +
                (if (r.jsonUri != null) "\n• ${r.jsonName} (só o texto)" else "") +
                (if (r.engineName != null) "\n• ${r.engineName} (motor de táticas)" else "")
        } else "Não consegui salvar no celular; o arquivo ficou no app ($size). Use Compartilhar para enviar."
    }
}

/**
 * Restaura os dados dos slots a partir de um diagnóstico exportado (elenco, calendário, campos e planos).
 * Serve para desfazer uma perda de dados: o que foi lido DEPOIS do diagnóstico (mais novo) é mantido.
 * NÃO destrutivo (auditoria 527): só ACRESCENTA/atualiza o que está mais velho que o diagnóstico; nunca apaga campo, plano ou arquivo de
 * temporada mais nova; tudo numa transação (erro = nada muda) e há PRÉVIA por slot antes de gravar ([preview]).
 */
object DiagRestore {
    data class SlotInfo(val slot: Int, val team: String, val players: Int, val matches: Int)

    /** Lê o diagnóstico escolhido: o .json direto ou o .json de dentro do .zip exportado. */
    fun read(ctx: Context, uri: Uri): JSONObject? {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val text = if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                var e = z.nextEntry
                var found: String? = null
                while (e != null && found == null) {
                    if (e.name.endsWith(".json")) found = z.readBytes().toString(Charsets.UTF_8)
                    e = z.nextEntry
                }
                found
            }
        } else bytes.toString(Charsets.UTF_8)
        return text?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    fun slotsIn(root: JSONObject): List<SlotInfo> {
        val arr = root.optJSONArray("slots") ?: return emptyList()
        val out = ArrayList<SlotInfo>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val f = s.optJSONObject("fields")
            val team = f?.optJSONObject(K.TEAM)?.optString("v")?.ifBlank { null }
                ?: f?.optJSONObject(K.HUB_TITLE)?.optString("v") ?: "?"
            out.add(SlotInfo(s.optInt("slot"), team, s.optJSONArray("players")?.length() ?: 0, s.optJSONArray("matches")?.length() ?: 0))
        }
        return out.filter { it.slot in 1..4 }
    }

    /** Regras puras (testáveis): só grava quando o dado atual não existe ou é mais VELHO que o diagnóstico. */
    fun writeField(curAt: Long?, diagAt: Long): Boolean = curAt == null || curAt <= diagAt
    fun writeRow(curAt: Long?, diagAt: Long): Boolean = curAt == null || curAt <= diagAt

    class Preview(val slot: Int, val fields: Int, val players: Int, val matches: Int, val plans: Int, val keptNewer: Int, val legacy: Int = 0, val historyOnly: Boolean = false)

    /** Edição do diagnóstico: o plano `edition` do arquivo; sem ele, a edição carimbada (`eid`) nos relatórios/táticas, se UMA só e consistente. */
    private fun diagEdition(s: JSONObject): String {
        val plans = s.optJSONObject("plans") ?: return ""
        plans.opt("edition")?.toString()?.let { runCatching { JSONObject(it).optString("id") }.getOrNull() }?.takeIf { it.isNotBlank() }?.let { return it }
        val ids = HashSet<String>()
        for (k in plans.keys()) if (ReportKey.isReport(k) || k.startsWith("tlog_R") || k.startsWith("tlog_Q")) {
            runCatching { JSONObject(plans.opt(k)?.toString().orEmpty()).optString("eid") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        return if (ids.size == 1) ids.first() else ""
    }

    /**
     * Só ATIVA (campos, jogadores, jogos e planos nas chaves ativas) quando o destino está vazio (nada a contaminar) ou a edição
     * do diagnóstico é IGUAL à atual. Edição diferente ou desconhecida de qualquer lado = só histórico (`legacy_diag_<hora>`).
     */
    suspend fun activates(dao: CoachDao, slot: Int, s: JSONObject): Boolean {
        val empty = dao.fieldsOf(slot).isEmpty() && dao.matchesOf(slot).isEmpty()
        if (empty) return true
        val src = diagEdition(s)
        val cur = currentEdition(dao, slot)
        return src.isNotBlank() && cur.isNotBlank() && src == cur
    }

    /** Guarda o slot inteiro do diagnóstico como histórico consultável (uma vez; importar de novo não muda nada). */
    private suspend fun keepAsHistory(dao: CoachDao, slot: Int, s: JSONObject, diagAt: Long): Boolean {
        val kind = "legacy_diag_$diagAt"
        if (dao.plan(slot, kind) != null) return false
        dao.putPlan(PlanEntity(slot, kind, s.toString(), diagAt))
        return true
    }

    /** Relatório/tática de OUTRA edição: volta só como histórico (`legacy_<chave>`), nunca na chave ativa nem na fila de reconciliação. */
    fun otherEdition(kind: String, json: String, curEd: String): Boolean {
        if (!(ReportKey.isReport(kind) || kind.startsWith("tlog_R") || kind.startsWith("tlog_Q")) || curEd.isBlank()) return false
        val eid = runCatching { JSONObject(json).optString("eid") }.getOrDefault("")
        return eid.isNotBlank() && eid != curEd
    }
    private suspend fun currentEdition(dao: CoachDao, slot: Int): String =
        dao.plan(slot, "edition")?.json?.let { runCatching { JSONObject(it).optString("id") }.getOrNull() }.orEmpty()

    /** Prévia por slot: quanto seria gravado e quanto é mantido por ser mais novo. Não escreve nada. */
    suspend fun preview(ctx: Context, root: JSONObject, slots: Set<Int>): List<Preview> {
        val dao = Repo(ctx).dao
        val diagAt = root.optLong("at", System.currentTimeMillis())
        val arr = root.optJSONArray("slots") ?: return emptyList()
        val out = ArrayList<Preview>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val slot = s.optInt("slot"); if (slot !in slots) continue
            if (!activates(dao, slot, s)) {
                out.add(Preview(slot, 0, 0, 0, 0, 0, if (dao.plan(slot, "legacy_diag_$diagAt") == null) 1 else 0, historyOnly = true)); continue
            }
            val cur = dao.fieldsOf(slot).associateBy { it.fkey }
            var f = 0; var kept = 0
            val fields = s.optJSONObject("fields") ?: JSONObject()
            for (k in fields.keys()) { val o = fields.optJSONObject(k) ?: continue; if (str(o, "v") == null) continue
                if (writeField(cur[k]?.updatedAt, o.optLong("at", diagAt))) f++ else kept++ }
            val have = dao.plansOf(slot).map { it.kind }.toSet()
            val curEd = currentEdition(dao, slot)
            var plans = 0; var legacy = 0
            s.optJSONObject("plans")?.let { pj -> for (k in pj.keys()) {
                val od = otherEdition(k, pj.opt(k)?.toString().orEmpty(), curEd)
                if (od) { if (("legacy_$k") !in have) legacy++ } else if (k !in have) plans++ } }
            // jogadores e jogos: a MESMA conta da gravação (só o que seria de fato escrito)
            val curP = dao.playersOf(slot).associateBy { it.owner + "|" + it.nameKey }
            val curM = dao.matchesOf(slot).associateBy { it.mkey }
            var np = 0; var nm = 0
            s.optJSONArray("players")?.let { a2 -> for (j in 0 until a2.length()) { val p = a2.optJSONObject(j) ?: continue; val k = str(p, "key") ?: continue
                if (writeRow(curP[(str(p, "owner") ?: "MY") + "|" + k]?.updatedAt, p.optLong("updatedAt", diagAt))) np++ else kept++ } }
            s.optJSONArray("matches")?.let { a2 -> for (j in 0 until a2.length()) { val m = a2.optJSONObject(j) ?: continue; val k = str(m, "key") ?: continue
                if (writeRow(curM[k]?.updatedAt, m.optLong("at", diagAt))) nm++ else kept++ } }
            out.add(Preview(slot, f, np, nm, plans, kept, legacy))
        }
        return out
    }

    private fun str(o: JSONObject, k: String): String? = if (!o.has(k) || o.isNull(k)) null else o.optString(k)
    private fun int(o: JSONObject, k: String): Int? = if (!o.has(k) || o.isNull(k)) null else o.optInt(k)
    private fun bool(o: JSONObject, k: String): Boolean? = if (!o.has(k) || o.isNull(k)) null else o.optBoolean(k)

    suspend fun restore(ctx: Context, root: JSONObject, slots: Set<Int>): String =
        try { Repo(ctx).tx { restoreInner(ctx, root, slots) } } catch (e: Exception) { "Restauração cancelada, nada foi alterado: " + (e.message ?: e.javaClass.simpleName) }

    private suspend fun restoreInner(ctx: Context, root: JSONObject, slots: Set<Int>): String {
        val dao = Repo(ctx).dao
        val diagAt = root.optLong("at", System.currentTimeMillis())
        val arr = root.optJSONArray("slots") ?: return "Arquivo sem slots: escolha um diagnóstico do OSM Coach (.json)."
        val parts = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val slot = s.optInt("slot")
            if (slot !in slots) continue
            if (!activates(dao, slot, s)) {
                val kept = keepAsHistory(dao, slot, s, diagAt)
                parts.add("S$slot: edição diferente/desconhecida — " + (if (kept) "guardado só como histórico, nada ativado" else "histórico já guardado, nada mudou"))
                continue
            }
            var nf = 0
            var np = 0
            var nm = 0
            var nl = 0
            val cur = dao.fieldsOf(slot).associateBy { it.fkey }
            val fields = s.optJSONObject("fields") ?: JSONObject()
            for (k in fields.keys()) {
                val o = fields.optJSONObject(k) ?: continue
                val v = str(o, "v") ?: continue
                val at = o.optLong("at", diagAt)
                val c = cur[k]
                // mantém o que foi lido depois do diagnóstico (nunca sobrescreve dado mais novo)
                if (!writeField(c?.updatedAt, at)) continue
                dao.putField(FieldEntity(slot, k, v, o.optDouble("conf", 0.8), at, str(o, "src") ?: "restaurado"))
                nf++
            }
            val curPlayers = dao.playersOf(slot).associateBy { it.owner + "|" + it.nameKey }   // chave do banco = dono + nome
            val curMatches = dao.matchesOf(slot).associateBy { it.mkey }
            val players = s.optJSONArray("players") ?: JSONArray()
            for (j in 0 until players.length()) {
                val p = players.optJSONObject(j) ?: continue
                val key = str(p, "key") ?: continue
                val owner = str(p, "owner") ?: "MY"
                if (!writeRow(curPlayers[owner + "|" + key]?.updatedAt, p.optLong("updatedAt", diagAt))) continue
                dao.putPlayer(
                    PlayerEntity(
                        slot, str(p, "owner") ?: "MY", key, str(p, "name") ?: key, int(p, "age"), str(p, "pos"), str(p, "cat"),
                        int(p, "str"), str(p, "value"), bool(p, "training"), bool(p, "forSale"), p.optLong("updatedAt", diagAt)
                    )
                )
                np++
            }
            val ms = s.optJSONArray("matches") ?: JSONArray()
            for (j in 0 until ms.length()) {
                val m = ms.optJSONObject(j) ?: continue
                val key = str(m, "key") ?: continue
                if (!writeRow(curMatches[key]?.updatedAt, m.optLong("at", diagAt))) continue
                val sc = str(m, "score")?.split("-")
                dao.putMatch(
                    MatchEntity(
                        slot, key, str(m, "label") ?: key, int(m, "round"), str(m, "date"), str(m, "time"), bool(m, "home"),
                        sc?.getOrNull(0)?.trim()?.toIntOrNull(), sc?.getOrNull(1)?.trim()?.toIntOrNull(), str(m, "result"),
                        str(m, "opp"), str(m, "nick"), m.optLong("at", diagAt)
                    )
                )
                nm++
            }
            // planos/arquivos mais novos que o diagnóstico NUNCA são apagados (temporada nova fica); só voltam os planos que faltam
            val plans = s.optJSONObject("plans") ?: JSONObject()
            val have = dao.plansOf(slot).map { it.kind }.toSet()
            val curEd = currentEdition(dao, slot)
            for (k in plans.keys()) {
                val v = plans.opt(k) ?: continue
                val target = if (otherEdition(k, v.toString(), curEd)) "legacy_$k" else k
                if (target in have) continue
                dao.putPlan(PlanEntity(slot, target, v.toString(), diagAt))
                nl++
            }
            parts.add("S$slot: $np jogadores, $nm jogos, $nf campos, $nl planos")
        }
        return if (parts.isEmpty()) "Nada restaurado." else "Restaurado — " + parts.joinToString(" • ")
    }
}

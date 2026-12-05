package com.osmaicoach.collector

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Artes (12/11): imagens de divulgação desenhadas pelo próprio app (sem IA de imagem, sem internet, sem custo) com os dados JÁ lidos do jogo:
 * contratação, despedida (venda confirmada), vitória/sequência, campanha e fim de temporada, uma por slot, nas cores do escudo do time.
 * Não existe foto do jogador no OSM: o destaque é a camisa com a força. Nada é inventado: só sai arte de evento confirmado.
 */
object Arts {
    const val W = 1080
    const val H = 1350

    /**
     * Uma imagem de arte. [group] = id da arte original (as versões "Gerar outra" e as imagens do ChatGPT são itens SEPARADOS do mesmo grupo, com [ver] 2, 3…);
     * [matchKey]/[comp]/[round]/[phase] = a quem do jogo ela pertence (guardado na criação: a versão nova nunca muda os dados originais da partida).
     */
    data class Item(val id: String, val slot: Int, val kind: String, val title: String, val at: Long, val file: String,
                    val group: String = id, val ver: Int = 1, val matchKey: String? = null, val comp: String? = null, val round: Int? = null, val phase: String? = null)
    /** Para onde a arte vai: slot, jogo (chave do calendário), competição e rodada/fase, com um rótulo legível. */
    data class Target(val slot: Int, val matchKey: String?, val comp: String?, val round: Int?, val phase: String?, val label: String)
    data class Cand(val id: String, val slot: Int, val kind: String, val title: String, val at: Long, val key: String? = null, val auto: Boolean = true)

    private fun dir(ctx: Context): File = File(ctx.filesDir, "arts").apply { mkdirs() }

    /** Desenho novo (v2, 12/11): apaga as artes do modelo antigo (e a lista de ids vistos) uma única vez; as de eventos recentes são refeitas por `auto`. */
    suspend fun migrate(ctx: Context) {
        val sp = ctx.getSharedPreferences("arts", Context.MODE_PRIVATE)
        if (sp.getInt("ver", 1) >= 2) return
        val repo = Repo(ctx)
        runCatching { dir(ctx).listFiles()?.forEach { it.delete() } }
        repo.dao.deletePlan(0, "arts"); repo.dao.deletePlan(0, "artsseen")
        sp.edit().putInt("ver", 2).putInt("new", 0).apply()
    }

    // ------------------------------------------------------------------ guardado (plano global `arts`, ids vistos em `artsseen`)
    suspend fun items(repo: Repo): List<Item> = parseItems(repo.dao.plan(0, "arts")?.json).filter { File(it.file).exists() }.sortedByDescending { it.at }

    /** Lê a lista guardada (formato antigo SEM grupo/versão/jogo continua válido: grupo = id, versão 1). Puro, testado com dados sintéticos. */
    internal fun parseItems(json: String?): List<Item> {
        val arr = runCatching { JSONArray(json ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            Item(id, o.optInt("slot"), o.optString("kind"), o.optString("title"), o.optLong("at"), o.optString("file"),
                group = o.optString("group").ifBlank { id }, ver = o.optInt("ver", 1).coerceAtLeast(1),
                matchKey = o.optString("matchKey").takeIf { it.isNotBlank() }, comp = o.optString("comp").takeIf { it.isNotBlank() },
                round = if (o.has("round") && !o.isNull("round")) o.optInt("round") else null, phase = o.optString("phase").takeIf { it.isNotBlank() })
        }
    }

    internal fun itemsToJson(list: List<Item>): String {
        val arr = JSONArray()
        for (i in list) arr.put(JSONObject().put("id", i.id).put("slot", i.slot).put("kind", i.kind).put("title", i.title).put("at", i.at).put("file", i.file)
            .put("group", i.group).put("ver", i.ver).put("matchKey", i.matchKey ?: "").put("comp", i.comp ?: "").put("round", i.round ?: JSONObject.NULL).put("phase", i.phase ?: ""))
        return arr.toString()
    }

    private suspend fun saveItems(repo: Repo, list: List<Item>) {
        repo.dao.putPlan(PlanEntity(0, "arts", itemsToJson(list), System.currentTimeMillis()))
    }

    suspend fun delete(repo: Repo, item: Item) {
        runCatching { File(item.file).delete() }
        saveItems(repo, items(repo).filter { it.id != item.id })
    }

    private suspend fun seen(repo: Repo): MutableSet<String>? {
        val p = repo.dao.plan(0, "artsseen") ?: return null
        val arr = runCatching { JSONArray(p.json) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }.toMutableSet()
    }

    private suspend fun putSeen(repo: Repo, s: Set<String>) {
        val arr = JSONArray(); s.toList().takeLast(400).forEach { arr.put(it) }
        repo.dao.putPlan(PlanEntity(0, "artsseen", arr.toString(), System.currentTimeMillis()))
    }

    // ------------------------------------------------------------------ escolhas do usuário: slots ligados e eventos dispensados
    fun slotOn(ctx: Context, slot: Int): Boolean = !ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).getBoolean("slot_off_$slot", false)
    fun setSlotOn(ctx: Context, slot: Int, on: Boolean) { ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).edit().putBoolean("slot_off_$slot", !on).apply() }

    private suspend fun dismissed(repo: Repo): MutableSet<String> {
        val arr = runCatching { JSONArray(repo.dao.plan(0, "artsdismiss")?.json ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }.toMutableSet()
    }

    /** Tira eventos da lista "Criar uma arte" (não somem as artes já feitas). */
    suspend fun dismiss(repo: Repo, ids: Collection<String>) {
        val d = dismissed(repo); d.addAll(ids)
        val arr = JSONArray(); d.toList().takeLast(600).forEach { arr.put(it) }
        repo.dao.putPlan(PlanEntity(0, "artsdismiss", arr.toString(), System.currentTimeMillis()))
        UiBus.bump()
    }

    /** Esvazia a lista de eventos do slot. */
    suspend fun clearList(repo: Repo, slot: Int) { dismiss(repo, candidates(repo, slot, includeDismissed = true).map { it.id }) }

    /** Apaga as artes JÁ FEITAS deste slot (arquivos e lista). Devolve quantas. */
    suspend fun deleteSlot(repo: Repo, slot: Int): Int {
        val all = items(repo)
        val mine = all.filter { it.slot == slot }
        for (i in mine) runCatching { File(i.file).delete() }
        saveItems(repo, all.filter { it.slot != slot })
        UiBus.bump()
        return mine.size
    }

    /** Apaga TODAS as artes já feitas (os 4 slots): arquivos, lista e qualquer imagem solta na pasta `arts`. Devolve quantas. */
    suspend fun deleteAll(repo: Repo): Int {
        val all = items(repo)
        for (i in all) runCatching { File(i.file).delete() }
        saveItems(repo, emptyList())
        runCatching { all.firstOrNull()?.let { File(it.file).parentFile } ?.listFiles()?.forEach { if (it.isFile) it.delete() } }
        UiBus.bump()
        return all.size
    }

    // ------------------------------------------------------------------ o que pode virar arte
    /** Jogador visto em 3+ passadas de leitura do Plantel: nome lido uma vez só pode ser erro de OCR (fantasma) e não vira arte. */
    private suspend fun confirmed(repo: Repo, slot: Int): Set<String> {
        val j = repo.dao.plan(slot, "squadreads")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptySet()
        return j.keys().asSequence().filter { j.optInt(it) >= 3 }.toSet()
    }

    private fun played(ms: List<MatchEntity>) = ms.filter { it.round != null && it.result in listOf("V", "E", "D") }.sortedBy { it.round }
    private fun num(s: String?): Int? = s?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }

    /**
     * Eventos deste slot que dão arte (o id é estável: não repete). Só slot COM competição: livre/procurando/pré-época não tem nada.
     * Contratação só de quem ESTÁ no elenco e não foi lançado como vendido logo depois (o OCR já fez compra/venda falsa do mesmo nome).
     * Competição em andamento: contratação, goleada (3+ gols de diferença), 3+ vitórias seguidas, liderança. Encerrada: campeão, objetivo alcançado.
     * Campanha e resumo da temporada só à mão. Batalhas/crews o app não lê ainda.
     */
    /** Assumi a liderança? Na foto COMPLETA anterior da Classificação eu não era o 1º e na mais recente sou. Sem duas fotos, não dá para afirmar (não gera arte). */
    private suspend fun tookLead(repo: Repo, slot: Int, team: String?): Boolean {
        val j = repo.dao.plan(slot, "league")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        val snaps = j.optJSONArray("snaps") ?: return false
        if (snaps.length() < 2) return false
        fun myRank(i: Int): Int? {
            val r = snaps.optJSONObject(i)?.optJSONObject("r") ?: return null
            val rows = r.keys().asSequence().mapNotNull { k -> r.optJSONArray(k)?.let { a -> League.Row(a.optString(3), null, a.optInt(0), a.optInt(1), null, null, null, a.optInt(2), null, null) } }.toList()
            return League.find(rows, team)?.rank
        }
        val last = myRank(snaps.length() - 1); val prev = myRank(snaps.length() - 2)
        return last == 1 && prev != null && prev != 1
    }

    suspend fun candidates(repo: Repo, slot: Int, includeDismissed: Boolean = false): List<Cand> {
        val f = repo.fieldMap(slot)
        if (f[K.TEAM]?.value == null) return emptyList()
        if (f[K.SLOT_STATE]?.value in listOf("vazio", "procurando", "preepoca")) return emptyList()
        val over = Hints.competitionOver(repo, slot, f)
        runCatching { repo.cleanLedger(slot) }
        val out = ArrayList<Cand>()
        val sure = confirmed(repo, slot)
        val keys = repo.dao.playersOf(slot).filter { it.owner == "MY" && it.nameKey in sure }.map { it.nameKey }.toSet()
        val ms = played(repo.dao.matchesOf(slot))
        val last = ms.lastOrNull()
        val pos = num(f[K.LEAGUE_POS]?.value)
        val obj = num(f[K.MY_OBJECTIVE]?.value)
        if (!over) {
            val ledger = Ledger.parse(repo.dao.plan(slot, "ledger")?.json)
            val recent = ledger.filter { it.type == "buy" && it.key in keys }.sortedByDescending { it.at }.distinctBy { it.key }.take(3)
            if (recent.isNotEmpty()) out.add(Cand("news|$slot|${recent.first().at}", slot, "NEWS", "Capa de jornal: " + recent.joinToString(", ") { it.name }, recent.first().at, auto = false))
            if (last != null && last.round != null) out.add(Cand("post|$slot|${last.round}", slot, "POST", "Jornal do jogo: ${if (Fixtures.isCup(last)) Fixtures.phase(last, last.round) else "J${last.round}"} ${last.scoreMine ?: "?"}×${last.scoreOpp ?: "?"} vs ${repo.realClub(last.opponent).orEmpty()}", last.updatedAt))
            if (last != null && last.result == "V") {
                val streak = ms.reversed().takeWhile { it.result == "V" }.size
                val diff = (last.scoreMine ?: 0) - (last.scoreOpp ?: 0)
                if (streak > 10) out.add(Cand("streak|$slot|$streak|${last.round}", slot, "STREAK", "$streak vitórias seguidas", last.updatedAt))     // só com MAIS de 10
                if (diff >= 3) out.add(Cand("win|$slot|${last.round}", slot, "GOLEADA", "Goleada ${if (Fixtures.isCup(last)) "na " + Fixtures.phase(last, last.round) else "na J${last.round}"}: ${last.scoreMine}×${last.scoreOpp}", last.updatedAt))
            }
            // liderança: só quando EU assumo a ponta (na foto anterior da tabela eu não era o 1º)
            if (pos == 1 && ms.size >= 3 && tookLead(repo, slot, f[K.TEAM]?.value)) out.add(Cand("leader|$slot|${ms.last().round}", slot, "LEADER", "Assumiu a liderança na J${ms.last().round}", System.currentTimeMillis()))
            // reação: 3 jogos sem vencer e pelo menos uma derrota (só à mão)
            val l3 = ms.takeLast(3)
            if (ms.size >= 4 && l3.size == 3 && l3.none { it.result == "V" } && l3.any { it.result == "D" }) out.add(Cand("recover|$slot|${ms.last().round}", slot, "RECOVER", "Hora de reagir (J${ms.last().round})", System.currentTimeMillis(), auto = false))
            // começo e meio de campeonato: expectativa, craques, momento, dia de jogo e lado a lado
            val comp = Txt.key(f[K.COMPETITION]?.value.orEmpty())
            val now = System.currentTimeMillis()
            if (ms.size <= 1) out.add(Cand("expect|$slot|$comp", slot, "EXPECT", "Expectativa da temporada", now))
            if (repo.dao.playersOf(slot).count { it.owner == "MY" && it.strength != null } >= 3)
                out.add(Cand("stars|$slot|${ms.size / 5}", slot, "STARS", "Craques do time", now, auto = ms.size <= 1 || ms.size % 5 == 0))
            val round = num(f[K.ROUND]?.value)
            val matchAt = f[K.MATCH_AT]?.value?.toLongOrNull()
            val rival = f[K.RIVAL_TEAM]?.value
            if (round != null && rival != null && f[K.RIVAL_STRENGTH]?.value?.toIntOrNull() != null && f[K.MY_STRENGTH]?.value?.toIntOrNull() != null) {
                val soon = matchAt != null && matchAt > now && matchAt - now <= 24 * 3600_000L
                out.add(Cand("match|$slot|$round", slot, "MATCHDAY", "Dia de jogo: ${Fixtures.nextFor(repo.dao.matchesOf(slot), rival, round)?.takeIf { Fixtures.isCup(it) }?.let { Fixtures.phase(it, round) } ?: "J$round"} vs ${repo.realClub(rival)}", now, auto = soon))
            }
        } else if (ms.isNotEmpty()) {
            val comp = Txt.key(f[K.COMPETITION]?.value.orEmpty())
            if (pos == 1) out.add(Cand("title|$slot|$comp", slot, "TITLE", "Campeão da liga", System.currentTimeMillis()))
            else if (pos != null && obj != null && pos <= obj) out.add(Cand("obj|$slot|$comp", slot, "OBJECTIVE", "Objetivo alcançado: ${pos}º lugar", System.currentTimeMillis()))
            out.add(Cand("season|$slot|$comp", slot, "SEASON", "Resumo da temporada", System.currentTimeMillis(), auto = false))
        }
        if (includeDismissed) return out
        val gone = dismissed(repo)
        return out.filter { it.id !in gone }
    }

    /**
     * Depois de Encerrar a leitura: cria as artes dos eventos NOVOS de cada slot (contratação, goleada, sequência, liderança, título, objetivo), uma de cada vez
     * (a IA gratuita atende uma por vez), no máximo 3 por rodada. Na 1ª vez só vale o que aconteceu nas últimas 24 h. Campanha/resumo só à mão.
     * Se o serviço de imagem falhar, para e deixa o evento para a próxima vez (não marca como visto). Devolve quantas criou.
     */
    suspend fun auto(ctx: Context): Int {
        migrate(ctx)
        if (ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).getBoolean("auto_off", false)) return 0
        val repo = Repo(ctx)
        val firstRun = seen(repo) == null
        val seenSet = seen(repo) ?: mutableSetOf()
        val now = System.currentTimeMillis()
        var made = 0
        var failed = false
        var failStreak = 0
        loop@ for (slot in 1..4) {
            if (!slotOn(ctx, slot)) continue
            for (c in candidates(repo, slot)) {
                if (c.id in seenSet) continue
                if (!c.auto) { if (c.kind == "CAMP" || c.kind == "SEASON") seenSet.add(c.id); continue }
                if (firstRun && now - c.at > 24 * 3600_000L) { seenSet.add(c.id); continue }
                // cria TUDO que está ativo (sem limite por vez); uma falha não interrompe as outras, 2 falhas seguidas (serviço fora) param
                if (runCatching { make(ctx, c) }.getOrNull() != null) { made++; failStreak = 0; seenSet.add(c.id) } else { failed = true; failStreak++; if (failStreak >= 2) break@loop }
            }
        }
        putSeen(repo, seenSet)
        if (made > 0) {
            val sp = ctx.getSharedPreferences("arts", Context.MODE_PRIVATE)
            sp.edit().putInt("new", sp.getInt("new", 0) + made).apply()
            Diag.log("Artes: $made nova(s) criada(s)")
            UiBus.bump()
        }
        if (failed) Diag.log("Artes: " + (ArtsAi.lastError ?: "falhou"))
        return made
    }

    /**
     * Botão "Criar artes novas agora": cria TODAS as artes listadas dos slots LIGADOS (inclusive as que o automático pularia: dia de jogo longe, craques, momento,
     * campanha…), menos as que já existem e a capa de jornal de contratações (demora minutos e é só à mão). Uma por vez; 2 falhas seguidas (serviço fora) param.
     * Devolve (criadas, puladas por já existirem).
     */
    suspend fun createAll(ctx: Context): Pair<Int, Int> {
        migrate(ctx)
        val repo = Repo(ctx)
        val have = items(repo).map { it.group }.toSet()
        val seenSet = seen(repo) ?: mutableSetOf()
        var made = 0; var skipped = 0; var streak = 0
        loop@ for (slot in 1..4) {
            if (!slotOn(ctx, slot)) continue
            for (c in candidates(repo, slot)) {
                if (c.kind == "NEWS") continue
                if (c.id in have || ArtsGpt.isDone(ctx, c.id)) { skipped++; continue }
                if (runCatching { make(ctx, c) }.getOrNull() != null) { made++; streak = 0; seenSet.add(c.id) } else { streak++; if (streak >= 2) break@loop }
            }
        }
        putSeen(repo, seenSet)
        if (made > 0) {
            val sp = ctx.getSharedPreferences("arts", Context.MODE_PRIVATE)
            sp.edit().putInt("new", sp.getInt("new", 0) + made).apply()
            Diag.log("Artes: $made criada(s) pelo botão")
            UiBus.bump()
        }
        return made to skipped
    }

    fun unseenCount(ctx: Context): Int = ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).getInt("new", 0)
    fun clearUnseen(ctx: Context) { ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).edit().putInt("new", 0).apply() }
    fun autoOn(ctx: Context): Boolean = !ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).getBoolean("auto_off", false)
    fun setAuto(ctx: Context, on: Boolean) { ctx.getSharedPreferences("arts", Context.MODE_PRIVATE).edit().putBoolean("auto_off", !on).apply() }

    /** Refaz a arte de um item com outra cena da IA ("Gerar outra"). */
    suspend fun regenerate(ctx: Context, item: Item): Item? = make(ctx, candOf(item), reroll = (item.at % 1000).toInt() + 1, asVersion = true)

    private fun candOf(item: Item): Cand {
        val p = item.group.split("|")
        val key = if (item.kind == "BUY" || item.kind == "PLAYER") p.getOrNull(2) else null
        return Cand(item.group, item.slot, item.kind, item.title.substringBefore(" (v"), item.at, key)
    }

    // ------------------------------------------------------------------ montar e desenhar
    private fun bmp(f: File?): Bitmap? = f?.takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }

    /** Cria a arte (cena da IA + acabamento do app) e guarda. null = falhou (motivo em `ArtsAi.lastError`). */
    suspend fun make(ctx: Context, c: Cand, reroll: Int = 0, asVersion: Boolean = false): Item? {
        ArtsAi.lastError = null
        val repo = Repo(ctx)
        val raw = draw(ctx, repo, c, reroll) ?: return null
        // cartaz novo: faixa própria com a logo do app embaixo (não cobre a arte); as capas de jornal (NEWS/POST) ficam como estavam
        val b = if (c.kind == "NEWS" || c.kind == "POST") raw else {
            val logo = runCatching { BitmapFactory.decodeResource(ctx.resources, R.drawable.g_logo) }.getOrNull()
            ArtsDraw.withStrip(raw, logo).also { raw.recycle(); logo?.recycle() }
        }
        return storeBitmap(ctx, repo, c, b, asVersion)
    }

    /** Próximo id/versão de uma arte do grupo [base]: a 1ª usa o id original; as seguintes "id#v2", "id#v3"… (nunca sobrescreve outra versão). Puro, testado. */
    fun nextVersion(existing: List<Item>, base: String): Pair<String, Int> {
        val mine = existing.filter { it.group == base }
        if (mine.isEmpty()) return Pair(base, 1)
        val v = mine.maxOf { it.ver } + 1
        return Pair("$base#v$v", v)
    }

    /** Slot, jogo, competição e rodada/fase da arte [c] (do id e dos dados lidos). */
    suspend fun targetOf(repo: Repo, c: Cand): Target {
        val f = repo.fieldMap(c.slot)
        val comp = f[K.COMPETITION]?.value
        val round = c.id.split("|").getOrNull(2)?.toIntOrNull()
        val m = round?.let { r -> repo.dao.matchesOf(c.slot).filter { it.round == r }.singleOrNull() }
        val phase = Fixtures.phase(m, round, f[K.COMP_TYPE]?.value)
        val opp = m?.let { Fixtures.opponent(it) }
        val label = "S${c.slot} • ${c.title}" + (if (round != null || m != null) " • $phase" else "") + (opp?.let { " • vs $it" } ?: "")
        return Target(c.slot, m?.mkey, comp, round, phase.takeIf { round != null || m != null }, label)
    }

    /**
     * Guarda a imagem pronta como arte de [c]. [asVersion] = true (ChatGPT, "Gerar outra"): vira uma versão NOVA do mesmo grupo e as anteriores ficam;
     * false (criação normal): substitui só a versão original (ver 1). Os dados do jogo (slot, partida, competição, rodada/fase) vão junto no item.
     */
    suspend fun storeBitmap(ctx: Context, repo: Repo, c: Cand, b: Bitmap, asVersion: Boolean = false): Item {
        val f = File(dir(ctx), "${System.currentTimeMillis()}_${c.slot}.png")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
        val current = items(repo)
        val tg = targetOf(repo, c)
        val (id, ver) = if (asVersion) nextVersion(current, c.id) else Pair(c.id, 1)
        val item = Item(id, c.slot, c.kind, if (ver > 1) c.title + " (v$ver)" else c.title, System.currentTimeMillis(), f.absolutePath,
            group = c.id, ver = ver, matchKey = tg.matchKey, comp = tg.comp, round = tg.round, phase = tg.phase)
        val all = current.filter { it.id != id }
        val keep = (listOf(item) + all).take(80)
        for (old in all.drop(79)) runCatching { File(old.file).delete() }
        for (old in current.filter { it.id == id }) runCatching { File(old.file).delete() }
        saveItems(repo, keep)
        UiBus.bump()
        return item
    }

    private fun posLabel(cat: String?, code: String?): String {
        val base = when (cat) { "GOL" -> "Goleiro"; "DEF" -> "Defensor"; "MEI" -> "Meio-campista"; "ATA" -> "Atacante"; else -> "" }
        return if (base.isNotEmpty() && !code.isNullOrBlank()) "$base ($code)" else base.ifEmpty { code.orEmpty() }
    }


    /** Capa de jornal: contratados recentes (até 3, ainda no elenco) com retrato fictício; fala do treinador é a única parte inventada. */
    private suspend fun news(ctx: Context, repo: Repo, c: Cand, f: Map<String, StoredField>, team: String, comp: String?, crest: Bitmap?, th: ArtsDraw.Theme, colors: String, ms: List<MatchEntity>, seed: Int): Bitmap? {
        val slot = c.slot
        val sure = confirmed(repo, slot)
        val mine = repo.dao.playersOf(slot).filter { it.owner == "MY" }
        val keys = mine.map { it.nameKey }.filter { it in sure }.toSet()
        val ledger = Ledger.parse(repo.dao.plan(slot, "ledger")?.json)
        val buys = ledger.filter { it.type == "buy" && it.key in keys }.sortedByDescending { it.at }.distinctBy { it.key }.take(3)
        if (buys.isEmpty()) return null
        val kit = ArtsAi.kitFor(ctx, repo, team, comp)
        val list = ArrayList<ArtsDraw.NewsPlayer>()
        val shortNames = ArrayList<String>()
        for (b in buys) {
            val p = mine.firstOrNull { it.nameKey == b.key } ?: continue
            val iso = FlagManual.all(repo)[b.key] ?: repo.dao.plan(slot, "natiso4")?.json?.let { runCatching { JSONObject(it).optString(b.key) }.getOrNull() }?.takeIf { it.isNotBlank() }
            val country = Flags.countryName(iso)
            val look = ArtsAi.lookFor(ctx, repo, p.name, p.age, country, posLabel(p.cat, p.posCode).ifBlank { null })
            val sc = ArtsAi.scene(ArtsAi.portraitPrompt(colors, kit, look), seed + list.size * 31)
            if (sc == null && list.isEmpty()) return null   // 1º retrato falhou: serviço fora do ar, tenta depois
            val face = sc?.let { Bitmap.createBitmap(it, (it.width * 0.12f).toInt(), (it.height * 0.04f).toInt(), (it.width * 0.76f).toInt(), (it.width * 0.76f).toInt().coerceAtMost((it.height * 0.9f).toInt())) }
            val line = listOfNotNull(p.age?.let { "$it ANOS" }, p.posCode, country?.uppercase()).joinToString(" • ")
            val stats = listOfNotNull(p.strength?.let { "FORÇA $it" }, p.valueText?.takeIf { it.isNotBlank() }?.let { "VALOR: $it" }).joinToString(" • ").ifBlank { "NOVO NO ELENCO" }
            list.add(ArtsDraw.NewsPlayer(p.name, line, stats, face))
            shortNames.add(p.name)
        }
        if (list.isEmpty()) return null
        val loc = java.util.Locale("pt", "BR")
        val now = System.currentTimeMillis()
        val date = java.text.SimpleDateFormat("EEEE, d 'de' MMMM 'de' yyyy", loc).format(java.util.Date(now)).uppercase(loc)
        val my = f[K.MY_STRENGTH]?.value?.toIntOrNull(); val rv = f[K.RIVAL_STRENGTH]?.value?.toIntOrNull()
        val pos = num(f[K.LEAGUE_POS]?.value)
        val v = ms.count { it.result == "V" }; val e = ms.count { it.result == "E" }; val d = ms.count { it.result == "D" }
        val side = listOfNotNull(
            my?.let { "Força do elenco: $it" }, pos?.let { "Posição na liga: ${it}º" },
            if (ms.isNotEmpty()) "Campanha: ${v}V ${e}E ${d}D" else f[K.MY_VALUE]?.value?.let { "Valor do elenco: $it" }
        )
        val rival = f[K.RIVAL_TEAM]?.value
        val round = num(f[K.ROUND]?.value)
        val matchAt = f[K.MATCH_AT]?.value?.toLongOrNull()?.takeIf { it > 0 }
        val homeTxt = f[K.HOME]?.value?.lowercase()
        val whenTxt = matchAt?.let { java.text.SimpleDateFormat("dd/MM HH:mm", loc).format(java.util.Date(it)) }
        val names = if (shortNames.size == 1) shortNames[0] else shortNames.dropLast(1).joinToString(", ") + " e " + shortNames.last()
        val sub = "$team oficializa a chegada de $names"
        val nextM = Fixtures.nextFor(repo.dao.matchesOf(c.slot), rival, round)
        val cupNext = nextM != null && Fixtures.isCup(nextM)
        val phaseTxt = if (cupNext) Fixtures.phase(nextM, round, f[K.COMP_TYPE]?.value) else round?.let { "RODADA $it" }
        val subLine = if (rival != null) "Reforços já à disposição para o jogo contra $rival" + (if (cupNext) ", pela ${phaseTxt!!.replace(" • ", " — ").lowercase().replaceFirstChar { it.uppercase() }}" else round?.let { ", pela rodada $it" } ?: "") else "Reforços já à disposição para a sequência da temporada"
        val footer = if (rival != null) listOfNotNull("PRÓXIMO JOGO: ${team.uppercase()} x ${rival.uppercase()}", phaseTxt, whenTxt, homeTxt?.uppercase()).joinToString("  •  ")
        else "${team.uppercase()}  •  ${comp.orEmpty().uppercase()}".trim(' ', '•')
        val facts = listOfNotNull(
            my?.let { "força do time $it" }, rv?.let { "força do rival $it" }, f[K.MY_ATK]?.value?.let { "ataque $it" }, f[K.MY_MID]?.value?.let { "meio-campo $it" },
            f[K.MY_DEF]?.value?.let { "defesa $it" }, f[K.MY_GOL]?.value?.let { "goleiro $it" }, pos?.let { "${it}º lugar na liga" },
            if (ms.isNotEmpty()) "campanha ${v}V ${e}E ${d}D" else null, rival?.let { "próximo rival: $it" }, "reforços: $names"
        ).joinToString("; ")
        val fallback = "Chegamos fortes" + (my?.let { ", com força $it" } ?: "") + (rv?.let { " contra $it do rival" } ?: "") + ". Os reforços ($names) elevam o nível do grupo e vamos buscar os três pontos."
        val quote = ArtsAi.quote(ctx, facts, fallback)
        val paper = "JORNAL DO " + team.uppercase()
        val headB = comp?.takeIf { it.isNotBlank() }?.uppercase().orEmpty()
        val headA = if (headB.isNotEmpty()) "ESQUADRÃO REFORÇADO PARA A LIGA:" else "ESQUADRÃO REFORÇADO"
        val out = ArtsDraw.news(th, crest, paper, headA, headB, sub, subLine, side, "EDIÇÃO ESPECIAL • $date", list, "TREINADOR CONFIANTE", quote, footer)
        list.forEach { it.portrait?.recycle() }
        return out
    }


    /** Jornal pós-jogo: IA escreve a notícia com os fatos lidos (placar, rival, gols, forças, posição); a imagem e os números são do app. */
    private suspend fun postNews(ctx: Context, repo: Repo, c: Cand, f: Map<String, StoredField>, team: String, comp: String?, crest: Bitmap?, th: ArtsDraw.Theme, colors: String, ms: List<MatchEntity>, seed: Int): Bitmap? {
        val slot = c.slot
        val round = c.id.split("|").getOrNull(2)?.toIntOrNull()
        val m = ms.filter { it.round == round }.singleOrNull() ?: return null
        val oppRaw = m.opponent?.takeIf { it.isNotBlank() } ?: return null
        val opp = repo.realClub(oppRaw) ?: oppRaw
        val mine = m.scoreMine ?: return null; val theirs = m.scoreOpp ?: return null
        val res = m.result ?: return null
        val oppCrest = bmp(CrestWeb.find(ctx.filesDir, oppRaw) ?: CrestCut.find(ctx.filesDir, oppRaw))
        val j = ReportKey.find(repo.dao, slot, m)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val mineHome = j?.takeIf { it.has("mineHome") }?.optBoolean("mineHome") ?: m.home
        // gols lidos do relatório: "23' (casa) gol de X (assistência: Y)"
        val goalLines = ArrayList<String>()
        val goalFacts = ArrayList<String>()
        data class G(val min: String?, val who: String, val ours: Boolean?)
        val rawGoals = ArrayList<G>()
        val evs = j?.optJSONArray("events")
        if (evs != null) for (i in 0 until evs.length()) {
            val e = evs.optString(i)
            if (!e.contains(" gol de ") && !e.contains(" gol (autor não lido)")) continue
            val who = if (e.contains(" gol (autor não lido)")) "autor não lido" else e.substringAfter(" gol de ").substringBefore(" (").trim()
            if (who.isBlank()) continue
            val min = Regex("^\\s*(\\d+(?:\\+\\d+)?)").find(e)?.groupValues?.get(1)
            val homeSide = e.contains("(casa)")
            val ours = if (mineHome == null) null else (homeSide == mineHome)
            // o mesmo gol lido duas vezes pelo OCR (mesmo minuto e lado, nome parecido, ex. "MCNeil"/"McNeil") conta UMA vez
            if (rawGoals.any { it.min == min && it.ours == ours && Txt.sim(Txt.key(it.who), Txt.key(who)) >= 0.6f }) continue
            rawGoals.add(G(min, who, ours))
        }
        // só o ícone de bola prova gol (o "lance sem assistência" pode ser cartão: não entra)
        rawGoals.sortBy { it.min?.substringBefore('+')?.toIntOrNull() ?: 999 }
        // nunca mais gols do que o placar: por lado, só os primeiros (o placar é o dado confiável)
        val cap = mapOf<Boolean?, Int>(true to mine, false to theirs)
        val used = HashMap<Boolean?, Int>()
        for (g in rawGoals) {
            val n = used.getOrDefault(g.ours, 0)
            if (g.ours != null && n >= (cap[g.ours] ?: 0)) continue
            used[g.ours] = n + 1
            val tag = when (g.ours) { true -> team; false -> opp; else -> "" }
            goalLines.add((g.min?.let { "$it' " } ?: "") + g.who + (if (tag.isNotEmpty()) " ($tag)" else ""))
            goalFacts.add((g.min?.let { "$it' " } ?: "") + (if (g.who == "autor não lido") "gol (autor desconhecido: não cite nome)" else "gol de ${g.who}") + (if (tag.isNotEmpty()) " ($tag)" else ""))
        }
        // gol do placar que o relatório não trouxe: aparece como gol SEM autor/minuto (o placar é o dado confiável; nada é inventado)
        var unread = 0
        if (mineHome != null) for (ours in listOf(true, false)) {
            val miss = (cap[ours] ?: 0) - used.getOrDefault(ours, 0)
            val tag = if (ours) team else opp
            repeat(miss.coerceAtLeast(0)) {
                unread++
                goalLines.add("gol de $tag (autor e minuto não lidos)")
                goalFacts.add("gol ($tag) com autor e minuto DESCONHECIDOS: não cite nome nem minuto")
            }
        }
        val my = f[K.MY_STRENGTH]?.value?.toIntOrNull(); val rv = f[K.RIVAL_STRENGTH]?.value?.toIntOrNull()
        val pos = num(f[K.LEAGUE_POS]?.value)
        val v = ms.count { it.result == "V" }; val e = ms.count { it.result == "E" }; val d = ms.count { it.result == "D" }
        val resWord = when (res) { "V" -> "vitória"; "E" -> "empate"; else -> "derrota" }
        val where = when (mineHome) { true -> "em casa"; false -> "fora de casa"; else -> null }
        val roleFact = when (mineHome) { true -> "o $team foi o MANDANTE (jogou em casa) e o $opp foi o visitante"; false -> "o $team foi o VISITANTE (jogou fora de casa, no campo do $opp, que foi o mandante)"; else -> null }
        val facts = listOfNotNull(
            "$team ${mine} x ${theirs} $opp ($resWord do $team${where?.let { " $it" } ?: ""})", roleFact, if (Fixtures.isCup(m)) "jogo de COPA (${Fixtures.phase(m, round, null)}), NÃO é rodada da liga" else "rodada $round", comp?.takeIf { it.isNotBlank() }?.let { "competição: $it" },
            pos?.let { "$team ocupa o ${it}º lugar na liga" }, "campanha do $team: ${v}V ${e}E ${d}D",
            if (my != null && rv != null) "força do $team $my contra $rv do $opp" else null,
            if (goalFacts.isNotEmpty()) "gols: " + goalFacts.joinToString("; ") else null,
            if (unread > 0) "o placar tem $mine x $theirs: NUNCA escreva \"único gol\" nem diga que só um time marcou" else null
        ).joinToString(". ")
        val story = ArtsAi.matchStory(ctx, facts)
        val headline = story?.first ?: when (res) { "V" -> "$team vence o $opp por $mine a $theirs"; "D" -> "$team perde para o $opp por $theirs a $mine"; else -> "$team e $opp empatam em $mine a $theirs" }
        val sub = story?.second ?: (if (Fixtures.isCup(m)) "Pela ${Fixtures.phase(m, round, null).replace(" • ", " — ").lowercase().replaceFirstChar { it.uppercase() }}" else "Pela rodada $round") + (comp?.let { " do $it" } ?: "") + (pos?.let { ", o time ocupa o ${it}º lugar" } ?: "") + "."
        val body = story?.third ?: listOf(
            "O $team ${when (res) { "V" -> "venceu"; "D" -> "perdeu"; else -> "empatou" }} com o $opp por $mine a $theirs${where?.let { " $it" } ?: ""}, ${if (Fixtures.isCup(m)) "pela ${Fixtures.phase(m, round, null).replace(" • ", " — ").lowercase()}" else "pela rodada $round"}." +
                (if (goalFacts.isNotEmpty()) " Gols: " + goalFacts.joinToString(", ") + "." else ""),
            "A campanha do time na competição é de ${v} vitória(s), ${e} empate(s) e ${d} derrota(s)" + (if (my != null && rv != null) ", com força $my contra $rv do adversário no confronto." else ".")
        )
        val photo = ArtsAi.scene(ArtsAi.matchScenePrompt(res, colors), seed)
        val loc = java.util.Locale("pt", "BR")
        val date = java.text.SimpleDateFormat("EEEE, d 'de' MMMM 'de' yyyy", loc).format(java.util.Date(m.updatedAt.takeIf { it > 0 } ?: System.currentTimeMillis())).uppercase(loc)
        val awayM = mineHome == false
        val out = ArtsDraw.matchNews(
            th, crest, "JORNAL DO " + team.uppercase(), date, headline, sub, body, photo,
            if (awayM) oppCrest else crest, if (awayM) crest else oppCrest, if (awayM) opp else team, if (awayM) team else opp,
            if (awayM) "$theirs × $mine" else "$mine × $theirs", goalLines,
            listOfNotNull(if (Fixtures.isCup(m)) Fixtures.phase(m, round, null) else "RODADA $round", comp?.uppercase(), if (Fixtures.isCup(m)) null else pos?.let { "${it}º LUGAR" }, "CAMPANHA ${v}V ${e}E ${d}D").joinToString("  •  ")
        )
        photo?.recycle()
        return out
    }

    private suspend fun draw(ctx: Context, repo: Repo, c: Cand, reroll: Int): Bitmap? {
        val slot = c.slot
        val f = repo.fieldMap(slot)
        val teamRaw = f[K.TEAM]?.value ?: return null
        val team = repo.realClub(teamRaw) ?: teamRaw
        val comp = f[K.COMPETITION]?.value
        val crest = bmp(CrestWeb.find(ctx.filesDir, teamRaw) ?: CrestCut.find(ctx.filesDir, teamRaw))
        val th = theme(crest, slot)
        val colors = ArtsAi.colorWords(crest, slot)
        val ms = played(repo.dao.matchesOf(slot))
        val v = ms.count { it.result == "V" }; val e = ms.count { it.result == "E" }; val d = ms.count { it.result == "D" }
        val gf = ms.sumOf { it.scoreMine ?: 0 }; val ga = ms.sumOf { it.scoreOpp ?: 0 }
        val aprov = if (ms.isEmpty()) 0 else Math.round(100f * (3 * v + e) / (3 * ms.size))
        val last = ms.lastOrNull()
        val rec = "${v}V ${e}E ${d}D"
        val seed = (c.id.hashCode() and 0xFFFFF) + reroll * 104729
        var kit = ""; var look = ""
        var oppCrest: Bitmap? = null
        var photo: Bitmap? = null
        var badScene = false
        val banner: String; val big: String; val info: String; val plate: Pair<String, String>?; val foot: String
        when (c.kind) {
            "BUY", "PLAYER" -> {
                val key = c.key ?: return null
                val p = repo.dao.playersOf(slot).firstOrNull { it.owner == "MY" && it.nameKey == key } ?: return null
                val iso = FlagManual.all(repo)[key] ?: repo.dao.plan(slot, "natiso4")?.json?.let { runCatching { JSONObject(it).optString(key) }.getOrNull() }?.takeIf { it.isNotBlank() }
                val country = Flags.countryName(iso)
                kit = ArtsAi.kitFor(ctx, repo, team, comp)
                look = ArtsAi.lookFor(ctx, repo, p.name, p.age, country, posLabel(p.cat, p.posCode).ifBlank { null })
                if (!country.isNullOrBlank()) look += ", the typical appearance of a man from $country"
                photo = PhotoWeb.bitmap(ctx.filesDir, key)   // foto real (API-Football) quando há; senão a cena traz um atleta fictício
                banner = if (c.kind == "BUY") "CONTRATAÇÃO CONFIRMADA" else "DESTAQUE DO ELENCO"
                big = p.name.trim().split(Regex("\\s+")).last()
                info = listOfNotNull(country, p.age?.let { "$it anos" }, posLabel(p.cat, p.posCode).takeIf { it.isNotBlank() }).joinToString("  •  ")
                plate = p.strength?.let { "FORÇA" to it.toString() }
                foot = if (c.kind == "BUY") "Bem-vindo ao $team!" else "$team • orgulho do clube"
            }
            "POST" -> return postNews(ctx, repo, c, f, team, comp, crest, th, colors, ms, seed)
            "NEWS" -> return news(ctx, repo, c, f, team, comp, crest, th, colors, ms, seed)
            "GOLEADA" -> {
                val m = last ?: return null
                oppCrest = bmp(CrestWeb.find(ctx.filesDir, m.opponent) ?: CrestCut.find(ctx.filesDir, m.opponent))
                kit = ArtsAi.kitFor(ctx, repo, team, comp)
                val streak = ms.reversed().takeWhile { it.result == "V" }.size
                // quem joga em casa fica à ESQUERDA (placar e escudos)
                banner = "GOLEADA!"; big = if (m.home == false) "${m.scoreOpp ?: 0} × ${m.scoreMine ?: 0}" else "${m.scoreMine ?: 0} × ${m.scoreOpp ?: 0}"
                info = (if (Fixtures.isCup(m)) Fixtures.phase(m, m.round, null) else "J${m.round}") + " • ${repo.realClub(m.opponent).orEmpty()}"
                plate = if (streak >= 2) "SEQUÊNCIA" to "$streak vitórias" else "JOGO" to (if (m.home == true) "em casa" else if (m.home == false) "fora" else "—")
                foot = "Vamos pra cima, $team!"
            }
            "STREAK" -> {
                val streak = ms.reversed().takeWhile { it.result == "V" }.size
                banner = "EM CHAMAS!"; big = "$streak"; info = "VITÓRIAS SEGUIDAS"; plate = "APROVEITAMENTO" to "$aprov%"; foot = "Vamos pra cima, $team!"
            }
            "EXPECT" -> {
                val str = f[K.MY_STRENGTH]?.value
                val obj2 = num(f[K.MY_OBJECTIVE]?.value)
                val rows = League.table(repo.dao.plan(slot, "league")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }, "va").filter { it.value != null }
                val rank = rows.sortedByDescending { it.value }.indexOfFirst { League.key(it.club) == League.key(team) }.takeIf { it >= 0 }?.plus(1)
                val tier = if (rank == null) null else if (rank <= maxOf(1, rows.size / 4)) "FAVORITO" else if (rank <= rows.size * 6 / 10) "NA BRIGA" else "AZARÃO"
                banner = "EXPECTATIVA DA TEMPORADA"
                big = tier ?: (obj2?.let { "META: TOP $it" } ?: "VAI COMEÇAR!")
                info = listOfNotNull(rank?.let { "${it}º elenco mais valioso de ${rows.size}" }, obj2?.let { "objetivo: ${it}º lugar" }, comp).joinToString("  •  ")
                plate = str?.let { "FORÇA DO TIME" to it }
                foot = "Que comece a temporada!"
            }
            "STARS" -> {
                val top = repo.dao.playersOf(slot).filter { it.owner == "MY" && it.strength != null }.sortedByDescending { it.strength }.take(4)
                val rowsS = top.map { ArtsDraw.Row(it.name + (it.posCode?.let { p -> "  •  $p" } ?: ""), it.strength.toString(), it.strength!! / 100f, PhotoWeb.bitmap(ctx.filesDir, it.nameKey)) }
                val scene = ArtsAi.scene(ArtsAi.prompt(c.kind, colors, ArtsAi.kitFor(ctx, repo, team, comp), ""), seed) ?: return null
                val outS = ArtsDraw.list(th, scene, crest, null, "CRAQUES DO TIME", rowsS, "Quem vai decidir a temporada!")
                scene.recycle(); return outS
            }
            "MOMENT", "RECOVER" -> {
                val l5 = ms.takeLast(5)
                val a5 = if (l5.isEmpty()) 0 else Math.round(100f * (3 * l5.count { it.result == "V" } + l5.count { it.result == "E" }) / (3 * l5.size))
                val rowsM = listOf(ArtsDraw.Row("Aproveitamento", "$a5%", a5 / 100f), ArtsDraw.Row("Gols marcados × sofridos", "${l5.sumOf { it.scoreMine ?: 0 }} × ${l5.sumOf { it.scoreOpp ?: 0 }}"))
                val badM = c.kind == "RECOVER" || (l5.size >= 3 && a5 < 40)
                val scene = ArtsAi.scene(ArtsAi.prompt(if (badM) "RECOVER" else c.kind, colors, "", ""), seed) ?: return null
                val outM = ArtsDraw.list(th, scene, crest, null, if (badM) "HORA DE REAGIR" else "MOMENTO DO TIME", rowsM, if (badM) "Não está bom: vamos melhorar!" else "Cinco jogos, uma história!", dots = l5.joinToString("") { it.result.orEmpty() })
                scene.recycle(); return outM
            }
            "MATCHDAY", "COMPARE" -> {
                val rivalRaw = f[K.RIVAL_TEAM]?.value ?: return null
                val rival = repo.realClub(rivalRaw) ?: rivalRaw
                oppCrest = bmp(CrestWeb.find(ctx.filesDir, rivalRaw) ?: CrestCut.find(ctx.filesDir, rivalRaw))
                val my = f[K.MY_STRENGTH]?.value?.toIntOrNull(); val rv = f[K.RIVAL_STRENGTH]?.value?.toIntOrNull()
                val round = num(f[K.ROUND]?.value)
                if (c.kind == "COMPARE") {
                    val away = f[K.HOME]?.value?.lowercase() == "fora"   // em casa fica à esquerda: fora, o rival vai para a esquerda
                    fun side(a: String, b: String, label: String): ArtsDraw.Row? {
                        val x = f[a]?.value?.toIntOrNull() ?: return null; val y = f[b]?.value?.toIntOrNull() ?: return null
                        val (l, r) = if (away) y to x else x to y
                        return ArtsDraw.Row(label, "$l × $r", l / (l + r).toFloat())
                    }
                    val rowsC = listOfNotNull(side(K.MY_ATK, K.RIVAL_ATK, "Ataque"), side(K.MY_MID, K.RIVAL_MID, "Meio-campo"), side(K.MY_DEF, K.RIVAL_DEF, "Defesa"), side(K.MY_GOL, K.RIVAL_GOL, "Goleiro")) +
                        listOfNotNull(if (my != null && rv != null) { val (l, r) = if (away) rv to my else my to rv; ArtsDraw.Row("Força geral", "$l × $r", l / (l + r).toFloat()) } else null)
                    val scene = ArtsAi.scene(ArtsAi.prompt(c.kind, colors, "", ""), seed) ?: return null
                    val outC = ArtsDraw.list(th, scene, if (away) oppCrest else crest, if (away) crest else oppCrest, "LADO A LADO", rowsC, "Quem leva a melhor?", oppTh = if (away) th else theme(oppCrest, (slot % 4) + 1), mineLeft = !away)
                    scene.recycle(); return outC
                }
                val prob = runCatching { Director.winProb(repo, slot) }.getOrNull()
                val home = f[K.HOME]?.value
                val awayM = f[K.HOME]?.value?.lowercase() == "fora"   // em casa à esquerda
                banner = "DIA DE JOGO"; big = if (my != null && rv != null) (if (awayM) "$rv × $my" else "$my × $rv") else "J${round ?: ""}"
                val nextMd = Fixtures.nextFor(repo.dao.matchesOf(slot), rivalRaw, round)
                info = listOfNotNull(if (nextMd != null && Fixtures.isCup(nextMd)) Fixtures.phase(nextMd, round, null) else round?.let { "Rodada $it" }, home?.lowercase(), if (f[K.RIVAL_HUMAN]?.value == "Sim") "rival humano" else "rival CPU").joinToString("  •  ")
                plate = prob?.let { "CHANCE DE VITÓRIA" to (if (awayM) "${it.loss}%|${it.draw}%|${it.win}%" else "${it.win}%|${it.draw}%|${it.loss}%") }
                foot = "Hoje é dia de decidir!"
                val sceneV = ArtsAi.scene(ArtsAi.prompt(c.kind, colors, "", ""), seed) ?: return null
                val oppT = theme(oppCrest, (slot % 4) + 1)
                val names = if (awayM) rival to team else team to rival
                val outV = ArtsDraw.poster(if (awayM) oppT else th, sceneV, if (awayM) oppCrest else crest, if (awayM) crest else oppCrest, banner, big, info, plate, foot, versus = true,
                    look = ArtsDraw.Look(oppTh = if (awayM) th else oppT, names = names, kind = c.kind))
                sceneV.recycle(); return outV
            }
            "LEADER" -> { banner = "LÍDER DA LIGA!"; big = "1º"; info = "NA RODADA ${last?.round ?: ""}" + (comp?.let { " • $it" } ?: ""); plate = "CAMPANHA" to rec; foot = "No topo da tabela!" }
            "TITLE" -> { banner = "CAMPEÃO DA LIGA!"; big = "CAMPEÃO"; info = comp.orEmpty(); plate = "CAMPANHA" to rec; foot = "Obrigado, torcida!" }
            "OBJECTIVE" -> {
                val pos = num(f[K.LEAGUE_POS]?.value)
                banner = "OBJETIVO ALCANÇADO!"; big = "${pos ?: ""}º LUGAR"; info = comp.orEmpty(); plate = "CAMPANHA" to rec; foot = "Obrigado, torcida!"
            }
            else -> {   // CAMP, SEASON (à mão)
                if (ms.isEmpty()) return null
                val bad = ms.size >= 3 && aprov < 40
                banner = if (c.kind == "SEASON") "RESUMO DA TEMPORADA" else if (bad) "HORA DE REAGIR" else "CAMPANHA ATÉ AGORA"; big = rec
                info = (comp?.let { "$it  •  " } ?: "") + "gols $gf × $ga"; plate = "APROVEITAMENTO" to "$aprov%"
                foot = if (bad) "Não está bom, mas dá para melhorar!" else if (c.kind == "SEASON") "Obrigado, torcida!" else "A jornada continua!"
                badScene = bad
            }
        }
        // com foto real do jogador a cena é só o estádio (sem atleta fictício ao lado do rosto verdadeiro)
        val scene = ArtsAi.scene(ArtsAi.prompt(if (photo != null) "SEASON" else if (badScene) "RECOVER" else c.kind, colors, kit, look), seed) ?: return null
        val hero = c.kind in listOf("EXPECT", "STREAK", "LEADER", "CAMP", "SEASON")
        val awayG = c.kind == "GOLEADA" && last?.home == false
        val out = ArtsDraw.poster(th, scene, if (awayG) oppCrest else crest, if (awayG) crest else oppCrest, banner, big, info, plate, foot, heroCrest = hero, look = ArtsDraw.Look(photo = photo, kind = c.kind))
        scene.recycle()
        return out
    }

    /** Cores do time: o tom mais presente do escudo vira o fundo escuro e a camisa; o segundo (ou dourado/verde) vira o destaque. */
    internal fun theme(crest: Bitmap?, slot: Int): ArtsDraw.Theme {
        var h1 = intArrayOf(140, 215, 355, 275)[(slot - 1).coerceIn(0, 3)].toFloat()
        var h2: Float? = null
        if (crest != null) {
            val s = Bitmap.createScaledBitmap(crest, 32, 32, true)
            val w = FloatArray(12)
            val hsv = FloatArray(3)
            for (y in 0 until 32) for (x in 0 until 32) {
                val px = s.getPixel(x, y)
                if ((px ushr 24) < 128) continue
                Color.colorToHSV(px, hsv)
                if (hsv[1] < 0.35f || hsv[2] < 0.25f) continue
                w[(hsv[0] / 30f).toInt().coerceIn(0, 11)] += hsv[1] * hsv[2]
            }
            s.recycle()
            val order = w.indices.sortedByDescending { w[it] }
            if (w[order[0]] > 0f) {
                h1 = order[0] * 30f + 15f
                val sec = order.drop(1).firstOrNull { w[it] > w[order[0]] * 0.25f && Math.min(Math.abs(it - order[0]), 12 - Math.abs(it - order[0])) >= 2 }
                if (sec != null) h2 = sec * 30f + 15f
            }
        }
        val bg = Color.HSVToColor(floatArrayOf(h1, 0.85f, 0.34f))
        val kit = Color.HSVToColor(floatArrayOf(h1, 0.88f, 0.80f))
        val accent = Color.HSVToColor(floatArrayOf(h2 ?: if (h1 in 35f..75f) 140f else 48f, 0.95f, 1f))
        return ArtsDraw.Theme(bg, accent, kit)
    }

    // ------------------------------------------------------------------ galeria e compartilhamento
    fun saveToGallery(ctx: Context, it: Item): Uri? {
        val sp = ctx.getSharedPreferences("arts_saved", Context.MODE_PRIVATE)
        sp.getString(it.id + "|" + it.at, null)?.let { u -> return Uri.parse(u) }
        val f = File(it.file)
        if (!f.exists()) return null
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "osm_s${it.slot}_${it.at}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OSM Coach")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { i -> i.copyTo(o) } }
        sp.edit().putString(it.id + "|" + it.at, uri.toString()).apply()
        return uri
    }

    fun share(ctx: Context, it: Item) {
        val uri = saveToGallery(ctx, it) ?: return
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Compartilhar arte").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

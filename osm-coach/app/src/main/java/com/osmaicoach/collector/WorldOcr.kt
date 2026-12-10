package com.osmaicoach.collector

import android.content.Context
import org.json.JSONObject

/**
 * Base Mundial — ponte bidirecional com o OCR EXISTENTE (não há segundo OCR e nada espera a rede):
 *  OCR → [observe] grava a observação original (texto bruto + normalizado + contexto do slot) → [resolvePending] compara com a base local (aliases, IDs, contexto) → confiança →
 *  confirmação segura OU pendência reavaliável → mapeamento OSM↔real POR SLOT → enriquecimento externo assíncrono (Wikidata) → nova avaliação.
 * Camadas separadas: aqui só entram identidade e fatos reais; força/valor/atributos do jogo continuam nos planos do app e nunca são sobrescritos.
 */
object WorldOcr {
    private const val KIND_CLUB = "club"; private const val KIND_PLAYER = "player"

    /** Fila própria (1 thread, prioridade baixa, no máx. 40 pendentes — descarta as mais antigas): o OCR/captura NUNCA espera o banco da Base. */
    private val exec = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(40), { r -> Thread(r, "world-ocr").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }, java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    fun submit(ctx: Context, slot: Int, ex: Extraction, now: Long, canon: ((String, String) -> String?)? = null) { val app = ctx.applicationContext; exec.execute { runCatching { fromExtraction(app, slot, ex, now, canon) } } }

    /** Roda na fila de [submit]: barato, sem rede, falha isolada. */
    /** [canon] (nome, papel) → nome canônico do cadastro de clubes do slot; null = lixo/clube que não é da liga (não vira observação). */
    fun fromExtraction(ctx: Context, slot: Int, ex: Extraction, now: Long, canon: ((String, String) -> String?)? = null) {
        val db: WorldSql = AndroidSql(WorldDb.get(ctx).w)
        val capture = "${ex.type}:${now / 3_600_000L}"           // mesma tela na mesma hora = a MESMA evidência
        val league = ex.fields[K.COMPETITION]?.value
        fun obs(kind: String, raw: String?, ctxJson: JSONObject) {
            var r = raw?.trim()?.takeIf { it.length >= 2 } ?: return
            if (kind == KIND_CLUB && canon != null) r = canon(r, ctxJson.optString("role"))?.trim()?.takeIf { it.length >= 2 } ?: return
            val norm = WorldNorm.fold(r).takeIf { it.isNotEmpty() } ?: return
            if (WorldCatalog.isIgnored(db, kind, norm)) return
            db.exec("INSERT OR IGNORE INTO football_ocr_observations(slot,screen,kind,raw,norm,context,capture_key,at,league) VALUES(?,?,?,?,?,?,?,?,?)", arrayOf(slot, ex.type.name, kind, r, norm, ctxJson.put("league", league).toString(), capture, now, league))
        }
        ex.fields[K.TEAM]?.value?.let { obs(KIND_CLUB, it, JSONObject().put("role", "meu")) }
        ex.fields[K.RIVAL_TEAM]?.value?.let { obs(KIND_CLUB, it, JSONObject().put("role", "rival")) }
        ex.ownerTeam?.let { obs(KIND_CLUB, it, JSONObject().put("role", "meu")) }
        for (m in ex.matches) m.opponent?.takeIf { !Fixtures.notAClub(it) }?.let { obs(KIND_CLUB, it, JSONObject().put("role", "adversario")) }
        for (cr in ex.crests) cr.team.takeIf { it.isNotBlank() }?.let { obs(KIND_CLUB, it, JSONObject().put("role", "liga")) }
        for (p in ex.players) obs(KIND_PLAYER, p.name, JSONObject().put("age", p.age).put("pos", p.posCode).put("cat", p.cat).put("owner", "?").put("nameKey", Txt.key(p.name)))
    }

    /**
     * CARD GRANDE do jogador (Plantel → toque no jogador): mostra o NOME COMPLETO ("ANSU FATI") e a idade; o elenco só mostra o sobrenome ("Fati"). O nome completo
     * vai para o contexto da observação do nome curto e o grupo é reavaliado (a identificação passa a casar pelo nome inteiro). Roda na fila baixa, sem rede.
     */
    fun bigCard(ctx: Context, slot: Int, shortName: String, fullShown: String) {
        val app = ctx.applicationContext
        exec.execute { runCatching {
            val full = fullShown.trim().lowercase().split(Regex("\\s+")).joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            if (full.length < 3) return@runCatching
            val db: WorldSql = AndroidSql(WorldDb.get(app).w); val norm = WorldNorm.fold(shortName)
            val rows = db.q("SELECT id,context FROM football_ocr_observations WHERE kind='player' AND norm=? AND slot=?", norm, slot.toString()) { Pair(it.getLong(0), it.getString(1)) }
            var changed = false
            for ((id, cj) in rows) {
                val j = runCatching { JSONObject(cj ?: "{}") }.getOrDefault(JSONObject())
                if (j.optString("full") == full) continue
                db.exec("UPDATE football_ocr_observations SET context=?,status='novo' WHERE id=?", arrayOf(j.put("full", full).toString(), id)); changed = true
            }
            if (changed) { db.exec("DELETE FROM football_osm_entity_mappings WHERE osm_kind='player' AND osm_key=? AND slot=? AND status IN ('desconhecido','ambíguo') AND algo<>'manual'", arrayOf(norm, slot)); UiBus.bump() }
        } }
    }

    /**
     * Card grande de jogador que NÃO está no meu elenco (vendido, aberto pelo histórico de transferências): o nome completo + a idade valem para as observações
     * de nome curto de QUALQUER slot cujo nome é o último nome (ou parte) do card e cuja idade lida bate. Sem idade conhecida na observação não adivinha.
     */
    fun bigCardAny(ctx: Context, fullShown: String, age: Int) {
        val app = ctx.applicationContext
        exec.execute { runCatching {
            val full = fullShown.trim().lowercase().split(Regex("\\s+")).joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            val words = WorldNorm.fold(full).split(' ').filter { it.length >= 2 }
            if (words.size < 2) return@runCatching
            val db: WorldSql = AndroidSql(WorldDb.get(app).w)
            val rows = db.q("SELECT id,norm,slot,context FROM football_ocr_observations WHERE kind='player'") { arrayOf<Any?>(it.getLong(0), it.getString(1), it.getInt(2), it.getString(3)) }
            val done = HashSet<String>()
            for (r in rows) {
                val norm = (r[1] as String?) ?: continue
                if (norm.length < 3 || norm !in words) continue
                val j = runCatching { JSONObject((r[3] as String?) ?: "{}") }.getOrDefault(JSONObject())
                if (!j.has("age") || j.isNull("age") || j.optInt("age", -1) != age) continue
                if (j.optString("full") == full) continue
                db.exec("UPDATE football_ocr_observations SET context=?,status='novo' WHERE id=?", arrayOf(j.put("full", full).toString(), r[0] as Long))
                done.add(norm + "|" + (r[2] as Int))
            }
            for (d in done) {
                val (norm, slot) = d.split('|')
                db.exec("DELETE FROM football_osm_entity_mappings WHERE osm_kind='player' AND osm_key=? AND slot=? AND status IN ('desconhecido','ambíguo') AND algo<>'manual'", arrayOf(norm, slot.toInt()))
            }
            if (done.isNotEmpty()) UiBus.bump()
        } }
    }

    // ------------------------------------------------------------------ resolução
    internal fun clubCandidates(db: WorldSql, raw: String, key: WorldNorm.ClubKey): List<WorldIdentity.ClubC> {
        val first = key.core.substringBefore(' ')
        val rows = db.q(
            """SELECT DISTINCT c.id,c.name,c.iso2,c.marker,c.prominence,c.city FROM football_clubs c LEFT JOIN football_entity_aliases a ON a.entity_type='club' AND a.entity_id=c.id
               WHERE c.name_key=? OR a.alias_key=? OR (c.name_key LIKE ? AND length(c.name_key)<=?) OR c.id IN (SELECT entity_id FROM football_pull_hits h WHERE h.kind='club' AND h.key=?) LIMIT 80""", key.core, WorldNorm.fold(raw), "$first%", (key.core.length + 8).toString(), WorldNorm.fold(raw)
        ) { arrayOf<Any?>(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getInt(4), it.getString(5)) }
        return rows.map { r ->
            val id = r[0] as Long; val name = r[1] as String
            val aliases = db.q("SELECT alias FROM football_entity_aliases WHERE entity_type='club' AND entity_id=? LIMIT 8", id.toString()) { it.getString(0) }
            val league = db.q("SELECT comp.name FROM football_competition_clubs cc JOIN football_competitions comp ON comp.id=cc.competition_id WHERE cc.club_id=? LIMIT 1", id.toString()) { it.getString(0) }.firstOrNull()
            WorldIdentity.ClubC(id, name, aliases, r[2] as String?, (r[3] as String?) ?: "", league, r[4] as Int, r[5] as String?)
        }
    }

    internal fun playerCandidates(db: WorldSql, pk: WorldNorm.PlayerKey): List<WorldIdentity.PlayerC> {
        if (pk.surname.isEmpty()) return emptyList()
        val rows = db.q("SELECT id,name,full_name,birth_year,COALESCE(nationality,nationality_iso),position,tm_id,apif_id FROM football_players WHERE surname_key=? OR name_key=? OR id IN (SELECT entity_id FROM football_pull_hits h WHERE h.kind='player' AND h.key=?) LIMIT 300", pk.surname, pk.full, pk.full) {
            WorldIdentity.PlayerC(it.getLong(0), it.getString(1), it.getString(2), emptyList(), if (it.isNull(3)) null else it.getInt(3), it.getString(4), it.getString(5), !it.getString(6).isNullOrBlank() || !it.getString(7).isNullOrBlank())
        }
        return if (pk.initial.isNotEmpty() && pk.given.isNotEmpty()) rows.filter { WorldNorm.playerKey(it.name).initial.let { i -> i.isEmpty() || i == pk.initial } || WorldNorm.fold(it.fullName ?: "").startsWith(pk.initial) } else rows
    }

    internal fun setMapping(db: WorldSql, kind: String, key: String, slot: Int, entityId: Long?, status: String, score: Int, evidence: String, nObs: Int) {
        val now = System.currentTimeMillis()
        if ((db.long("SELECT COUNT(*) FROM football_osm_entity_mappings WHERE osm_kind=? AND osm_key=? AND slot=? AND algo='manual'", kind, key, slot.toString()) ?: 0L) > 0L) return   // confirmação manual nunca é sobrescrita pela automática
        val old = db.q("SELECT id,status,entity_id FROM football_osm_entity_mappings WHERE osm_kind=? AND osm_key=? AND slot=?", kind, key, slot.toString()) { Triple(it.getLong(0), it.getString(1), if (it.isNull(2)) null else it.getLong(2)) }.firstOrNull()
        if (old == null) {
            db.exec("INSERT INTO football_osm_entity_mappings(osm_kind,osm_key,slot,entity_type,entity_id,status,score,evidence,algo,observations,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", arrayOf(kind, key, slot, kind, entityId, status, score, evidence, WorldIdentity.ALGO, nObs, now, now))
            db.exec("INSERT INTO football_validation_history(osm_kind,osm_key,slot,action,from_status,to_status,score,reason,at) VALUES(?,?,?,?,?,?,?,?,?)", arrayOf(kind, key, slot, "avaliado", null, status, score, evidence, now))
        } else {
            // confirmado manualmente/desfeito não é sobrescrito automaticamente por um escore pior
            if (old.second == "desfeito") return
            if (old.second != status || old.third != entityId) db.exec("INSERT INTO football_validation_history(mapping_id,osm_kind,osm_key,slot,action,from_status,to_status,score,reason,at) VALUES(?,?,?,?,?,?,?,?,?,?)", arrayOf(old.first, kind, key, slot, "reavaliado", old.second, status, score, evidence, now))
            db.exec("UPDATE football_osm_entity_mappings SET entity_id=?,status=?,score=?,evidence=?,algo=?,observations=?,updated_at=? WHERE id=?", arrayOf(entityId, status, score, evidence, WorldIdentity.ALGO, nObs, now, old.first))
        }
    }

    private fun statusName(s: WorldIdentity.Status) = s.label

    /** Dependências que só existem no aparelho (bandeira identificada, busca externa): injetadas para a avaliação poder ser testada no JVM com dados reais. */
    class Env(val natIso: (Int, String) -> String?, val enrich: (String) -> Boolean, val pullClub: (String) -> Boolean = { true }, val pullPlayer: (String) -> Boolean = { true })

    class Group(val kind: String, val norm: String, val slot: Int, val raw: String, val independent: Int, val context: JSONObject)

    internal fun pendingGroups(db: WorldSql, max: Int): List<Group> = db.q(
        """SELECT kind,norm,slot,MIN(raw),COUNT(DISTINCT capture_key),MAX(context) FROM football_ocr_observations
           WHERE status='novo' OR (kind||'|'||norm||'|'||slot) IN (SELECT osm_kind||'|'||osm_key||'|'||slot FROM football_osm_entity_mappings WHERE status NOT IN ('confirmado','desfeito') AND observations<>(SELECT COUNT(DISTINCT capture_key) FROM football_ocr_observations o WHERE o.kind=osm_kind AND o.norm=osm_key AND o.slot=football_osm_entity_mappings.slot))
           GROUP BY kind,norm,slot LIMIT $max""") { Group(it.getString(0)!!, it.getString(1)!!, it.getInt(2), it.getString(3)!!, it.getInt(4), runCatching { JSONObject(it.getString(5) ?: "{}") }.getOrDefault(JSONObject())) }

    /** Avalia as observações (local e rápido). Devolve quantos grupos foram avaliados. */
    fun evaluate(db: WorldSql, env: Env, groups: List<Group>): Int {
        var done = 0
        for (g in groups) {
            // candidatos vêm do Supabase (só o nome lido); sem rede/limite o grupo continua "novo" para a próxima rodada (não vira "desconhecido" por falta de candidatos)
            if (!runCatching { if (g.kind == KIND_CLUB) env.pullClub(g.raw) else env.pullPlayer(g.raw) }.getOrDefault(false)) continue
            if (g.kind == KIND_PLAYER) g.context.optString("full").takeIf { it.isNotBlank() && it != "null" }?.let { f -> runCatching { env.pullPlayer(f) } }
            done++
            runCatching { if (g.kind == KIND_CLUB) resolveClub(db, g.slot, g.raw, g.norm, g.independent, g.context) else resolvePlayer(db, env, g.slot, g.raw, g.norm, g.independent, g.context) }
            db.exec("UPDATE football_ocr_observations SET status='avaliado',algo=? WHERE kind=? AND norm=? AND slot=? AND status='novo'", arrayOf(WorldIdentity.ALGO, g.kind, g.norm, g.slot))
        }
        if (done > 0) runCatching { mergeVariants(db) }
        return done
    }

    /**
     * Mesmo jogador lido de dois jeitos pelo OCR ("Jiakpona"/"Jiakponna", "Kukharevydh"/"Kukharevych"): no MESMO slot, com a MESMA idade e posição e nome muito parecido,
     * o que já foi identificado vale para a variante que ficou sem cadastro (como "provável", com a evidência dizendo de quem herdou). Nunca mexe em escolha manual.
     */
    internal fun mergeVariants(db: WorldSql) {
        class O(val slot: Int, val norm: String, val age: Int?, val pos: String?)
        val obs = HashMap<String, O>()
        for (r in db.rows("SELECT slot,norm,MAX(context) FROM football_ocr_observations WHERE kind='player' GROUP BY slot,norm")) {
            val slot = r[0]?.toIntOrNull() ?: continue; val norm = r[1] ?: continue
            val j = runCatching { JSONObject(r[2] ?: "{}") }.getOrDefault(JSONObject())
            obs["$slot|$norm"] = O(slot, norm, j.optInt("age", -1).takeIf { it > 0 }, j.optString("pos").takeIf { it.isNotBlank() && it != "null" })
        }
        val good = db.rows("SELECT osm_key,slot,entity_id,score FROM football_osm_entity_mappings WHERE osm_kind='player' AND status IN ('confirmado','muito alta','provável') AND entity_id IS NOT NULL")
            .mapNotNull { r -> val o = obs["${r[1]}|${r[0]}"] ?: return@mapNotNull null; if (o.age == null) null else Triple(o, r[2]!!.toLong(), r[3]?.toIntOrNull() ?: 90) }
        if (good.isEmpty()) return
        val bad = db.rows("SELECT osm_key,slot FROM football_osm_entity_mappings WHERE osm_kind='player' AND status IN ('desconhecido','ambíguo') AND algo<>'manual'")
        for (b in bad) {
            val o = obs["${b[1]}|${b[0]}"] ?: continue
            if (o.age == null || o.norm.length < 5) continue
            val src = good.filter { (g, _, _) -> g.slot == o.slot && g.norm != o.norm && g.age == o.age && g.norm.length >= 5 && (g.pos == null || o.pos == null || WorldIdentity.posGroup(g.pos) == WorldIdentity.posGroup(o.pos)) && WorldNorm.levRatio(g.norm, o.norm) >= 0.80 }
                .distinctBy { it.second }
            val one = src.singleOrNull() ?: continue
            setMapping(db, KIND_PLAYER, o.norm, o.slot, one.second, WorldIdentity.Status.PROBABLE.label, minOf(one.third, 92), "variante de OCR de \"${one.first.norm}\" (mesmo slot, idade e posição, nome quase igual) • margem 0 • 1 observação(ões) independente(s)", 1)
        }
    }

    fun resolvePending(ctx: Context, max: Int = 300): Int {
        val db = WorldDb.get(ctx); val sql = AndroidSql(db.w)
        val wanted = WorldRemote.cfg(ctx) != null
        val remote = wanted && WorldSync.networkOk(ctx)
        var pulls = 0
        val env = Env(
            natIso = { slot, key -> runCatching { natIso(ctx, slot, key) }.getOrNull() },
            pullClub = { name -> if (!remote) !wanted else if (pulls++ > 300) false else WorldRemote.pullClub(ctx, sql, name) },
            pullPlayer = { name -> if (!remote) !wanted else if (pulls++ > 300) false else WorldRemote.pullPlayer(ctx, sql, name) },
            // 2ª fonte quando o Supabase não tem o jogador (ou só tem candidato fraco): API-Football (chave do usuário) e, sem Supabase, o Wikidata
            enrich = { name ->
                val api = remote && WorldApif.enabled(ctx) && runCatching { WorldApif.search(ctx, sql, name) }.getOrDefault(-1) > 0
                val wiki = !wanted && budget(ctx) && run { val hits = runCatching { WorldWikidata.searchPlayers(ctx, db, name) }.getOrNull().orEmpty(); hits.forEach { runCatching { WorldWikidata.savePlayer(db, WorldImport.Countries.index(sql), it) } }; hits.isNotEmpty() }
                api || wiki
            }
        )
        val n = evaluate(sql, env, pendingGroups(sql, max))
        if (n > 0) UiBus.bump()
        return n
    }

    private fun resolveClub(db: WorldSql, slot: Int, raw: String, norm: String, independent: Int, ctx: JSONObject) {
        val league = ctx.optString("league").takeIf { it.isNotBlank() && it != "null" }
        val iso = league?.let { Flags.isoFromCompetition(it) }?.lowercase()
        val key = WorldNorm.clubKey(raw)
        val r = WorldIdentity.matchClub(WorldIdentity.ClubObs(raw, iso, league, independent), clubCandidates(db, raw, key))
        val ev = r.reasons.joinToString("; ") + " • margem ${r.margin} • $independent observação(ões) independente(s)"
        setMapping(db, KIND_CLUB, norm, slot, r.best?.id, statusName(r.status), r.score, ev, independent)
        if (r.status == WorldIdentity.Status.CONFIRMED && r.best != null) {
            db.exec("UPDATE football_clubs SET osm_seen=osm_seen+1,name_osm=COALESCE(name_osm,?) WHERE id=?", arrayOf(raw, r.best.id))
            db.exec("INSERT OR IGNORE INTO football_entity_aliases(entity_type,entity_id,alias,alias_key,kind,source_id) VALUES('club',?,?,?, 'osm','ocr')", arrayOf(r.best.id, raw, norm))
        }
        if (r.status == WorldIdentity.Status.UNRESOLVED) unresolved(db, KIND_CLUB, raw, norm, slot, ctx)
    }

    private fun resolvePlayer(db: WorldSql, env: Env, slot: Int, rawShort: String, norm: String, independent: Int, c: JSONObject) {
        val full = c.optString("full").takeIf { it.isNotBlank() && it != "null" }
        val raw = full ?: rawShort                                     // com o card grande lido, o nome INTEIRO decide
        val pk = WorldNorm.playerKey(raw)
        val age = c.optInt("age", -1).takeIf { it > 0 }
        val iso = env.natIso(slot, c.optString("nameKey"))
        val obs = WorldIdentity.PlayerObs(raw, age, nationality = iso?.let { i -> db.q("SELECT name_en FROM football_countries WHERE iso2=?", i) { it.getString(0) }.firstOrNull() }, position = c.optString("pos").takeIf { it.isNotBlank() && it != "null" }, independent = independent)
        fun cands(): List<WorldIdentity.PlayerC> = playerCandidates(db, pk).let { a -> if (full == null) a else (a + playerCandidates(db, WorldNorm.playerKey(rawShort))).distinctBy { it.id } }
        var r = WorldIdentity.matchPlayer(obs, cands())
        // sem candidato forte localmente: busca no Wikidata (assíncrona, limitada, sem bloquear o OCR) e reavalia
        if ((r.status == WorldIdentity.Status.UNRESOLVED || r.status == WorldIdentity.Status.AMBIGUOUS || r.score < 90) && pk.surname.length >= 3 && env.enrich(raw)) r = WorldIdentity.matchPlayer(obs, cands())
        val ev = r.reasons.joinToString("; ") + " • margem ${r.margin} • $independent observação(ões) independente(s)"
        setMapping(db, KIND_PLAYER, norm, slot, r.best?.id, statusName(r.status), r.score, ev, independent)
        if (r.status == WorldIdentity.Status.CONFIRMED && r.best != null) {
            db.exec("UPDATE football_players SET osm_seen=osm_seen+1,validation=1,status=CASE WHEN status='desconhecido' THEN 'ativo' ELSE status END WHERE id=?", arrayOf(r.best.id))
            db.exec("INSERT OR IGNORE INTO football_entity_aliases(entity_type,entity_id,alias,alias_key,kind,source_id) VALUES('player',?,?,?, 'osm','ocr')", arrayOf(r.best.id, rawShort, norm))
        }
        if (r.status == WorldIdentity.Status.UNRESOLVED) unresolved(db, KIND_PLAYER, raw, norm, slot, c)
    }

    /** ISO da bandeira do jogador (a identificação do app, já conferida) — evidência independente do nome. */
    private fun natIso(ctx: Context, slot: Int, nameKey: String): String? {
        if (nameKey.isBlank()) return null
        val j = kotlinx.coroutines.runBlocking { Repo(ctx).dao.plan(slot, "natiso4")?.json } ?: return null
        return JSONObject(j).optString(nameKey).takeIf { it.isNotBlank() }
    }

    private fun unresolved(db: WorldSql, kind: String, raw: String, norm: String, slot: Int, attrs: JSONObject) {
        val now = System.currentTimeMillis()
        db.exec("INSERT INTO football_unresolved_entities(kind,name,norm,slot,attrs,first_seen,last_seen) VALUES(?,?,?,?,?,?,?) ON CONFLICT(kind,norm,slot) DO UPDATE SET last_seen=excluded.last_seen,seen_count=seen_count+1,attrs=excluded.attrs", arrayOf(kind, raw, norm, slot, attrs.toString(), now, now))
    }

    /** No máx. 12 buscas externas por dia para identidade (reserva pequena; não disputa cota com nada). */
    private fun budget(ctx: Context): Boolean = WorldDb.get(ctx).callsToday("wikidata_identity") < 12 && run { WorldDb.get(ctx).bumpUsage("wikidata_identity", 200); true }

    // ------------------------------------------------------------------ desfazer (sem perder observações)
    fun undo(ctx: Context, kind: String, key: String, slot: Int) {
        val db: WorldSql = AndroidSql(WorldDb.get(ctx).w); val now = System.currentTimeMillis()
        val old = db.q("SELECT id,status FROM football_osm_entity_mappings WHERE osm_kind=? AND osm_key=? AND slot=?", kind, key, slot.toString()) { Pair(it.getLong(0), it.getString(1)) }.firstOrNull() ?: return
        db.exec("UPDATE football_osm_entity_mappings SET status='desfeito',entity_id=NULL,updated_at=? WHERE id=?", arrayOf(now, old.first))
        db.exec("INSERT INTO football_validation_history(mapping_id,osm_kind,osm_key,slot,action,from_status,to_status,reason,at) VALUES(?,?,?,?,?,?,?,?,?)", arrayOf(old.first, kind, key, slot, "desfeito", old.second, "desfeito", "desfeito pelo usuário (as observações continuam guardadas)", now))
        UiBus.bump()
    }
    /** Deixa o motor reavaliar de novo (tira o "desfeito"). */
    fun reopen(ctx: Context, kind: String, key: String, slot: Int) {
        val db: WorldSql = AndroidSql(WorldDb.get(ctx).w)
        db.exec("DELETE FROM football_osm_entity_mappings WHERE osm_kind=? AND osm_key=? AND slot=? AND status='desfeito'", arrayOf(kind, key, slot))
        db.exec("UPDATE football_ocr_observations SET status='novo' WHERE kind=? AND norm=? AND slot=?", arrayOf(kind, key, slot))
        UiBus.bump()
    }

    /** Identidade real de um jogador (para a tela do jogador, busca de fotos e prompts): só se confirmada ou provável. */
    class RealPlayer(val name: String, val fullName: String?, val dob: String?, val nationality: String?, val iso: String?, val position: String?, val heightCm: Int?, val status: String, val score: Int, val wikidata: String?,
                     val apifId: String? = null, val tmId: String? = null, val reepId: String? = null)
    /**
     * Busca a identificação do jogador NO SLOT. A de outro slot só vale se for o MESMO jogador: idade igual e posição compatível lidas nos dois slots
     * (nome curto igual não basta: dois "Silva" em slots diferentes são pessoas diferentes).
     */
    fun realPlayer(ctx: Context, slot: Int, playerName: String): RealPlayer? = realPlayerIn(AndroidSql(WorldDb.get(ctx).readableDatabase), slot, playerName)

    internal class ObsCtx(val age: Int?, val posGroup: String?)
    private fun obsCtx(db: WorldSql, norm: String, slot: Int): ObsCtx? {
        val row = db.rows("SELECT MAX(context) FROM football_ocr_observations WHERE kind='player' AND norm=? AND slot=?", norm, slot.toString()).firstOrNull()?.get(0) ?: return null
        val j = runCatching { JSONObject(row) }.getOrNull() ?: return null
        return ObsCtx(j.optInt("age", -1).takeIf { it > 0 }, WorldIdentity.posGroup(j.optString("pos").takeIf { it.isNotBlank() && it != "null" }))
    }
    /** Mesmo jogador? Precisa ter a idade lida nos dois e igual; posição só pesa se as duas existirem. */
    internal fun sameContext(a: ObsCtx?, b: ObsCtx?): Boolean =
        a?.age != null && b?.age != null && a.age == b.age && (a.posGroup == null || b.posGroup == null || a.posGroup == b.posGroup)

    internal fun realPlayerIn(db: WorldSql, slot: Int, playerName: String): RealPlayer? {
        val k = WorldNorm.fold(playerName)
        val rows = db.q(
            """SELECT p.name,p.full_name,p.dob,p.nationality,p.nationality_iso,p.position,p.height_cm,m.status,m.score,p.wikidata,p.apif_id,p.tm_id,p.reep_id,m.slot
               FROM football_osm_entity_mappings m JOIN football_players p ON p.id=m.entity_id
               WHERE m.osm_kind='player' AND m.osm_key=? AND m.status IN ('confirmado','muito alta','provável')
               ORDER BY (m.slot=?) DESC, CASE m.status WHEN 'confirmado' THEN 0 WHEN 'muito alta' THEN 1 ELSE 2 END, m.score DESC""", k, slot.toString()
        ) { Pair(RealPlayer(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), if (it.isNull(6)) null else it.getInt(6), it.getString(7), it.getInt(8), it.getString(9), it.getString(10), it.getString(11), it.getString(12)), it.getInt(13)) }
        rows.firstOrNull { it.second == slot }?.let { return it.first }
        val mine = obsCtx(db, k, slot) ?: return null
        return rows.firstOrNull { (_, s) -> s != slot && sameContext(mine, obsCtx(db, k, s)) }?.first
    }

    /** Nome REAL do clube lido pelo OCR (para achar escudo/foto com o nome certo quando o OCR errou uma letra). */
    fun realClubName(ctx: Context, osmName: String): String? = runCatching {
        val db: WorldSql = AndroidSql(WorldDb.get(ctx).readableDatabase)
        db.q("SELECT c.name FROM football_osm_entity_mappings m JOIN football_clubs c ON c.id=m.entity_id WHERE m.osm_kind='club' AND m.osm_key=? AND m.status IN ('confirmado','muito alta','provável') ORDER BY CASE m.status WHEN 'confirmado' THEN 0 ELSE 1 END, m.score DESC LIMIT 1", WorldNorm.fold(osmName)) { it.getString(0) }.firstOrNull()
    }.getOrNull()

    /** Nome lido como clube que não é clube (apelido de treinador, faixa, OCR quebrado): excluído por você ou sem NENHUM candidato no cadastro (45 mil clubes). Com o Supabase fora, nunca decide. */
    fun isJunkClub(ctx: Context, name: String): Boolean = runCatching {
        if (WorldRemote.cfg(ctx) == null) return false
        val db: WorldSql = AndroidSql(WorldDb.get(ctx).readableDatabase); val k = WorldNorm.fold(name)
        if ((db.long("SELECT COUNT(*) FROM football_ignored WHERE kind='club' AND norm=?", k) ?: 0L) > 0L) return true
        val st = db.q("SELECT status FROM football_osm_entity_mappings WHERE osm_kind='club' AND osm_key=?", k) { it.getString(0) }
        st.isNotEmpty() && st.none { it in setOf("confirmado", "muito alta", "provável", "ambíguo") } && st.any { it == "desconhecido" }
    }.getOrDefault(false)
}

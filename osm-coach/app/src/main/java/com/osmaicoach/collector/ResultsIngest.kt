package com.osmaicoach.collector

import org.json.JSONObject

/** Liga os leitores de resultados da liga e da batalha à captura (chamado por `Repo.smartReads` em toda tela de um slot). */
object ResultsIngest {
    private val session = LeagueResults.Session()
    private val lock = kotlinx.coroutines.sync.Mutex()

    private suspend fun plan(repo: Repo, slot: Int, kind: String): JSONObject? = repo.dao.plan(slot, kind)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }

    suspend fun onScreen(repo: Repo, slot: Int, type: ScreenType, ocr: OcrResult, now: Long) {
        if (type != ScreenType.OTHER_OSM) return
        lock.lock()
        try {
            val f = repo.fieldMap(slot)
            val isBattleSlot = f[K.COMP_TYPE]?.value == "Batalha"
            val bp = Battle.parse(ocr)
            if (bp != null) {
                val my = repo.setting(Battle.SETTING, Battle.DEFAULT_TEAM).ifBlank { Battle.DEFAULT_TEAM }
                val mine = Battle.mySide(my, bp.left, bp.right) != null
                // tela de batalha: slot atribuído se for de batalha; senão, o ÚNICO slot de batalha (ambíguo = não grava, nunca mistura slots)
                val target = if (isBattleSlot) slot else if (mine) (1..4).filter { repo.fieldMap(it)[K.COMP_TYPE]?.value == "Batalha" }.singleOrNull() else null
                if (target != null) { battle(repo, target, bp, now); return }
                if (isBattleSlot || mine) { Diag.log("Batalha: tela lida mas o slot não é certo, nada salvo"); return }
            }
            if (!isBattleSlot) {
                // lista com cabeçalho de copa ("Oitavos-de-final"…) é a MESMA lista da liga: lê primeiro por ela (o leitor de cartões olharia a linha de baixo)
                val lp = LeagueResults.parse(ocr)
                val cup = if (lp?.stage != null) null else LeagueResults.parseCup(ocr)
                if (cup != null) cupStore(repo, slot, f, cup, now) else league(repo, slot, f, ocr, now)
            }
        } finally { lock.unlock() }
    }

    /** Clubes da temporada: não mudam (só o treinador). Classificação lida + meu time + rivais do calendário; com ≥8 nomes vira filtro do que a lista de Resultados trouxe. */
    internal suspend fun knownClubs(repo: Repo, slot: Int, f: Map<String, StoredField>): List<String> {
        val reg = registry(repo, slot, f)
        val out = ArrayList<String>()
        Clubs.confirmed(reg).forEach { out.add(it.name) }
        League.table(plan(repo, slot, "league"), "st").forEach { r -> if (!Clubs.junk(r.club)) out.add(Clubs.canon(reg, r.club) ?: r.club) }
        return out.distinctBy { Txt.key(it) }.fold(ArrayList<String>()) { acc, n -> if (acc.none { Clubs.same(it, n) }) acc.add(n); acc }
    }

    /** Cadastro de clubes do slot (plano `clubs`), já com o que é confiável: meu time e os rivais do Calendário. Grava se mudou. */
    internal suspend fun registry(repo: Repo, slot: Int, f: Map<String, StoredField>): MutableList<Clubs.Club> {
        val old = plan(repo, slot, "clubs")
        val reg = Clubs.parse(old)
        val before = Clubs.toJson(reg).toString()
        val now = System.currentTimeMillis()
        listOf(K.TEAM, K.HUB_TITLE, K.RIVAL_TEAM).forEach { k -> f[k]?.value?.takeIf { FieldMerge.known(it) }?.let { Clubs.learn(reg, it, "time", true, now) } }
        runCatching { repo.dao.matchesOf(slot).forEach { m -> Fixtures.opponent(m)?.let { Clubs.learn(reg, it, "calendario", true, now) } } }
        val after = Clubs.toJson(reg).toString()
        if (old == null || after != before) repo.dao.putPlan(PlanEntity(slot, "clubs", after, now))
        return reg
    }

    /** Troca o nome lido pelo nome conhecido; com a lista de clubes completa (≥8), descarta o que não é clube dela (ex.: "Casa", "35/45 PONTOS"). */
    internal fun clean(g: LeagueResults.Game, canon: List<String>): LeagueResults.Game? {
        if (LeagueResults.junkName(g.home) || LeagueResults.junkName(g.away)) return null
        if (canon.size < 8) return g
        val h = LeagueResults.knownClub(g.home, canon) ?: return null
        val a = LeagueResults.knownClub(g.away, canon) ?: return null
        return if (h == a) null else g.copy(home = h, away = a)
    }
    internal fun cleanPair(p: Pair<String, String>, canon: List<String>): Pair<String, String>? =
        clean(LeagueResults.Game(p.first, p.second, 0, 0), canon)?.let { Pair(it.home, it.away) }

    /** Copa: guardada à parte (chave "copa|…", "jornada" = fase 1..5), nunca misturada com as rodadas da liga. */
    private suspend fun cupStore(repo: Repo, slot: Int, f: Map<String, StoredField>, cup: LeagueResults.CupParsed, now: Long) {
        val comp = LeagueResults.compKey(f) ?: return
        val canon = knownClubs(repo, slot, f)
        var root = plan(repo, slot, "lres2"); var added = 0; var kept = 0
        for ((phase, games) in cup.games.groupBy({ it.first }, { it.second })) {
            val ok = games.mapNotNull { clean(it, canon) }; kept += ok.size
            if (ok.isEmpty()) continue
            val (j, n) = LeagueResults.store(root, "copa|$comp", phase, ok, canon, now); root = j; added += n
        }
        if (root != null) repo.dao.putPlan(PlanEntity(slot, "lres2", root.toString(), now))
        Diag.log("Copa S$slot: ${cup.games.size} jogos lidos, $kept de clubes conhecidos, $added novos")
        if (kept > 0) Diag.setReadMsg(2, "OTHER_OSM", "✓ Copa lida: $kept jogos") else Diag.setReadMsg(3, "OTHER_OSM", "⚠ Copa: nenhum jogo de clube conhecido")
        if (added > 0) UiBus.bump()
    }

    /** A tela parece Resultados (cabeçalho "Jornada N" ou fase da copa sob as bolinhas) mas nada foi lido. */
    private fun looksLikeResults(ocr: OcrResult): Boolean = ocr.lines.any { l ->
        l.yc < 0.40f && l.xc in 0.25f..0.75f && (Regex("(?:jornada|rodada)\\s*\\d{1,2}").containsMatchIn(Txt.norm(l.text)) || LeagueResults.phaseOf(l.text) != null)
    } && !Txt.norm(ocr.fullText).let { it.contains("classificacao") && it.contains("gm-gs") }

    private suspend fun league(repo: Repo, slot: Int, f: Map<String, StoredField>, ocr: OcrResult, now: Long) {
        val p = LeagueResults.parse(ocr)
        if (p == null) { if (looksLikeResults(ocr)) Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: não consegui ler os confrontos (role devagar)"); return }
        val comp = LeagueResults.compKey(f)
        if (comp == null) { Diag.log("Resultados da liga S$slot: competição desconhecida, nada salvo"); Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: competição do slot não lida"); return }
        // fase da copa: do cabeçalho, ou herdada da mesma rolagem (≤40 s); jornada: idem. Cabeçalho novo troca o contexto (copa nunca herda a jornada anterior e vice-versa)
        var stage = p.stage
        var round: Int? = null
        if (stage != null) { session.slot = slot; session.stage = stage; session.round = -1; session.at = now }
        else {
            round = LeagueResults.resolveRound(p, slot, now, session)
            if (p.round != null) session.stage = 0
            else if (round == null && session.slot == slot && session.stage > 0 && now - session.at <= LeagueResults.INHERIT_MS) { stage = session.stage; session.at = now }
        }
        val key = if (stage != null) "copa|$comp" else comp
        val rr = stage ?: round
        if (rr == null) { Diag.log("Resultados da liga S$slot: ${p.games.size} jogos sem cabeçalho de jornada/fase (sem continuidade), nada salvo"); Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: sem o cabeçalho da jornada — role do topo"); return }
        val canon = knownClubs(repo, slot, f)
        // copa e jogos a jogar: só clubes conhecidos (os clubes não mudam na temporada); liga: só troca pelo nome conhecido
        val games = if (stage != null) p.games.mapNotNull { clean(it, canon) } else p.games
        val pend = p.pending.mapNotNull { cleanPair(it, canon) }
        var added = 0
        if (games.isNotEmpty()) {
            val (j, n) = LeagueResults.store(plan(repo, slot, "lres2"), key, rr, games, if (stage != null) canon else League.table(plan(repo, slot, "league"), "st").map { it.club }, now)
            repo.dao.putPlan(PlanEntity(slot, "lres2", j.toString(), now)); added = n
        }
        if (pend.isNotEmpty()) repo.dao.putPlan(PlanEntity(slot, "lfix", LeagueResults.storePending(plan(repo, slot, "lfix"), key, rr, pend, now).toString(), now))
        val label = if (stage != null) "Copa • " + phaseLabel(stage) else "Jornada $rr"
        Diag.log("Resultados S$slot $label: ${p.games.size} jogos lidos (${games.size} válidos), $added novos, ${p.pending.size} a jogar (${pend.size} válidos)")
        if (games.isEmpty() && pend.isEmpty()) Diag.setReadMsg(3, "OTHER_OSM", "⚠ $label: nada válido lido (role a lista)")
        else {
            // progresso ACUMULADO da rodada (o OSM mostra 5 por tela): jogados guardados + a jogar, contra o que a rodada comporta
            val lres = plan(repo, slot, "lres2")
            val have = LeagueResults.games(lres, key).filter { it.round == rr }
            val pendAll = LeagueResults.pending(plan(repo, slot, "lfix"), key, rr, have)
            val total = have.size + pendAll.size
            val expected = if (stage != null) CUP_SIZE[stage] else canon.size.takeIf { it >= 8 }?.div(2)
            val tail = when {
                expected == null -> "$total jogos lidos até agora"
                total >= expected -> "completa ($total de $expected jogos)"
                else -> "$total de $expected jogos — role para ver o resto"
            }
            Diag.setReadMsg(if (expected != null && total >= expected) 2 else 1, "OTHER_OSM", "✓ $label: $tail")
        }
        if (added > 0 || pend.isNotEmpty()) UiBus.bump()
    }

    internal fun phaseLabel(n: Int) = when (n) { 1 -> "Fase preliminar"; 2 -> "Oitavos de final"; 3 -> "Quartos de final"; 4 -> "Meias finais"; else -> "Final" }

    private suspend fun battle(repo: Repo, slot: Int, p: Battle.Parsed, now: Long) {
        val my = repo.setting(Battle.SETTING, Battle.DEFAULT_TEAM).ifBlank { Battle.DEFAULT_TEAM }
        val round = p.round ?: session.takeIf { it.slot == slot && it.round > 0 && now - it.at <= LeagueResults.INHERIT_MS }?.round
        if (p.round != null) { session.slot = slot; session.round = p.round; session.at = now }
        val j = Battle.store(plan(repo, slot, "battle"), p, round, my, now)
        repo.dao.putPlan(PlanEntity(slot, "battle", j.toString(), now))
        Diag.log("Batalha S$slot${round?.let { " J$it" } ?: ""}: ${p.left} ${p.aggL}×${p.aggR} ${p.right}, ${p.rows.size} linhas")
        UiBus.bump()
    }
}

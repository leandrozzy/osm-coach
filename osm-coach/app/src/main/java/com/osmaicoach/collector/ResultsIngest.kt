package com.osmaicoach.collector

import org.json.JSONObject

/** Liga os leitores de resultados da liga e da batalha à captura (chamado por `Repo.smartReads` em toda tela de um slot). */
object ResultsIngest {
    private val session = LeagueResults.Session()
    private class Grow(var total: Int, var since: Long, var last: Long, var n: Int)
    private val grow = java.util.concurrent.ConcurrentHashMap<String, Grow>()
    private val lock = kotlinx.coroutines.sync.Mutex()

    private suspend fun plan(repo: Repo, slot: Int, kind: String): JSONObject? = repo.dao.plan(slot, kind)?.json?.let { runCatching { JSONObject(it) }.getOrNull() }

    suspend fun onScreen(repo: Repo, slot: Int, type: ScreenType, ocr: OcrResult, now: Long) {
        if (type != ScreenType.OTHER_OSM) { session.reset(); return }   // saiu de Resultados: o contexto de jornada/fase não sobrevive
        lock.lock()
        try {
            val f = repo.fieldMap(slot)
            val isBattleSlot = f[K.COMP_TYPE]?.value == "Batalha"
            val vs = Battle.parseVs(ocr)
            if (vs.isNotEmpty()) {
                // lista de Batalhas (um confronto por faixa "Jornada N"): grava cada um no slot de batalha (o único; ambíguo = não mistura slots)
                val my0 = repo.setting(Battle.SETTING, Battle.DEFAULT_TEAM).ifBlank { Battle.DEFAULT_TEAM }
                val target = if (isBattleSlot) slot else (1..4).filter { repo.fieldMap(it)[K.COMP_TYPE]?.value == "Batalha" }.singleOrNull()
                if (target == null) { Diag.log("Batalha: lista lida (${vs.size}) mas não há um único slot de batalha, nada salvo"); return }
                for (v in vs) {
                    if (Battle.mySide(my0, v.left, v.right) == null) Diag.log("Batalha: '${v.left}' × '${v.right}' não tem a minha equipe ('$my0'): lido, mas sem lado")
                    battle(repo, target, v, now)
                }
                Diag.setReadMsg(2, "OTHER_OSM", "✓ Batalhas lidas: ${vs.size} confronto(s)")
                return
            }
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
                LeagueResults.nickHint = runCatching { nickList(registry(repo, slot, f)).map { it.first }.toSet() }.getOrDefault(emptySet())
                val secs = LeagueResults.sections(ocr)
                val cup = if (secs.any { it.stage != null }) null else LeagueResults.parseCup(ocr)
                if (cup != null) cupStore(repo, slot, f, cup, now)
                else if (secs.isEmpty()) league(repo, slot, f, ocr, now, null)
                else for (sp in secs) league(repo, slot, f, ocr, now, sp)
            }
        } finally { lock.unlock() }
    }

    /** Clubes da temporada: não mudam (só o treinador). Classificação lida + meu time + rivais do calendário; com ≥8 nomes vira filtro do que a lista de Resultados trouxe. */
    internal suspend fun knownClubs(repo: Repo, slot: Int, f: Map<String, StoredField>): List<String> {
        val reg = registry(repo, slot, f)
        val out = ArrayList<String>()
        // lista do carrossel fechada: SÓ o cadastro (a tabela da Classificação gravada pode ter nome de treinador/lixo de leituras antigas)
        if (Clubs.carouselActive(reg, Clubs.expected(f, reg))) return reg.map { it.name }.distinctBy { Txt.key(it) }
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
        // fontes do cadastro: meu time e os cartões do Calendário (+ o carrossel, em `carousel`); o título do Hub e o "rival" do Pré-jogo trazem texto de jogador/banner e NÃO entram
        listOf(K.TEAM).forEach { k -> f[k]?.value?.takeIf { FieldMerge.known(it) }?.let { Clubs.learn(reg, it, "time", true, now) } }
        runCatching { repo.dao.matchesOf(slot).forEach { m -> Fixtures.opponent(m)?.let { Clubs.learn(reg, it, "calendario", true, now) } } }
        Clubs.prune(reg, Clubs.expected(f, reg)).takeIf { it.isNotEmpty() }?.let { Diag.log("Clubes S$slot: removidos do cadastro (não são clubes da competição): ${it.joinToString(", ")}") }
        val after = Clubs.toJson(reg).toString()
        if (old == null || after != before) repo.dao.putPlan(PlanEntity(slot, "clubs", after, now))
        return reg
    }

    /** Carrossel do topo do Calendário: ÚNICA fonte da lista de clubes da competição (nome limpo, apelido, variantes). */
    suspend fun carousel(repo: Repo, slot: Int, ocr: OcrResult, now: Long) {
        val entries = Clubs.readCarousel(ocr)
        if (entries.size < 2) return
        val f = repo.fieldMap(slot)
        val reg = registry(repo, slot, f)
        val before = Clubs.toJson(reg).toString()
        var n = 0
        for (e in entries) if (Clubs.learn(reg, e.name, "carrossel", true, now, e.nick) != null) n++
        Clubs.prune(reg, Clubs.expected(f, reg)).takeIf { it.isNotEmpty() }?.let { Diag.log("Clubes S$slot: removidos do cadastro: ${it.joinToString(", ")}") }
        val after = Clubs.toJson(reg).toString()
        if (after != before) repo.dao.putPlan(PlanEntity(slot, "clubs", after, now))
        val total = reg.count { "carrossel" in it.src }
        runCatching { cleanStored(repo, slot, repo.fieldMap(slot), now) }
        Diag.log("Carrossel S$slot: $n clubes lidos nesta tela, $total no cadastro (${reg.size} ao todo)")
        // mensagem exata para a rolagem lateral: quantos clubes já foram vistos e quais faltam
        val fm = repo.fieldMap(slot)
        val exp = Clubs.expected(fm, reg)
        val seen = Clubs.carouselClubs(reg)
        val others = reg.filter { c -> seen.none { it === c } }.map { it.name }
        fun names(l: List<String>) = l.take(4).joinToString(", ") + if (l.size > 4) " e mais ${l.size - 4}" else ""
        val stRows = if (exp == null) runCatching { League.table(repo.dao.plan(slot, "league")?.json?.let { org.json.JSONObject(it) }, "st") }.getOrDefault(emptyList()) else emptyList()
        when {
            exp != null && seen.size >= exp -> Diag.setCarousel(true, "✓ Clubes lidos: ${seen.size} de $exp — carrossel completo")
            exp != null && others.isNotEmpty() -> Diag.setCarousel(false, "● Clubes: ${seen.size} de $exp — role para o lado, faltam ${names(others)}")
            exp != null -> Diag.setCarousel(false, "● Clubes: ${seen.size} de $exp — role para o lado até ver todos")
            // Batalha/Copa sem total conhecido: a Classificação lida (completa) dá o total; carrossel com os mesmos clubes = completo
            exp == null && stRows.size >= 4 && seen.size >= stRows.size && stRows.all { r -> seen.any { Clubs.same(it.name, r.club) } } ->
                Diag.setCarousel(true, "✓ Clubes lidos: ${seen.size} de ${stRows.size} — carrossel completo (confere com a Classificação)")
            exp == null && stRows.size >= 4 && seen.size < stRows.size ->
                Diag.setCarousel(false, "● Clubes: ${seen.size} de ${stRows.size} — role para o lado, faltam ${names(stRows.map { it.club }.filter { n -> seen.none { Clubs.same(it.name, n) } })}")
            else -> Diag.setCarousel(false, "● Clubes: ${seen.size} lidos — role para o lado até o fim do carrossel")
        }
    }

    /** Limpa o que já estava gravado (jogos de resultados e a jogar) com a lista oficial de clubes; só regrava se mudou. */
    suspend fun cleanStored(repo: Repo, slot: Int, f: Map<String, StoredField>, now: Long) {
        val reg = registry(repo, slot, f)
        // lixo evidente (cronômetro, número colado, apelido de treinador) sai SEMPRE, mesmo com a lista de clubes aberta (S2: "5leandrozzy" e "2h 44m 32s" viravam jogo da rodada 5)
        val nicks = League.table(plan(repo, slot, "league"), "st").mapNotNull { it.nick }
        for (kind in listOf("lres2", "lfix")) {
            val j = plan(repo, slot, kind) ?: continue
            val n = LeagueResults.purgeJunk(j, nicks)
            if (n > 0) { repo.dao.putPlan(PlanEntity(slot, kind, j.toString(), now)); Diag.log("Limpeza S$slot ($kind): $n jogo(s) com nome que não é clube (cronômetro/apelido) removido(s)") }
        }
        if (!Clubs.carouselActive(reg, Clubs.expected(f, reg))) return
        val canon = knownClubs(repo, slot, f)
        for (kind in listOf("lres2", "lfix")) {
            val done = f[K.ROUND_DONE]?.value?.filter { it.isDigit() }?.toIntOrNull()
            val r = LeagueResults.purge(plan(repo, slot, kind), canon, if (kind == "lres2") done else null, Clubs.expected(f, reg)?.div(2)) ?: continue   // a jogar (lfix): rodada futura é válida
            repo.dao.putPlan(PlanEntity(slot, kind, r.first.toString(), now))
            Diag.log("Limpeza S$slot ($kind): ${r.second} jogo(s) removido(s) do que já estava gravado (não eram clubes da competição ou repetidos)")
        }
    }

    /** Troca o nome lido pelo nome conhecido; com a lista de clubes completa (≥8), descarta o que não é clube dela (ex.: "Casa", "35/45 PONTOS"). */
    /** apelido do treinador (chave) → nome do clube, só dos que o cadastro conhece. */
    internal fun nickList(reg: List<Clubs.Club>): List<Pair<String, String>> = reg.filter { (it.nick ?: "").length >= 5 }.map { Txt.key(it.nick ?: "") to it.name }

    internal fun clean(g: LeagueResults.Game, canon: List<String>, strict: Boolean = false, nicks: List<Pair<String, String>> = emptyList()): LeagueResults.Game? {
        if (LeagueResults.junkName(g.home) || LeagueResults.junkName(g.away)) return null
        if (canon.size < 8 && !strict) return g
        val h = LeagueResults.knownClub(g.home, canon, nicks)
        val a = LeagueResults.knownClub(g.away, canon, nicks)
        // lista fechada: os dois clubes precisam ser conhecidos; senão basta UM conhecido e o outro com cara de nome (banner "5ANNEsAR" vem sem nenhum conhecido)
        if (strict) { if (h == null || a == null) return null }
        else if ((h == null && a == null) || (h == null && Clubs.junkLike(g.home)) || (a == null && Clubs.junkLike(g.away))) return null
        val hh = h ?: g.home; val aa = a ?: g.away
        return if (hh == aa) null else g.copy(home = hh, away = aa)
    }
    internal fun cleanPair(p: Pair<String, String>, canon: List<String>, strict: Boolean = false, nicks: List<Pair<String, String>> = emptyList()): Pair<String, String>? =
        clean(LeagueResults.Game(p.first, p.second, 0, 0), canon, strict, nicks)?.let { Pair(it.home, it.away) }

    /** Copa: guardada à parte (chave "copa|…", "jornada" = fase 1..5), nunca misturada com as rodadas da liga. */
    private suspend fun cupStore(repo: Repo, slot: Int, f: Map<String, StoredField>, cup: LeagueResults.CupParsed, now: Long) {
        val comp = LeagueResults.compKey(f) ?: return
        val canon = knownClubs(repo, slot, f)
        var root = plan(repo, slot, "lres2"); var added = 0; var kept = 0
        for ((phase, games) in cup.games.groupBy({ it.first }, { it.second })) {
            val rgC = registry(repo, slot, f)
            val ok = games.mapNotNull { clean(it, canon, Clubs.carouselActive(rgC, Clubs.expected(f, rgC)), nickList(rgC)) }; kept += ok.size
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

    /** A lista de Resultados tem a barra azul fixa com "Casa … Fora" no topo; tela de campo/tática/elenco não tem (cartões lado a lado viravam "confrontos"). */
    internal fun hasResultsBar(ocr: OcrResult): Boolean {
        val top = ocr.lines.filter { it.yc < 0.42f }
        val casa = top.any { it.xc < 0.20f && Txt.norm(it.text).trim().let { t -> t == "casa" || (t.length <= 5 && Txt.sim(t, "casa") >= 0.75) } }
        val fora = top.any { it.xc > 0.80f && Txt.norm(it.text).trim().let { t -> t == "fora" || (t.length <= 5 && Txt.sim(t, "fora") >= 0.75) } }
        return casa || fora
    }

    private suspend fun league(repo: Repo, slot: Int, f: Map<String, StoredField>, ocr: OcrResult, now: Long, p: LeagueResults.Parsed?) {
        // Página ROLADA perde a barra "Casa/Fora" (e o cabeçalho): continua sendo Resultados se há cabeçalho de jornada/fase ou a rolagem está viva (mesmo slot, ≤40 s, cabeçalho ≤90 s).
        // Sem barra, sem cabeçalho e sem sessão viva (tela de campo/tática/elenco): nada lido, nada gravado, nenhuma mensagem.
        val bar = hasResultsBar(ocr)
        if (!bar && p?.round == null && p?.stage == null && !session.fresh(slot, now, SeasonGate.peekEdition(repo, slot))) return
        if (p == null) { if (looksLikeResults(ocr)) Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: não consegui ler os confrontos (role devagar)"); return }
        val comp = LeagueResults.compKey(f)
        if (comp == null) { Diag.log("Resultados da liga S$slot: competição desconhecida, nada salvo"); Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: competição do slot não lida"); return }
        // fase da copa: do cabeçalho, ou herdada da mesma rolagem (≤40 s); jornada: idem. Cabeçalho novo troca o contexto (copa nunca herda a jornada anterior e vice-versa)
        var stage = p.stage
        var round: Int? = null
        val eidNow = SeasonGate.peekEdition(repo, slot)
        if (stage != null) { session.slot = slot; session.stage = stage; session.round = -1; session.at = now; session.hdrAt = now; session.eid = eidNow }
        else {
            round = LeagueResults.resolveRound(p, slot, now, session, eidNow)
            if (p.round != null) session.stage = 0
            else if (round == null && session.stage > 0 && session.fresh(slot, now, eidNow)) { stage = session.stage; session.at = now }
        }
        val explicit = p.round != null || p.stage != null   // sem cabeçalho a seção é só herdada: não remove nem move NENHUM placar já confirmado
        val canon = knownClubs(repo, slot, f)
        // copa e jogos a jogar: só clubes conhecidos (os clubes não mudam na temporada); liga: só troca pelo nome conhecido
        val regL = registry(repo, slot, f)
        val exp = Clubs.expected(f, regL)
        val closed = Clubs.carouselActive(regL, exp)   // lista oficial do carrossel completa: Resultados só aceita clube dela (liga também)
        val games00 = if (stage != null || closed || p.round == null) p.games.mapNotNull { clean(it, canon, closed, nickList(regL)) } else p.games.filter { !LeagueResults.junkName(it.home) && !LeagueResults.junkName(it.away) }
        if (games00.size < p.games.size) Diag.log("Resultados S$slot: ${p.games.size - games00.size} jogo(s) descartado(s) (nome que não é clube da competição): " + p.games.filter { g -> games00.none { it.home == g.home || LeagueResults.sameClub(it.home, g.home) } }.joinToString { "${it.home} × ${it.away}" })
        val games0 = games00
        val pend = p.pending.mapNotNull { cleanPair(it, canon, closed, nickList(regL)) }
        if (pend.size < p.pending.size) Diag.log("Resultados S$slot: ${p.pending.size - pend.size} confronto(s) a jogar descartado(s) (não são clubes da competição)")
        // página SEM cabeçalho (rolada): a seção é a do contexto; mas se o que ela mostra já está gravado em OUTRA seção, é dessa (liga x copa nunca se misturam)
        if (p.round == null && p.stage == null && (games0.isNotEmpty() || pend.isNotEmpty())) {
            val loc = LeagueResults.locate(plan(repo, slot, "lres2"), plan(repo, slot, "lfix"), comp, games0, pend)
            if (loc != null) {
                val (cup, n, hits) = loc
                val same = if (cup) stage == n else (stage == null && round == n)
                if (!same) {
                    Diag.log("Resultados S$slot: página sem cabeçalho — $hits confronto(s) já gravado(s) em ${if (cup) "Copa • " + phaseLabel(n) else "Jornada $n"}; usando essa seção")
                    if (cup) { stage = n; round = null } else { stage = null; round = n }
                }
            }
        }
        val key = if (stage != null) "copa|$comp" else comp
        val rr = stage ?: round
        if (rr == null) { Diag.log("Resultados da liga S$slot: ${p.games.size + p.pending.size} jogos sem cabeçalho de jornada/fase (sem continuidade), nada salvo"); Diag.setReadMsg(3, "OTHER_OSM", "⚠ Resultados: sem o cabeçalho da jornada — role do topo"); return }
        // LIMPEZA E REPARO só com a seção PROVADA por cabeçalho (auditoria 544–566): página rolada/ambígua nunca altera o que já está gravado
        if (explicit) {
            runCatching { cleanStored(repo, slot, f, now) }
            // repara o que já estava gravado (rodada com jogo a jogar não tem placar; liga x copa com o mesmo confronto e placar)
            run {
                val lr = plan(repo, slot, "lres2"); val lx = plan(repo, slot, "lfix")
                val rem = LeagueResults.reconcile(lr, lx, comp, exp)
                if (rem > 0) {
                    repo.dao.putPlan(PlanEntity(slot, "lres2", lr.toString(), now)); repo.dao.putPlan(PlanEntity(slot, "lfix", lx.toString(), now))
                    Diag.log("Resultados S$slot: $rem jogo(s) gravado(s) na rodada/fase errada removido(s) (regra: todos os jogos de uma rodada começam juntos; liga x copa)")
                }
            }
        }
        var added = 0
        // regra do futebol: um clube joga UMA vez por rodada/fase e a rodada comporta clubes/2 jogos (fase da copa: 8/4/2/1); jogo que quebra isso (clube repetido com outro adversário, rodada cheia) é descartado com o motivo
        val capNow = if (stage != null) LeagueResults.cupCap(stage, exp) else exp?.div(2)
        // a tela atual manda: o que estava guardado nesta rodada/fase e bate com outro adversário é de outra edição ou leitura errada (sai)
        // TUDO em memória primeiro e UMA transação no fim: a observação do OCR não é o registro oficial — o que a leitura nova aceita é que pode mover/trocar o já guardado
        val rootNow = plan(repo, slot, "lres2")
        val dropped = if (explicit) LeagueResults.dropClashes(rootNow, key, rr, games0) else 0
        if (dropped > 0) Diag.log("Resultados S$slot ${if (stage != null) "Copa • " + phaseLabel(stage) else "Jornada $rr"}: $dropped jogo(s) de baixa confiança removido(s) (a tela atual mostra outro confronto para o mesmo clube)")
        val kept = LeagueResults.fitRound(LeagueResults.games(rootNow, key).filter { it.round == rr }, games0, capNow)
        if (kept.size < games0.size) Diag.log("Resultados S$slot ${if (stage != null) "Copa • " + phaseLabel(stage) else "Jornada $rr"}: ${games0.size - kept.size} jogo(s) descartado(s) (clube repetido na mesma rodada/fase ou rodada já cheia; nada foi movido): " + games0.filter { g -> kept.none { it === g } }.joinToString { "${it.home} × ${it.away}" })
        val games = kept
        // o jogo não se repete: SÓ o que a leitura atual ACEITOU tira o mesmo confronto de outra jornada, e só se o guardado lá tem pouca evidência (<3 leituras); rejeitado/ambíguo não mexe em nada
        if (explicit && stage == null && games.isNotEmpty()) {
            val ev = LeagueResults.evictElsewhere(rootNow, key, rr, games.map { Pair(it.home, it.away) }, maxN = 2)
            if (ev > 0) Diag.log("Resultados S$slot Jornada $rr: $ev jogo(s) de baixa evidência em outra jornada movido(s) para a $rr (aceito nesta leitura)")
        }
        val fixNow = plan(repo, slot, "lfix")
        val evP = if (explicit) LeagueResults.evictElsewhere(fixNow, key, rr, (games.map { Pair(it.home, it.away) } + pend), maxN = 1) else 0   // jogo a jogar lido 2+ vezes na rodada dele não sai por uma leitura só (OCR da J7 não desloca a J9)
        if (evP > 0) Diag.log("Resultados S$slot: $evP confronto(s) a jogar de outra rodada movido(s)")
        var lresOut: JSONObject? = rootNow
        if (games.isNotEmpty()) {
            val (j, n) = LeagueResults.store(rootNow, key, rr, games, if (stage != null || closed) canon else League.table(plan(repo, slot, "league"), "st").map { it.club }, now)
            lresOut = j; added = n
        }
        var lfixOut: JSONObject? = fixNow
        if (pend.isNotEmpty()) {
            if (explicit) LeagueResults.dropClashes(fixNow, key, rr, pend.map { LeagueResults.Game(it.first, it.second, 0, 0) })
            lfixOut = LeagueResults.storePending(fixNow, key, rr, pend, now)
        }
        repo.tx {
            lresOut?.let { repo.dao.putPlan(PlanEntity(slot, "lres2", it.toString(), now)) }
            lfixOut?.let { repo.dao.putPlan(PlanEntity(slot, "lfix", it.toString(), now)) }
        }
        val label = if (stage != null) "Copa • " + phaseLabel(stage) else "Jornada $rr"
        Diag.log("Resultados S$slot $label: ${p.games.size} jogos lidos (${games.size} válidos), $added novos, ${p.pending.size} a jogar (${pend.size} válidos)")
        if (games.isEmpty() && pend.isEmpty()) Diag.setReadMsg(3, "OTHER_OSM", "⚠ $label: nada válido lido (role a lista)")
        else {
            // progresso ACUMULADO da rodada (o OSM mostra uns 5 por tela): jogados guardados + a jogar, contra o que a rodada comporta; diz EXATAMENTE quais clubes ainda faltam
            val lres = plan(repo, slot, "lres2")
            val have = LeagueResults.games(lres, key).filter { it.round == rr }
            val playedClubs = HashSet<String>().also { ps -> have.forEach { ps.add(Txt.key(it.home)); ps.add(Txt.key(it.away)) } }
            // um clube joga UMA vez por rodada: confronto a jogar com clube que já tem jogo lido na rodada é leitura velha, não conta
            val pendAll = LeagueResults.pending(plan(repo, slot, "lfix"), key, rr, have).filter { (h, a) -> Txt.key(h) !in playedClubs && Txt.key(a) !in playedClubs }
            // cada clube joga UMA vez por rodada: o confronto com grafia/adversário diferente do mesmo clube não conta de novo (a leitura desta tela vem primeiro)
            val cnt = ArrayList<Pair<String, String>>()
            fun clash(x: String, y: String) = Clubs.same(x, y) || Txt.key(x) == Txt.key(y)
            val thisScreen = pend.filter { pr -> pendAll.any { clash(it.first, pr.first) && clash(it.second, pr.second) } }
            for ((h, a) in have.map { Pair(it.home, it.away) } + thisScreen + pendAll) {
                if (cnt.none { c -> clash(c.first, h) || clash(c.first, a) || clash(c.second, h) || clash(c.second, a) }) cnt.add(Pair(h, a))
            }
            val total = cnt.size
            if (cnt.size < have.size + pendAll.size) Diag.log("Resultados S$slot $label: ${have.size + pendAll.size - cnt.size} confronto(s) repetido(s) (mesmo clube duas vezes na rodada) não contado(s): " + cnt.joinToString { "${it.first} × ${it.second}" })
            // total de rodadas do Hub nem sempre dá o nº de clubes (S2: 26 rodadas, 11 clubes; sobra um clube por rodada): com a Classificação completa (posições 1..N seguidas), N/2 jogos por rodada
            val tblRanks = League.table(plan(repo, slot, "league"), "st").mapNotNull { it.rank }.sorted()
            val tblN = tblRanks.size.takeIf { it >= 8 && tblRanks == (1..it).toList() }
            val expected = if (stage != null) LeagueResults.cupCap(stage, exp) else (exp?.div(2) ?: tblN?.div(2))
            val seen = HashSet<String>().also { sset -> cnt.forEach { sset.add(Txt.key(it.first)); sset.add(Txt.key(it.second)) } }
            val missingClubs = if (stage == null && expected != null) canon.filter { c -> seen.none { Clubs.same(it, c) || Txt.key(c) == it } } else emptyList()
            // tamanho desconhecido (ex.: fase preliminar da copa): a lista "parou" quando o total não cresce em 3 leituras seguidas com ≥2 s entre a 1ª e a última
            val sk = "$slot|$key|$rr"
            val st = grow.getOrPut(sk) { Grow(total, now, now, 1) }
            if (st.total != total) { st.total = total; st.since = now; st.last = now; st.n = 1 } else if (now - st.last >= 400L) { st.last = now; st.n++ }
            val stopped = expected == null && total >= 1 && st.n >= 3 && now - st.since >= 2_000L
            val done = (expected != null && total >= expected) || stopped
            val msg = when {
                stopped -> "✓ $label: $total jogos lidos (a lista não cresceu mais)"
                expected == null -> "● $label: $total jogos lidos — role até o fim da lista • ou toque ✅ Terminei"
                done -> "✓ $label completa ($total de $expected jogos)"
                missingClubs.isNotEmpty() -> "● $label: $total de $expected jogos — role mais: faltam ${missingClubs.take(4).joinToString(", ")}${if (missingClubs.size > 4) " e mais ${missingClubs.size - 4}" else ""}"
                else -> "● $label: $total de $expected jogos — role mais para ver o resto • ou toque ✅ Terminei"
            }
            Diag.setReadMsg(if (done) 2 else 1, "OTHER_OSM", msg)
        }
        if (added > 0 || pend.isNotEmpty()) UiBus.bump()
    }

    internal fun phaseLabel(n: Int) = when (n) { 1 -> "Fase preliminar"; 2 -> "Oitavos de final"; 3 -> "Quartos de final"; 4 -> "Meias finais"; else -> "Final" }

    private suspend fun battle(repo: Repo, slot: Int, p: Battle.Parsed, now: Long) {
        val my = repo.setting(Battle.SETTING, Battle.DEFAULT_TEAM).ifBlank { Battle.DEFAULT_TEAM }
        val eidNow = SeasonGate.peekEdition(repo, slot)
        val round = p.round ?: session.takeIf { it.round > 0 && it.fresh(slot, now, eidNow) }?.round
        if (p.round != null) { session.slot = slot; session.round = p.round; session.at = now; session.hdrAt = now; session.eid = eidNow }
        val j = Battle.store(plan(repo, slot, "battle"), p, round, my, now)
        repo.dao.putPlan(PlanEntity(slot, "battle", j.toString(), now))
        Diag.log("Batalha S$slot${round?.let { " J$it" } ?: ""}: ${p.left} ${p.aggL}×${p.aggR} ${p.right}, ${p.rows.size} linhas")
        UiBus.bump()
    }
}

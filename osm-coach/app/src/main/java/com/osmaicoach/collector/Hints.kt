package com.osmaicoach.collector

import android.content.Context
import org.json.JSONObject

/**
 * Dicas do Diretor por slot (mesma conta para a aba Diretor e para a bolha por cima do jogo) e o recorte do que
 * importa na tela do OSM aberta agora: Treinamento → treinos; Transferências → vender/comprar; Estádio → obra;
 * Pré-jogo/Tática → a tática a montar.
 */
object Hints {
    /** [action] = coisa por fazer (conta no número vermelho da bolha); o resto é só informação. */
    data class Hint(val icon: String, val title: String, val detail: String, val action: Boolean = false)

    /** Dicas que são "ainda não fiz": treinador parado, faltam jogadores, preparação, patrocínio vencido. Sugestão de melhoria não conta. */
    private val ACTION_ICONS = setOf("🏋", "🚨", "📝", "🤝", "🔄", "🏗", "🏟", "⏰", "⚖", "🩹", "🧩", "💼")

    /** Grupos da bolha, na ordem em que aparecem. */
    val GROUPS = listOf("⚔ Tática", "🏋 Treinamento", "👥 Jogadores", "🏢 Administração", "📌 Outros")

    /** Em que grupo a dica fica (pelo ícone e por palavras do título). */
    fun groupOf(h: Hint): String {
        val t = Txt.norm(h.title)
        return when {
            h.icon in setOf("⚡", "⚠", "📋", "🔎", "🟨") || "tatica" in t || "rival" in t -> GROUPS[0]
            h.icon == "🏋" || "treino" in t || "treinador" in t -> GROUPS[1]
            h.icon in setOf("📷", "🚑", "🩹", "🌍", "➕", "💰", "🧩") && h.icon != "➕" -> GROUPS[2]
            h.icon == "➕" && ("elenco" in t) -> GROUPS[2]
            "jogador" in t || "elenco" in t || "plantel" in t || "onze" in t -> GROUPS[2]
            h.icon in setOf("🏗", "🏟", "🤝", "💼", "⚖", "🎉", "📅", "🏁", "⏰") || "medico" in t || "advogado" in t || "estadio" in t || "patroc" in t || "olheiro" in t || "missao" in t || "missoes" in t -> GROUPS[3]
            else -> GROUPS[4]
        }
    }

    fun asHint(t: Playbook.Tip): Hint = Hint(t.icon, t.title, t.why, t.icon in ACTION_ICONS && !(t.icon == "🤝" && t.priority < 88))

    suspend fun valueRates(repo: Repo): Map<String, Pair<Double, Int>> = runCatching {
        val ages = HashMap<String, Int?>()
        val hists = (1..4).mapNotNull { sl ->
            repo.playersOf(sl).forEach { ages[it.nameKey] = it.age }
            repo.dao.plan(sl, "phist")?.json?.let { JSONObject(it) }
        }
        TrainValue.rates(hists, ages)
    }.getOrDefault(emptyMap())

    suspend fun trainRates(repo: Repo): Map<String, Pair<Double, Int>> = runCatching {
        val ages = HashMap<String, Int?>()
        val hists = (1..4).mapNotNull { sl ->
            repo.playersOf(sl).forEach { ages[it.nameKey] = it.age }
            repo.dao.plan(sl, "phist")?.json?.let { JSONObject(it) }
        }
        TrainLearn.rates(hists, ages)
    }.getOrDefault(emptyMap())

    private fun kv(f: Map<String, StoredField>, k: String): String? = f[k]?.value?.takeIf { FieldMerge.known(it) }

    /** Slot livre no OSM (sem liga nem batalha): treinadores, mercado e dicas do clube antigo não valem mais. */
    fun slotFree(f: Map<String, StoredField>): Boolean = f[K.SLOT_STATE]?.value in setOf("vazio", "procurando", "preepoca")

    /** Telas desatualizadas deste slot (com as regras do Fresh). */
    /** A competição deste slot terminou (todas as rodadas jogadas ou tela de fim de época lida): não há mais nada a pedir. */
    suspend fun competitionOver(repo: Repo, slot: Int, f: Map<String, StoredField> = emptyMap(), now: Long = System.currentTimeMillis()): Boolean {
        val fields = f.ifEmpty { repo.fieldMap(slot) }
        if (Fixtures.seasonEnded(fields, repo.dao.matchesOf(slot), now)) return true
        // marcador legado: só manda sem prova de jogo futuro da mesma edição e se for desta edição (SeasonGate)
        val season = repo.dao.plan(slot, "season")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        return SeasonGate.legacyOverValid(season, SeasonGate.peekEdition(repo, slot), fields, repo.dao.matchesOf(slot), now)
    }

    suspend fun needsFor(repo: Repo, slot: Int, matchAt: Long?, active: Boolean, now: Long = System.currentTimeMillis()): List<Fresh.Need> {
        if (competitionOver(repo, slot, now = now)) return emptyList()
        val sp = Sponsors.fromJson(repo.dao.plan(slot, "sponsor")?.json)?.first.orEmpty()
        val lastMatch = runCatching {
            repo.dao.matchesOf(slot).filter { it.scoreMine != null || it.result != null }.mapNotNull { Fixtures.kickoff(it) }.filter { it <= now }.maxOrNull()
        }.getOrNull()
        val (inj, susp) = repo.outByDoctorOrLawyer(slot)
        val noAppealK = repo.noAppealKeys(slot)
        val reds = repo.redsOf(slot).count { r -> r !in noAppealK }
        val noAppeal = repo.dao.plan(slot, "noappeal")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.let { it.optInt("round", -2) == (repo.fieldMap(slot)[K.ROUND]?.value?.toIntOrNull() ?: -1) } == true
        return Fresh.needs(Fresh.In(slot, repo.seenMap(slot), repo.timers(slot), matchAt, sp.any { it.games <= 1 }, now, active, lastMatch, reds, inj.size, noAppeal,
            repo.fieldMap(slot)[K.PREP_LEVEL]?.takeIf { now - it.updatedAt <= 6L * 3_600_000L }?.value,
            FormRead.lag(repo.dao.matchesOf(slot), repo.fieldMap(slot)[K.ROUND_DONE]?.value?.toIntOrNull())))
    }

    suspend fun slotTips(
        repo: Repo, slot: Int, xi0: Set<String>?, matchAt: Long?, title: String, rates: Map<String, Pair<Double, Int>>,
        spendBc: Boolean = false
    ): List<Playbook.Tip> = runCatching {
        val now = System.currentTimeMillis()
        val f = repo.fieldMap(slot)
        if (competitionOver(repo, slot, f, now) || slotFree(f)) return@runCatching emptyList<Playbook.Tip>()
        val xi = xi0 ?: runCatching {
            TacticEngine.recommend(Director.tacticInput(repo, slot))?.rows?.flatten()?.mapNotNull { it?.nameKey }?.toSet()
        }.getOrNull() ?: emptySet()
        val used = Regex("^(\\d)\\s*/\\s*(\\d)$").find(f[K.SELLING]?.value?.trim() ?: "")?.groupValues?.get(1)?.toIntOrNull()
            ?: repo.playersOf(slot).count { it.owner == "MY" && it.forSale == true }.takeIf { it > 0 }
        val timers = repo.timers(slot)
        val work = Work.of(slot, title, repo.dao.plan(slot, "trainscreen")?.json?.let { JSONObject(it) }, timers, f)
        val allEv = OsmEvents.parse(repo.dao.plan(0, "events")?.json)
        val active = OsmEvents.active(allEv, now)
        val events = active.map { it.kind }.toSet()
        val upcoming = OsmEvents.upcoming(allEv, now, 3)
        val sponsor = Sponsors.fromJson(repo.dao.plan(slot, "sponsor")?.json)
        val nations = repo.dao.plan(slot, "nations")?.json?.let { j -> JSONObject(j).let { o -> o.keys().asSequence().associateWith { o.optString(it) } } } ?: emptyMap()
        val prep = repo.dao.plan(slot, "prep")?.json?.let { j -> JSONObject(j).let { o -> o.keys().asSequence().associateWith { k -> o.optJSONObject(k)?.optBoolean("done") ?: false } } } ?: emptyMap()
        val prepAt = repo.dao.plan(slot, "prep")?.json?.let { j -> JSONObject(j).let { o -> o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.optLong("at") }.maxOrNull() } }
        val (inj, susp) = repo.outByDoctorOrLawyer(slot)
        val noAppeal = repo.dao.plan(slot, "noappeal")?.json?.let { j -> runCatching { JSONObject(j).optInt("round", -2) }.getOrDefault(-2) }
            ?.let { r -> r != -2 && r == (f[K.ROUND]?.value?.toIntOrNull() ?: -1) } ?: false
        val yellow = repo.dao.plan(slot, "cards")?.json?.let { j -> JSONObject(j).let { o -> o.keys().asSequence().filter { o.optBoolean(it) }.toSet() } } ?: emptySet()
        val spec = repo.dao.plan(slot, "spec")?.json?.let { j -> JSONObject(j).let { o -> Screens.SPEC_ROLES.filter { o.has(it) }.associateWith { o.optString(it) } } } ?: emptyMap()
        val state = f[K.SLOT_STATE]?.value
        val matchTime = matchAt ?: f[K.MATCH_AT]?.value?.toLongOrNull()
        val needs = needsFor(repo, slot, matchTime, (state == null || state == "ativo") && kv(f, K.TEAM) != null, now)
        val base = Playbook.tips(
            Playbook.Input(
                events = events, activeEvents = active, upcomingEvents = upcoming,
                prep = prep, prepAt = prepAt,
                stadiumStatus = f[K.MY_STAD_STATUS]?.value.orEmpty().split(" • ").mapNotNull { p -> val k = p.indexOf(": "); if (k <= 0) null else Pair(p.substring(0, k), p.substring(k + 2)) }.toMap(), injured = inj, suspended = susp, yellow = yellow, spec = spec, needs = needs, spendBc = spendBc,
                ceiling = repo.dao.plan(slot, "ceiling")?.json?.let { JSONObject(it).optDouble("r", Playbook.MAX_PRICE) } ?: Playbook.MAX_PRICE,
                paid = SellPrices.learnedRatio(Ledger.parse(repo.dao.plan(slot, "ledger")?.json), repo.dao.plan(slot, "phist")?.json?.let { JSONObject(it) } ?: JSONObject()),
                trainRates = rates, valueRates = valueRates(repo),
                sponsorDeals = sponsor?.first.orEmpty(),
                sponsorReadAt = sponsor?.second,
                nations = nations,
                players = repo.playersOf(slot), xi = xi, cashM = Money.parse(f[K.CASH]?.value), listedUsed = used,
                capLevel = f[K.MY_STAD_CAP]?.value?.toIntOrNull(), pitchLevel = f[K.MY_STAD_PITCH]?.value?.toIntOrNull(),
                trainLevel = f[K.MY_STAD_TRAIN]?.value?.toIntOrNull(),
                stadiumBuilding = timers.any { it.key.startsWith("stad_") && it.at > now },
                lawyerBusy = timers.any { it.lawyer && it.at > now },
                noAppeal = noAppeal, noAppealKeys = repo.noAppealKeys(slot),
                doctorBusy = timers.any { it.doctor && it.at > now },
                listings = repo.dao.listingsOf(slot).let { l -> SlotRules.load(repo, slot)?.maxBuy?.let { cap -> l.filter { (it.strength ?: 0) <= cap } } ?: l },
                rules = SlotRules.load(repo, slot),
                round = kv(f, K.ROUND)?.toIntOrNull(), roundTotal = kv(f, K.ROUND_TOTAL)?.toIntOrNull(),
                seats = work.seats, matchAt = matchAt ?: f[K.MATCH_AT]?.value?.toLongOrNull(), now = now
            )
        )
        val rules = SlotRules.load(repo, slot)
        val ruleTips = rules?.let { r ->
            val lastRead = f.values.maxOfOrNull { it.updatedAt }
            SlotRules.tips(r, repo.playersOf(slot), xi, kv(f, K.ROUND)?.toIntOrNull(), kv(f, K.ROUND_TOTAL)?.toIntOrNull(), lastRead, now, SlotRules.gather(repo, slot, r, f, now))
        }.orEmpty()
        val late2 = kv(f, K.ROUND)?.toIntOrNull()?.let { r -> kv(f, K.ROUND_TOTAL)?.toIntOrNull()?.let { t -> r > t / 2 } } == true
        // 2º turno sem transferências: some com as dicas de vender/listar (a liga proíbe)
        val baseOk = if (rules?.noTransferSecondHalf == true && late2) base.filter { it.icon !in setOf("💰", "🔁", "📉") } else base
        // a regra de rebaixamento UZM é da liga "Brasileirão Uzm": nunca em outro slot só porque a tabela dele tem o selo
        val relTip = runCatching {
            if (!Relegation.appliesTo(f[K.COMPETITION]?.value)) return@runCatching emptyList<Playbook.Tip>()
            Relegation.analyze(League.table(repo.dao.plan(slot, "league")?.json?.let { JSONObject(it) }, "st"), f[K.TEAM]?.value, kv(f, K.ROUND_TOTAL)?.toIntOrNull())?.let { listOf(Relegation.tip(it)) }
        }.getOrNull().orEmpty()
        val finalTip = runCatching { FinalCheck.state(repo, slot, now)?.let { listOf(FinalCheck.hint(it)) } }.getOrNull().orEmpty()
        val resaleTip = runCatching { Resale.tips(repo, slot, f, events, used, now) }.getOrNull().orEmpty()
        baseOk + finalTip + resaleTip + ruleTips + relTip + todoTips(repo.dao.plan(slot, "todolist")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }, now, repo.dao.plan(slot, "tacmounted")?.at ?: 0L, repo.dao.plan(slot, "sponsor")?.at ?: 0L, repo.dao.plan(slot, "lineup")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optBoolean("full") }?.optLong("at") ?: 0L) + leagueTips(repo.dao.plan(slot, "league")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }, f, repo.playersOf(slot).count { it.owner == "MY" }, now)
    }.getOrDefault(emptyList())

    /** O que a aba "Lista de Afazeres" do OSM pediu na última leitura (vale 24 h): 11 inicial incompleto e patrocinador à espera. */
    fun todoTips(j: JSONObject?, now: Long, tacticAt: Long = 0L, sponsorAt: Long = 0L, lineupFullAt: Long = 0L): List<Playbook.Tip> {
        if (j == null || now - j.optLong("at", 0L) > 24L * 3600000L) return emptyList()
        val listAt = j.optLong("at", 0L)
        val keys = j.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val out = ArrayList<Playbook.Tip>()
        // lista lida ANTES de você ter passado pela tela de Tática / Patrocinadores: o item pode já ter sido resolvido
        if ("onze" in keys && tacticAt <= listAt && lineupFullAt <= listAt) out.add(Playbook.Tip("🧩", "Onze inicial incompleto: escolha o 11", "O OSM avisa que faltam jogadores no 11 (lesão, venda ou suspensão). Menu ☰ → Equipa inicial: time sem 11 em campo joga enfraquecido.", 96, 4))
        if ("patroc" in keys && sponsorAt <= listAt) out.add(Playbook.Tip("💼", "Patrocinador à espera: escolha um acordo", "Menu ☰ → Estádio → Bancada: contrato novo rende por jogo em casa (ex.: +97K) e não gasta Boss Coins.", 70, 0))
        return out
    }

    /** Seu elenco contra o da liga (tabela "Valor do plantel") e o convite para ler as tabelas quando faltam. Só informação: não conta na bolha. */
    fun leagueTips(lj: JSONObject?, f: Map<String, StoredField>, mySize: Int, now: Long): List<Playbook.Tip> {
        val done = kv(f, K.ROUND_DONE)?.toIntOrNull() ?: 0
        val stAt = lj?.optLong("stAt", 0L) ?: 0L
        val vaAt = lj?.optLong("vaAt", 0L) ?: 0L
        val stale = 7L * 24 * 3600000L
        val out = ArrayList<Playbook.Tip>()
        if (done >= 6 && (now - stAt > stale || now - vaAt > stale)) {
            out.add(
                Playbook.Tip(
                    "📊", "Leia a tabela da liga: Classificação e Valor do plantel",
                    "Menu ☰ → Classificação, abas Classificação e Valor do plantel (role até o fim). O app compara o seu elenco com os rivais e ajusta a tática pelos gols que cada time marca e sofre.", 35, 0
                )
            )
        }
        val vals = League.table(lj, "va")
        val me = League.find(vals, kv(f, K.TEAM) ?: kv(f, K.HUB_TITLE))
        val c = League.squad(vals, me) ?: return out
        out.add(Playbook.Tip("🏆", "Valor do elenco: ${c.rank}º de ${c.of} na liga", "Seu elenco vale ${"%.0f".format(c.value)}M" + (c.topValue?.let { "; o líder tem ${"%.0f".format(it)}M" } ?: "") + ".", 25, 0))
        val mp = c.medianPlayers
        val myPlayers = c.players ?: mySize
        if (mp != null && myPlayers < mp - 1.5) {
            out.add(
                Playbook.Tip(
                    "👥", "Seu elenco é menor que o da liga ($myPlayers × mediana ${"%.0f".format(mp)})",
                    "Elenco curto fica sem reposição em lesão e suspensão e sobe menos de valor. Contrate reservas jovens e baratas até perto de ${"%.0f".format(mp)} (sem gastar Boss Coins: só com caixa e mercado).", 62, 2
                )
            )
        }
        val ma = c.medianAvg
        val myAvg = c.avg
        if (ma != null && myAvg != null && myAvg < ma * 0.85) {
            out.add(
                Playbook.Tip(
                    "📈", "Valor médio por jogador abaixo da liga (${"%.1f".format(myAvg).replace('.', ',')}M × mediana ${"%.1f".format(ma).replace('.', ',')}M)",
                    "O valor sobe com treino e com jogador jovem de alto potencial. Mantenha os 5 treinadores sempre ocupados e venda cedo quem só sobra no elenco.", 58, 6
                )
            )
        }
        return out
    }

    private val BY_SCREEN = mapOf(
        ScreenType.TRAINING to setOf("🏋", "🗓", "⏰"),
        ScreenType.MARKET to setOf("💰", "🔎", "➕", "➖", "🔁", "📉", "🚨"),
        ScreenType.STADIUM to setOf("🏟"),
        ScreenType.SQUAD to setOf("➕", "➖", "🚨", "🌍", "💰", "🟨", "🚑")
    )

    fun screenLabel(t: ScreenType): String = when (t) {
        ScreenType.TRAINING -> "Treinamento"
        ScreenType.MARKET -> "Transferências"
        ScreenType.STADIUM -> "Estádio"
        ScreenType.SQUAD -> "Plantel"
        ScreenType.PREGAME -> "Pré-jogo"
        ScreenType.TACTIC -> "Tática"
        ScreenType.REPORT -> "Análise do rival"
        ScreenType.PREP -> "Preparação"
        ScreenType.DOCTOR -> "Médico"
        ScreenType.LAWYER -> "Advogado"
        ScreenType.SPECIALISTS -> "Especialistas"
        ScreenType.SPONSORS -> "Patrocinadores"
        ScreenType.SCOUT -> "Olheiro"
        ScreenType.DEALS -> "Negociações"
        ScreenType.STATS -> "Estatísticas"
        ScreenType.MISSIONS -> "Missões"
        ScreenType.HUB -> "Central"
        else -> "OSM"
    }

    /** O que fazer na tela aberta agora (sem os que o usuário já marcou como feitos). */
    suspend fun forScreen(ctx: Context, slot: Int, type: ScreenType): List<Hint> {
        if (slot <= 0) return emptyList()
        val repo = Repo(ctx)
        val f = repo.fieldMap(slot)
        val title = kv(f, K.TEAM) ?: kv(f, K.HUB_TITLE) ?: "Slot $slot"
        val spend = Settings.get(ctx, "spend_bc", "0") == "1"
        if (slotFree(f)) return listOf(Hint("➕", if (f[K.SLOT_STATE]?.value == "vazio") "Slot livre" else "Aguardando começar", when (f[K.SLOT_STATE]?.value) {
            "procurando" -> "Batalha recrutando membros / procurando adversário: nada a fazer até começar."
            "preepoca" -> "Competição em pré-época: o app volta a sugerir quando a 1ª jornada chegar."
            else -> "Sem liga ou batalha neste slot: nada a fazer até começar outra."
        }, false))
        // fim da liga/batalha: a tela de fim de época basta; nada mais a pedir até começar outra competição
        if (competitionOver(repo, slot, f)) return listOf(Hint("🏁", "Competição encerrada", "Nada a fazer neste slot até a nova liga ou batalha começar.", false))
        val tips = slotTips(repo, slot, null, null, title, trainRates(repo), spend)
        val now = System.currentTimeMillis()
        val st0 = f[K.SLOT_STATE]?.value
        val activeSlot = (st0 == null || st0 == "ativo") && kv(f, K.TEAM) != null
        // O número vermelho da bolha = só o que está NEGATIVO neste slot (independe da tela aberta): tela ainda não lida,
        // treinador parado, jogadores faltando, preparação por fazer, contrato vencido, tática do jogo por gerar.
        val pend = ArrayList<Hint>()
        runCatching { needsFor(repo, slot, null, activeSlot) }.getOrDefault(emptyList()).filter { it.type != type && it.urgency >= 1 }.forEach { n ->
            pend.add(Hint("🔄", "Atualize: " + (Fresh.NAME[n.type] ?: n.type.name), n.reason.substringBefore(":").replaceFirstChar { it.uppercase() } + " • " + (Fresh.PATH[n.type]?.substringBefore(" (") ?: ""), true))
        }
        tips.filter { it.icon != "🔄" }.map { asHint(it) }.filter { it.action }
            .filter { !(type == ScreenType.PREP && (it.icon == "📝" || it.icon == "🗒")) }.forEach { pend.add(it) }
        // fotos: quem ainda não tem foto nem recorte e o OSM tem foto -> abrir o cartão grande no Plantel (conta como pendência)
        if (activeSlot) {
            val open = runCatching { PhotoWeb.openList(ctx, slot) }.getOrDefault(emptyList())
            if (open.isNotEmpty()) pend.add(Hint("📷", "Abra o cartão de: " + open.take(5).joinToString(", ") + if (open.size > 5) " +${open.size - 5}" else "", "No OSM: Plantel → toque no jogador. A foto grande é salva sozinha e eu aviso aqui.", true))
        }
        val tp = repo.dao.plan(slot, "tactic")
        val tj = tp?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val tacticOk = tp != null && tj != null && Director.tacticValid(tj, tp.at, f, now)
        val matchAt = f[K.MATCH_AT]?.value?.toLongOrNull()
        val gameSoon = matchAt != null && matchAt > now && matchAt - now <= Director.TACTIC_WINDOW_MS
        val ch = rivalChangesOf(repo, slot)
        // a mesma regra do cartão do slot: sem as leituras do rival (3 h) a tática não vale, nem gera; o texto diz o que falta
        val gaps = if (activeSlot && gameSoon) Director.tacticGaps(f, now) else emptyList()
        if (gaps.isNotEmpty()) pend.add(Hint("🔎", "Leia o rival antes da tática", Director.checklist(f, now) + " → " + gaps.first().second, true))
        else if (activeSlot && tacticOk.not() && gameSoon) pend.add(Hint("⚡", "Gere a tática deste jogo no app", "Toque em 📱 App → Slots → Tática → Gerar.", true))
        // leituras que faltam fora da tática: resultado do último jogo e série do rival desatualizada (diz QUAIS rodadas ler)
        if (activeSlot) runCatching {
            val all = repo.dao.matchesOf(slot)
            val due = Fixtures.resultDue(all, repo.scoredRounds(slot), now, f[K.ROUND]?.value?.toIntOrNull(), null)
            if (due != null) pend.add(Hint("📊", "Leia o resultado do último jogo", "OSM → Resultados/Relatório do jogo (rodada ${due.round ?: "?"}): o app aprende com o placar.", true))
            val rf = slotForms(repo, slot, f, all, now).rival
            if (rf != null && rf.stale) pend.add(Hint("📊", "Leia os Resultados da liga", rf.note, true))
            // Classificação desatualizada (jogou depois da leitura) e próxima rodada ainda não lida: a aba Classificação precisa dos dois
            val (sv, nr) = loadNextRound(repo, slot, all)
            if (sv != null && sv.stale) pend.add(Hint("🏆", "Leia a Classificação", "Você jogou depois da última leitura: OSM → Classificação e role a tabela inteira.", true))
            if (nr != null && nr.missing && sv != null && !sv.stale) pend.add(Hint("🗓", "Leia a rodada ${nr.round ?: ""} em Resultados", (nr.note?.let { "$it " } ?: "") + "OSM → Resultados → bolinha ${nr.round ?: ""} (liga ou copa): o app calcula o que pode acontecer.", true))
        }
        if (activeSlot && ch.isNotEmpty()) pend.add(Hint("⚠", "O rival mudou: gere a tática de novo", RivalWatch.headline(ch), true))

        // tática gerada: montar no OSM é pendência até a tela de tática do jogo confirmar que está igual
        val doneJ = repo.dao.plan(slot, "tacticdone")?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val done = doneJ?.optLong("at")
        val doneSame = tj != null && doneJ?.optString("sig").orEmpty().let { it.isNotBlank() && it == Director.mountSig(tj) }
        if (activeSlot && tacticOk && tj != null && tp != null && done != tp.at && !doneSame) {
            val diff = mountDiffs(repo, slot, tp, tj, repo.fieldMap(slot))
            pend.add(Hint("📋", "Monte: ${tj.optString("formation")} • ${tj.optString("playStyle")}", Director.tacticSummary(tj) + if (diff.isNotEmpty()) "\nLi a Tática do OSM e está diferente: " + diff.joinToString(" • ") else "", true))
        }
        // O cartão mostra SÓ o que falta fazer (o que já foi feito não aparece nem conta). Na tela de preparação, cada item.
        val items = ArrayList<Hint>()
        if (type == ScreenType.PREP) {
            Screens.PREP_DEFS.filter { d -> (!d.costsBc || spend) && repo.dao.plan(slot, "prep")?.json?.let { JSONObject(it).optJSONObject(d.key)?.optBoolean("done") } == false }
                .take(5).forEach { items.add(Hint("📝", it.title, it.why.replaceFirstChar { c -> c.uppercase() }, true)) }
        }
        // sugestão opcional da tela de Transferências (não conta no número)
        val opt = if (type == ScreenType.MARKET) tips.filter { it.icon == "💰" }.map { asHint(it) } else emptyList()
        val out = pend + items.filter { h -> pend.none { it.title == h.title } } + opt
        return out.filter { !dismissed(ctx, it.title) }
    }

    /** Diferenças entre a tática lida no OSM DEPOIS de gerada e a gerada (vazio = não li depois ou confere). Mostra ao usuário POR QUE a pendência continua. */
    suspend fun mountDiffs(repo: Repo, slot: Int, tp: PlanEntity, tj: JSONObject, f: Map<String, StoredField>): List<String> {
        val m = repo.dao.plan(slot, "tacmounted")?.json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyList()
        if (m.optLong("at") <= tp.at) return emptyList()
        return runCatching { Parsers.tacticDiff(m, tj, f[K.REFEREE]?.value) }.getOrDefault(emptyList())
    }

    private fun dismissKey(t: String) = "hint_x_" + t.hashCode()

    /** "Já fiz": some por 24 h (se a situação mudar, o título muda e a dica volta). */
    fun dismiss(ctx: Context, title: String) = Settings.put(ctx, dismissKey(title), (System.currentTimeMillis() + 24L * 3600000L).toString())

    private fun dismissed(ctx: Context, title: String): Boolean =
        (Settings.get(ctx, dismissKey(title), "0").toLongOrNull() ?: 0L) > System.currentTimeMillis()
}

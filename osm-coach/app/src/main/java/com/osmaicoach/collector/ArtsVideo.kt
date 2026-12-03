package com.osmaicoach.collector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Prompt de VÍDEO (Google Flow) de até 15 s, montado a partir dos MESMOS dados lidos que alimentam os prompts de imagem (`ArtsGpt`), sem mexer neles.
 * Regras (só do vídeo): sem foto/rosto/escudo/uniforme oficial, jogador só como NOME em texto, sem fala atribuída a pessoa real, acontecimento
 * identificado como SIMULADO de um jogo de gerenciamento; narração PT-BR exata (25–35 palavras); clube do usuário é o protagonista.
 * Nada é inventado: cada linha vem de um dado lido; sem o dado, a linha não existe. Categorias novas: registrar a função em [BUILDERS].
 */
object ArtsVideo {
    const val FLOW_URL = "https://labs.google/fx/tools/flow"
    const val MAX_SECONDS = 15
    private const val MAX_WORDS = 35
    private val BANNED = listOf("favorito", "azarão", "azarao", "equilibrado", "superar")

    /** O que cada categoria entrega: contexto, linhas de DADOS, 3 cenas e as narrações possíveis (da mais completa para a mais curta). */
    class Piece(val simulated: String, val data: List<String>, val scenes: Triple<String, String, String>, val narrations: List<String>, val palette: String)
    class Built(val prompt: String, val narration: String, val words: Int)

    /** Dados lidos do slot, reaproveitados por todas as categorias. */
    class Facts(
        val repo: Repo, val slot: Int, val f: Map<String, StoredField>, val team: String, val teamRaw: String, val comp: String?, val compType: String?,
        val played: List<MatchEntity>, val all: List<MatchEntity>, val posNow: Int?, val objective: Int?, val stRows: List<League.Row>
    ) {
        val last get() = played.lastOrNull()
        val v get() = played.count { it.result == "V" }
        val e get() = played.count { it.result == "E" }
        val d get() = played.count { it.result == "D" }
        fun num(k: String) = f[k]?.value?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }
        fun phaseOf(m: MatchEntity?) = Fixtures.phase(m, m?.round ?: num(K.ROUND), compType)
    }

    private val BUILDERS: Map<String, suspend (Facts, Arts.Cand) -> Piece?> = mapOf(
        "MATCHDAY" to ::matchday, "POST" to ::post, "NEWS" to ::news, "GOLEADA" to ::goleada, "STREAK" to ::streak, "LEADER" to ::leader,
        "TITLE" to ::title, "OBJECTIVE" to ::objective, "STARS" to ::stars, "EXPECT" to ::expect, "RECOVER" to ::recover, "SEASON" to ::season
    )

    // ------------------------------------------------------------------ núcleo

    suspend fun build(ctx: Context, repo: Repo, c: Arts.Cand): Built? {
        val f = repo.fieldMap(c.slot)
        val teamRaw = f[K.TEAM]?.value ?: return null
        val team = repo.realClub(teamRaw) ?: teamRaw
        val all = repo.dao.matchesOf(c.slot)
        val played = all.filter { it.round != null && it.result in listOf("V", "E", "D") }.sortedBy { it.round }
        val stRows = League.table(repo.dao.plan(c.slot, "league")?.json?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }, "st").filter { it.rank != null }.sortedBy { it.rank }
        val facts = Facts(repo, c.slot, f, team, teamRaw, f[K.COMPETITION]?.value, f[K.COMP_TYPE]?.value, played, all,
            f[K.LEAGUE_POS]?.value?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }, f[K.MY_OBJECTIVE]?.value?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }, stRows)
        val piece = (BUILDERS[c.kind] ?: return null).invoke(facts, c) ?: return null
        val narration = piece.narrations.firstOrNull { words(it) <= MAX_WORDS } ?: return null
        val prompt = render(piece, narration)
        val bad = validate(prompt, narration)
        if (bad != null) { runCatching { Diag.log("Vídeo Flow: prompt de ${c.kind} recusado pela validação ($bad)") }; return null }
        return Built(prompt, narration, words(narration))
    }

    fun words(s: String) = s.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    /** Estrutura padrão: objetivo/duração, contexto simulado, direção de arte, dados, sequência em 3 tempos, narração exata, som, especificações e fidelidade. */
    internal fun render(p: Piece, narration: String): String = buildString {
        append("Crie um vídeo cinematográfico de $MAX_SECONDS segundos para apresentar ${p.simulated} em um jogo de gerenciamento de futebol.\n\n")
        append("Estilo de transmissão esportiva brasileira de futebol de campo, estádio à noite, refletores, torcida genérica, ${p.palette}, partículas luminosas, fumaça cenográfica e gráficos esportivos animados.\n")
        append("Utilize exclusivamente ambientes esportivos genéricos e elementos gráficos originais: sem escudos, logotipos ou uniformes oficiais, sem fotos nem rostos de pessoas reais. Os nomes de clubes e jogadores aparecem apenas como texto na tela.\n\n")
        append("DADOS:\n"); p.data.forEach { append(it).append('\n') }
        append("\nSEQUÊNCIA:\n")
        append("00–04 segundos: ${p.scenes.first}\n04–10 segundos: ${p.scenes.second}\n10–15 segundos: ${p.scenes.third}\n\n")
        append("NARRAÇÃO EXATA EM PORTUGUÊS DO BRASIL:\n\"$narration\"\n\n")
        append("Utilize uma voz masculina original, natural, vibrante e profissional, falando exclusivamente português brasileiro, começando de imediato e terminando antes do fim do vídeo. ")
        append("Inclua trilha instrumental esportiva, percussão cinematográfica, sons de torcida e efeitos de estádio, mantendo a narração clara e acima da música.\n\n")
        append("Formato vertical 9:16. Duração máxima de $MAX_SECONDS segundos, um único vídeo completo. Movimento real de câmera e dos gráficos, textos grandes e legíveis, animações fluidas e acabamento profissional.\n")
        append("Não invente dados, nomes, gols, minutos nem estatísticas, e não apresente projeções como resultados confirmados. Nenhuma pessoa real aparece falando ou agindo.")
    }

    /** Regras obrigatórias do vídeo; devolve o motivo da falha ou null. */
    fun validate(prompt: String, narration: String): String? {
        if (!prompt.contains("NARRAÇÃO EXATA EM PORTUGUÊS DO BRASIL:")) return "sem seção de narração"
        if (words(narration) > MAX_WORDS) return "narração longa"
        if (Regex("(?<!\\d)(20|30|45|60)\\s*segundos").containsMatchIn(prompt)) return "duração acima de 15 s"
        val low = narration.lowercase()
        BANNED.firstOrNull { low.contains(it) }?.let { return "palavra proibida: $it" }
        if (Regex("\\b(vídeos|partes)\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt.substringBefore("SEQUÊNCIA:"))) return "mais de um vídeo"
        return null
    }

    // ------------------------------------------------------------------ envio ao Flow

    /**
     * Copia o prompt e abre o Flow. O Flow NÃO documenta link/parâmetro que preencha o prompt (pesquisado 03/12), então o preenchimento é por colar:
     * nada de acessibilidade nem de login, e o botão de gerar fica com o usuário.
     */
    /** Mensagem honesta: só diz "copiado" se a cópia funcionou; nunca diz que o prompt foi colado (quem cola é o usuário). */
    fun flowMessage(copied: Boolean, opened: String?): String {
        val where = when (opened) { "app" -> "o app Flow"; "web" -> "o Flow no navegador"; else -> null }
        return when {
            copied && where != null -> "Prompt copiado. Cole o prompt no Flow ($where abriu) e toque em gerar."
            copied -> "Prompt copiado, mas não consegui abrir o Flow. Abra o Flow, cole o prompt e toque em gerar."
            where != null -> "Abri $where, mas NÃO consegui copiar o prompt. Nada foi colado: tente de novo."
            else -> "Não consegui copiar o prompt nem abrir o Flow."
        }
    }

    fun sendToFlow(ctx: Context, prompt: String): String {
        val copied = runCatching { (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("prompt de vídeo", prompt)); true }.getOrDefault(false)
        // 1) app do Flow instalado (achado pelo nome no lançador); 2) link no navegador. Não cola, não envia, não gera.
        val app = flowLaunchIntent(ctx)
        if (app != null && runCatching { ctx.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return flowMessage(copied, "app")
        val web = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FLOW_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
        return flowMessage(copied, if (web) "web" else null)
    }

    /** Intent do app do Flow, se instalado: app do lançador cujo nome é "Flow" (ou "Google Flow"). */
    internal fun flowLaunchIntent(ctx: Context): Intent? = runCatching {
        val pm = ctx.packageManager
        val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val hit = pm.queryIntentActivities(q, 0).firstOrNull {
            val n = it.loadLabel(pm).toString().trim().lowercase()
            n == "flow" || n == "google flow" || n == "flow by google"
        } ?: return@runCatching null
        pm.getLaunchIntentForPackage(hit.activityInfo.packageName)
    }.getOrNull()

    // ------------------------------------------------------------------ utilidades de dados

    private fun <T> pick(l: List<T>): T = l[java.util.Random().nextInt(l.size)]
    private fun ordinalRound(n: Int): String = listOf("primeira", "segunda", "terceira", "quarta", "quinta", "sexta", "sétima", "oitava", "nona", "décima").getOrNull(n - 1)?.let { "$it rodada" } ?: "rodada $n"

    /** Título do jogo para o vídeo: Liga, Batalha de Grupos (com a rodada) ou Copa (com a fase), nunca um no lugar do outro. */
    private fun header(fx: Facts, m: MatchEntity?): List<String> {
        val ph = fx.phaseOf(m)
        return ph.split(" • ").map { it.trim() }
    }
    private fun headerData(fx: Facts, m: MatchEntity?): String {
        val round = m?.round ?: fx.num(K.ROUND)
        return when {
            m != null && Fixtures.isCup(m) -> header(fx, m).joinToString(" — ")
            fx.compType == "Batalha" -> "BATALHA DE GRUPOS" + (round?.let { "\nLIGA — RODADA $it" } ?: "")
            fx.compType == "Copa" -> "COPA"
            else -> "LIGA" + (round?.let { " — RODADA $it" } ?: "")
        }
    }
    /** Como a competição entra na narração ("Batalha de Grupos! Pela oitava rodada da liga", "Pelas oitavas de final da Copa"). */
    private fun spoken(fx: Facts, m: MatchEntity?): String {
        val round = m?.round ?: fx.num(K.ROUND)
        if (m != null && Fixtures.isCup(m)) {
            val st = header(fx, m).getOrNull(1)?.lowercase()
            return if (st != null) "Pela Copa, $st" else "Pela Copa"
        }
        return when (fx.compType) {
            "Batalha" -> "Batalha de Grupos! " + (round?.let { "Pela ${ordinalRound(it)} da liga" } ?: "Pela liga")
            "Copa" -> "Pela Copa"
            else -> round?.let { "Pela ${ordinalRound(it)} do campeonato" } ?: "Pelo campeonato"
        }
    }
    private fun paletteFor(vararg clubs: String?): String {
        val n = clubs.filterNotNull().distinct()
        return if (n.isEmpty()) "bandeiras genéricas e luzes nas cores do clube" else "bandeiras genéricas e luzes nas cores tradicionais de ${n.joinToString(" e ")}"
    }
    private fun simulated(kind: String) = if (kind == "match") "uma partida fictícia simulada" else "uma notícia fictícia simulada"

    private val SECTORS = listOf(Triple("Ataque", K.MY_ATK, K.RIVAL_ATK), Triple("Meio-campo", K.MY_MID, K.RIVAL_MID), Triple("Defesa", K.MY_DEF, K.RIVAL_DEF), Triple("Goleiro", K.MY_GOL, K.RIVAL_GOL))

    private class Goal(val min: String?, val who: String, val assist: String?, val ours: Boolean?)
    private suspend fun goalsOf(fx: Facts, m: MatchEntity): Pair<List<Goal>, org.json.JSONObject?> {
        val j = fx.repo.dao.plan(fx.slot, "mr_R${m.round}")?.json?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        val mineHome = j?.takeIf { it.has("mineHome") }?.optBoolean("mineHome") ?: m.home
        val goals = ArrayList<Goal>()
        val evs = j?.optJSONArray("events")
        if (evs != null) for (i in 0 until evs.length()) {
            val ev = evs.optString(i)
            if (!ev.contains(" gol de ")) continue
            val who = ev.substringAfter(" gol de ").substringBefore(" (").trim()
            if (who.isBlank()) continue
            val min = Regex("^\\s*(\\d+(?:\\+\\d+)?)'").find(ev)?.groupValues?.get(1)
            val ours = if (mineHome == null) null else (ev.contains("(casa)") == mineHome)
            if (goals.any { it.min == min && it.ours == ours && Txt.sim(Txt.key(it.who), Txt.key(who)) >= 0.6 }) continue
            goals.add(Goal(min, who, Regex("\\(assistência: ([^)]+)\\)").find(ev)?.groupValues?.get(1), ours))
        }
        // nunca mais gols do que o placar
        val cap = mapOf<Boolean?, Int>(true to (m.scoreMine ?: 0), false to (m.scoreOpp ?: 0))
        val used = HashMap<Boolean?, Int>()
        val shown = goals.sortedBy { it.min?.substringBefore('+')?.toIntOrNull() ?: 999 }.filter { g ->
            val n = used.getOrDefault(g.ours, 0)
            if (g.ours != null && n >= (cap[g.ours] ?: 0)) false else { used[g.ours] = n + 1; true }
        }
        return Pair(shown, j)
    }

    private fun scoreLine(fx: Facts, m: MatchEntity, opp: String): String {
        val home = m.home
        val a = m.scoreMine ?: 0; val b = m.scoreOpp ?: 0
        return if (home == false) "$opp $b × $a ${fx.team}" else "${fx.team} $a × $b $opp"
    }

    // ------------------------------------------------------------------ categorias

    private suspend fun matchday(fx: Facts, c: Arts.Cand): Piece? {
        val rivalRaw = fx.f[K.RIVAL_TEAM]?.value ?: return null
        val rival = fx.repo.realClub(rivalRaw) ?: rivalRaw
        val away = fx.f[K.HOME]?.value?.lowercase() == "fora"
        val nextM = Fixtures.nextFor(fx.all, rivalRaw, fx.num(K.ROUND))
        val my = fx.f[K.MY_STRENGTH]?.value; val rv = fx.f[K.RIVAL_STRENGTH]?.value
        val p = runCatching { Director.winProb(fx.repo, fx.slot) }.getOrNull()
        val data = ArrayList<String>()
        data.add(headerData(fx, nextM))
        data.add(if (away) "$rival × ${fx.team}" else "${fx.team} × $rival")
        if (my != null && rv != null) data.add("Força geral: ${fx.team} $my × $rival $rv.")
        var best: Triple<String, Int, Int>? = null
        for ((n, a, b) in SECTORS) {
            val x = fx.f[a]?.value?.toIntOrNull(); val y = fx.f[b]?.value?.toIntOrNull()
            if (x != null && y != null) { data.add("$n: ${fx.team} $x × $rival $y."); if (x > y && (best == null || x - y > best!!.second - best!!.third)) best = Triple(n, x, y) }
        }
        if (p != null) data.add("Projeção do simulador (não é resultado): ${fx.team} ${if (away) p.loss else p.win}%, empate ${p.draw}%, $rival ${if (away) p.win else p.loss}%.")
        val rr = League.find(fx.stRows, rivalRaw) ?: League.find(fx.stRows, rival)
        fx.posNow?.let { data.add("${fx.team}: ${it}º colocado.") }
        rr?.rank?.let { data.add("$rival: ${it}º colocado.") }
        val sp = spoken(fx, nextM)
        val verb = if (away) "visita o" else "recebe o"
        val strong = best?.let { "Com vantagem no ${it.first.lowercase()}, " } ?: ""
        val pos = fx.posNow?.let { "o ${it}º colocado, " } ?: ""
        val n = listOf(
            "$sp, o ${fx.team} $verb $rival. $strong${pos}o ${fx.team} vai com garra em busca da vitória!",
            "$sp, o ${fx.team} $verb $rival. $strong" + "o ${fx.team} entra em campo determinado a vencer!",
            "$sp, o ${fx.team} $verb $rival e vai em busca da vitória!"
        ).map { it.replace("  ", " ") }
        return Piece(simulated("match"), data,
            Triple("abertura cinematográfica no estádio, apresentando a competição, a rodada ou fase e os nomes dos dois clubes.",
                "gráficos esportivos animados com os comparativos de força" + (if (p != null) " e as projeções" else "") + (best?.let { ", destacando o ${it.first.lowercase()} do ${fx.team}" } ?: "") + ".",
                "destaque para o ${fx.team}${fx.posNow?.let { " (${it}º colocado)" } ?: ""}, torcida vibrando com bandeiras nas suas cores e encerramento impactante."), n, paletteFor(fx.team, rival))
    }

    private suspend fun post(fx: Facts, c: Arts.Cand): Piece? {
        val m = fx.last ?: return null
        val opp = fx.repo.realClub(m.opponent) ?: m.opponent ?: return null
        val (goals, j) = goalsOf(fx, m)
        val mine = goals.filter { it.ours == true }; val theirs = goals.filter { it.ours == false }
        val res = when (m.result) { "V" -> "Vitória"; "D" -> "Derrota"; else -> "Empate" }
        val data = ArrayList<String>()
        data.add(headerData(fx, m))
        data.add("${res.uppercase()} — ${scoreLine(fx, m, opp)}" + (if (m.home == true) " (em casa)" else if (m.home == false) " (fora)" else ""))
        fun gl(l: List<Goal>, total: Int, club: String) = "Gols do $club ($total): " + (if (l.isEmpty()) "autores não lidos" else l.joinToString("; ") { (it.min?.let { x -> "$x' " } ?: "") + it.who + (it.assist?.let { a -> " (assistência: $a)" } ?: "") })
        data.add(gl(mine, m.scoreMine ?: 0, fx.team)); data.add(gl(theirs, m.scoreOpp ?: 0, opp))
        val stats = j?.optJSONObject("stats"); val mi = if (m.home == false) 1 else 0
        fun st(k: String, l: String): String? = stats?.optJSONArray(k)?.takeIf { it.length() >= 2 }?.let { "$l: ${it.optString(mi)} × ${it.optString(1 - mi)}" }
        val sl = listOfNotNull(st("posse de bola", "Posse"), st("remates", "Remates"), st("precisao", "Precisão"), st("cantos", "Cantos"), st("faltas", "Faltas"))
        if (sl.isNotEmpty()) data.add("Estatísticas (${fx.team} primeiro): ${sl.joinToString("; ")}.")
        val mom = j?.optString("mom")?.takeIf { it.isNotBlank() }
        mom?.let { data.add("Homem do jogo (lido no OSM): $it.") }
        // quem mais marcou (hat-trick vira destaque)
        val top = mine.groupBy { Txt.key(it.who) }.values.maxByOrNull { it.size }
        val topTxt = top?.takeIf { it.size >= 2 }?.let { "${it.first().who} marcou ${it.size} vezes" } ?: mine.firstOrNull()?.let { "${it.who} marcou${it.min?.let { x -> " aos $x minutos" } ?: ""}" }
        val sc = scoreLine(fx, m, opp)
        val ph = spoken(fx, m)
        val lead = when (m.result) { "V" -> pick(listOf("Vitória do ${fx.team}!", "Deu ${fx.team}!")); "D" -> "Não foi dessa vez para o ${fx.team}."; else -> "Ponto conquistado pelo ${fx.team}." }
        val close = when (m.result) { "V" -> "Festa da torcida!"; "D" -> "Hora de aprender e voltar mais forte!"; else -> "Dá para crescer na sequência!" }
        val n = listOf(
            "$lead $ph, $sc.${topTxt?.let { " $it." } ?: ""}${mom?.let { " Homem do jogo: $it." } ?: ""} $close",
            "$lead $ph, $sc.${topTxt?.let { " $it." } ?: ""} $close",
            "$lead $sc. $close"
        )
        return Piece(simulated("match"), data,
            Triple("abertura no estádio com a competição, a rodada ou fase e o placar final em destaque no placar eletrônico.",
                "gols do ${fx.team} com autor e minuto como texto animado" + (if (sl.isNotEmpty()) " e barras comparativas das estatísticas" else "") + ".",
                "destaque para o ${fx.team}" + (mom?.let { ", com o Homem do jogo $it em texto" } ?: "") + ", torcida e encerramento adequado ao resultado."), n, paletteFor(fx.team, opp))
    }

    private suspend fun news(fx: Facts, c: Arts.Cand): Piece? {
        val ledger = Ledger.parse(fx.repo.dao.plan(fx.slot, "ledger")?.json)
        val mine = fx.repo.dao.playersOf(fx.slot).filter { it.owner == "MY" }
        val buys = ledger.filter { it.type == "buy" }.sortedByDescending { it.at }.distinctBy { it.key }.mapNotNull { b -> mine.firstOrNull { it.nameKey == b.key } }.take(3)
        if (buys.isEmpty()) return null
        val data = arrayListOf("MERCADO DA BOLA — reforços do ${fx.team}")
        for (p in buys) data.add("${p.name}" + listOfNotNull(p.posCode, p.age?.let { "$it anos" }, p.strength?.let { "força $it" }).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" })
        fx.f[K.MY_STRENGTH]?.value?.let { data.add("Força geral do ${fx.team}: $it.") }
        val names = buys.joinToString(", ", limit = 3) { it.name }
        val n = listOf("Reforço no ${fx.team}! O clube anuncia ${if (buys.size == 1) "a chegada de" else "as chegadas de"} $names para fortalecer o elenco e buscar mais conquistas!",
            "Mercado da bola: o ${fx.team} se reforça com $names!")
        return Piece(simulated("news"), data,
            Triple("abertura com manchete animada de mercado da bola e o nome do ${fx.team}.", "cartões informativos animados, um para cada reforço, com nome, posição e força apenas como texto.", "painel final do elenco fortalecido, torcida e encerramento de boas-vindas."), n, paletteFor(fx.team))
    }

    private suspend fun goleada(fx: Facts, c: Arts.Cand): Piece? {
        val m = fx.last ?: return null
        if (m.result != "V" || (m.scoreMine ?: 0) - (m.scoreOpp ?: 0) < 3) return null
        val base = post(fx, c) ?: return null
        val opp = fx.repo.realClub(m.opponent) ?: m.opponent ?: return null
        val sc = scoreLine(fx, m, opp)
        val n = listOf("Goleada do ${fx.team}! ${spoken(fx, m)}, $sc. Time dominante, torcida em festa e muita força em campo!", "Goleada! $sc. Show do ${fx.team}!")
        return Piece(base.simulated, base.data, Triple("abertura explosiva no estádio com o placar da goleada em destaque.", base.scenes.second, "comemoração da torcida, sinalizadores e o nome do ${fx.team} em destaque."), n, base.palette)
    }

    private suspend fun streak(fx: Facts, c: Arts.Cand): Piece? {
        val n = fx.played.reversed().takeWhile { it.result == "V" }.size
        if (n <= 10) return null
        val aprov = Math.round(100f * (3 * fx.v + fx.e) / (3 * fx.played.size))
        val data = arrayListOf("SEQUÊNCIA DE VITÓRIAS — ${fx.team}: $n vitórias seguidas.", "Aproveitamento: $aprov%.")
        fx.posNow?.let { data.add("Posição atual: ${it}º colocado.") }
        val nar = listOf("O ${fx.team} embalou! São $n vitórias seguidas${fx.posNow?.let { " e o ${it}º lugar na tabela" } ?: ""}. Uma sequência de campeão, com a torcida cantando junto!", "$n vitórias seguidas do ${fx.team}!")
        return Piece(simulated("news"), data, Triple("abertura com o contador de vitórias subindo até $n, estádio ao fundo.", "gráfico animado da sequência de vitórias e do aproveitamento.", "torcida em festa e destaque para o ${fx.team}."), nar, paletteFor(fx.team))
    }

    private suspend fun leader(fx: Facts, c: Arts.Cand): Piece? {
        val my = League.find(fx.stRows, fx.teamRaw) ?: League.find(fx.stRows, fx.team)
        val second = fx.stRows.firstOrNull { it.rank == 2 }
        val data = arrayListOf("LÍDER — ${fx.team} assumiu a liderança.")
        my?.pts?.let { data.add("${fx.team}: $it pontos" + (second?.pts?.let { sp -> ", ${it - sp} à frente do 2º colocado" } ?: "") + ".") }
        val nar = listOf("O ${fx.team} é o novo líder!${my?.pts?.let { " São $it pontos" + (second?.pts?.let { sp -> ", ${it - sp} à frente do segundo" } ?: "") + "." } ?: ""} A ponta da tabela tem dono, e a torcida faz a festa!", "O ${fx.team} assumiu a liderança!")
        return Piece(simulated("news"), data, Triple("abertura com a tabela animada e o ${fx.team} subindo ao primeiro lugar.", "barras de pontos da classificação com o ${fx.team} no topo.", "taça dourada ao fundo, torcida em festa e encerramento de líder."), nar, paletteFor(fx.team))
    }

    private suspend fun title(fx: Facts, c: Arts.Cand): Piece? {
        val my = League.find(fx.stRows, fx.teamRaw) ?: League.find(fx.stRows, fx.team)
        val vice = fx.stRows.firstOrNull { it.rank == 2 }
        val data = arrayListOf("CAMPEÃO — ${fx.team}" + (fx.comp?.let { " ($it)" } ?: ""))
        my?.let { data.add("Campanha: " + listOfNotNull(it.j?.let { x -> "$x jogos" }, it.v?.let { x -> "${x}V" }, it.e?.let { x -> "${x}E" }, it.d?.let { x -> "${x}D" }, it.pts?.let { x -> "$x pontos" }).joinToString(", ") + ".") }
        if (vice?.pts != null && my?.pts != null) data.add("Vice-campeão: ${vice.club}, ${my.pts - vice.pts} pontos atrás.")
        val nar = listOf("Campeão! O ${fx.team} conquista${fx.comp?.let { " o título da $it" } ?: " o título"}${my?.pts?.let { " com $it pontos" } ?: ""}. Uma campanha de respeito, e a torcida comemora a taça!", "O ${fx.team} é campeão!")
        return Piece(simulated("news"), data, Triple("abertura com confete dourado e a palavra CAMPEÃO em destaque.", "painel animado com a campanha e os números do título.", "elenco genérico levantando a taça, estádio em festa e encerramento de conquista."), nar, paletteFor(fx.team))
    }

    private suspend fun objective(fx: Facts, c: Arts.Cand): Piece? {
        val obj = fx.objective ?: return null
        val data = arrayListOf("OBJETIVO ALCANÇADO — ${fx.team}", "Meta da diretoria: ${obj}º lugar ou melhor — alcançada" + (fx.posNow?.let { " (${it}º)" } ?: "") + ".")
        val nar = listOf("Missão cumprida! O ${fx.team} alcança a meta da diretoria${fx.posNow?.let { ": ${it}º lugar" } ?: ""}. Trabalho forte, elenco unido e ambição para ir ainda mais longe!", "Meta cumprida pelo ${fx.team}!")
        return Piece(simulated("news"), data, Triple("abertura com a faixa animada de META CUMPRIDA.", "gráfico com a meta e a posição conquistada.", "torcida em festa e destaque para o ${fx.team}."), nar, paletteFor(fx.team))
    }

    private suspend fun stars(fx: Facts, c: Arts.Cand): Piece? {
        val top = fx.repo.dao.playersOf(fx.slot).filter { it.owner == "MY" && it.strength != null }.sortedByDescending { it.strength }.take(4)
        if (top.isEmpty()) return null
        val data = arrayListOf("CRAQUES DO ${fx.team.uppercase()}") + top.map { "${it.name}" + listOfNotNull(it.posCode, "força ${it.strength}").joinToString(", ").let { s -> " ($s)" } }
        val names = top.joinToString(", ") { it.name }
        val nar = listOf("Conheça os craques do ${fx.team}: $names. Um elenco de qualidade para buscar grandes resultados!", "Os craques do ${fx.team}: $names!")
        return Piece(simulated("news"), data, Triple("abertura com o título CRAQUES DO ${fx.team.uppercase()} sobre o estádio.", "cartões informativos animados com nome, posição e força de cada jogador, apenas como texto.", "painel do elenco e encerramento com o nome do ${fx.team}."), nar, paletteFor(fx.team))
    }

    private suspend fun expect(fx: Facts, c: Arts.Cand): Piece? {
        val rows = League.table(fx.repo.dao.plan(fx.slot, "league")?.json?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }, "va").filter { it.value != null }
        val rank = rows.sortedByDescending { it.value }.indexOfFirst { League.key(it.club) == League.key(fx.teamRaw) || League.key(it.club) == League.key(fx.team) }.takeIf { it >= 0 }?.plus(1)
        val my = fx.f[K.MY_STRENGTH]?.value
        val data = arrayListOf("EXPECTATIVA DA TEMPORADA — ${fx.team}" + (fx.comp?.let { " ($it)" } ?: ""))
        fx.objective?.let { data.add("Meta da diretoria: terminar em ${it}º lugar ou melhor.") }
        rank?.let { data.add("Elenco: ${it}º mais valioso entre ${rows.size} clubes da competição.") }
        my?.let { data.add("Força geral: $it.") }
        val sec = SECTORS.mapNotNull { (n, a, _) -> fx.f[a]?.value?.toIntOrNull()?.let { n to it } }.maxByOrNull { it.second }
        sec?.let { data.add("Ponto forte: ${it.first} (${it.second}).") }
        if (data.size == 1) return null
        val nar = listOf("Nova temporada, grandes ambições! O ${fx.team} ${fx.objective?.let { "quer terminar no ${it}º lugar ou melhor" } ?: "começa focado em crescer"}${sec?.let { ", apoiado no ${it.first.lowercase()}" } ?: ""}. É hora de trabalhar e buscar a meta!", "O ${fx.team} começa a temporada com foco total na meta!")
        return Piece(simulated("news"), data, Triple("abertura ao amanhecer no estádio com o título EXPECTATIVA DA TEMPORADA e o nome do ${fx.team}.", "painel animado com a meta e os pontos fortes do elenco.", "elenco genérico determinado, taça como símbolo da meta e encerramento esperançoso."), nar, paletteFor(fx.team))
    }

    private suspend fun recover(fx: Facts, c: Arts.Cand): Piece? {
        if (fx.played.isEmpty()) return null
        val data = arrayListOf("HORA DE REAGIR — ${fx.team}", "Campanha: ${fx.v}V ${fx.e}E ${fx.d}D.")
        fx.posNow?.let { data.add("Posição atual: ${it}º colocado.") }
        val nar = listOf("Fase de ajustes no ${fx.team}, mas com cabeça erguida! O elenco está unido, trabalha forte e vai buscar a reação já no próximo jogo!", "O ${fx.team} vai reagir, com união e confiança!")
        return Piece(simulated("news"), data, Triple("abertura ao amanhecer, estádio vazio e luz esperançosa.", "gráfico simples da campanha recente, sem exagero.", "torcida cantando e encerramento de confiança."), nar, paletteFor(fx.team))
    }

    private suspend fun season(fx: Facts, c: Arts.Cand): Piece? {
        if (fx.played.isEmpty()) return null
        val data = arrayListOf("RESUMO DA TEMPORADA — ${fx.team}", "Campanha: ${fx.v}V ${fx.e}E ${fx.d}D, ${fx.played.sumOf { it.scoreMine ?: 0 }} gols pró e ${fx.played.sumOf { it.scoreOpp ?: 0 }} contra.")
        fx.posNow?.let { data.add("Posição na tabela: ${it}º" + (fx.objective?.let { o -> " (meta: ${o}º)" } ?: "") + ".") }
        val nar = listOf("Balanço da temporada do ${fx.team}: ${fx.v} vitórias, ${fx.e} empates e ${fx.d} derrotas${fx.posNow?.let { ", na ${it}ª posição" } ?: ""}. Evolução constante e muito trabalho pela frente!", "Temporada do ${fx.team}: ${fx.v} vitórias, ${fx.e} empates e ${fx.d} derrotas.")
        return Piece(simulated("news"), data, Triple("abertura com o título RESUMO DA TEMPORADA no estádio.", "gráfico animado de vitórias, empates e derrotas.", "painel final com a posição e encerramento com o nome do ${fx.team}."), nar, paletteFor(fx.team))
    }
}

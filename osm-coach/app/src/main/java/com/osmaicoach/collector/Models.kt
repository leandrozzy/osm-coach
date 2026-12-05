package com.osmaicoach.collector

import java.text.Normalizer
import org.json.JSONObject
import kotlin.math.max

const val OSM_PACKAGE = "com.gamebasics.osm"
const val NI = "NI"
const val MY_NICK = "leandrozzy"

enum class ScreenType {
    HUB, PREGAME, SQUAD, CALENDAR, MARKET, TRAINING, TACTIC, REPORT, STADIUM, RESULT, OTHER_OSM, NOISE, NON_OSM,
    /** Preparação para o jogo (lista de afazeres do jogo), Médico, Advogado, Especialistas, Patrocinadores, Olheiro,
     *  Negociações, Estatísticas da liga e Missões. */
    PREP, DOCTOR, LAWYER, SPECIALISTS, SPONSORS, SCOUT, DEALS, STATS, MISSIONS
}

/** Coordenadas sempre normalizadas (0..1) em relação à largura/altura da captura. */
data class OcrToken(val text: String, val l: Float, val t: Float, val r: Float, val b: Float) {
    val xc: Float get() = (l + r) / 2f
    val yc: Float get() = (t + b) / 2f
    val h: Float get() = b - t
}

data class OcrLine(
    val text: String,
    val l: Float,
    val t: Float,
    val r: Float,
    val b: Float,
    val tokens: List<OcrToken> = emptyList()
) {
    val xc: Float get() = (l + r) / 2f
    val yc: Float get() = (t + b) / 2f
    val h: Float get() = b - t
}

data class OcrResult(val lines: List<OcrLine>, val tokens: List<OcrToken>) {
    val fullText: String get() = lines.joinToString("\n") { it.text }
}

data class Reading(val value: String, val conf: Double)

data class PlayerRead(
    val name: String,
    val age: Int?,
    val posCode: String?,
    val cat: String?,
    val strength: Int?,
    val valueText: String?,
    val training: Boolean?,
    val forSale: Boolean?,
    val cond: Int? = null,
    val morale: Int? = null,
    /** Cartão amarelo na coluna "Estado" do plantel. */
    val yellow: Boolean? = null,
    /** Cartão vermelho na coluna "Estado" do plantel (jogador suspenso). */
    val red: Boolean? = null,
    /** Assinatura da bandeira (coluna Nac.): ver `PixelProbe.flagSig`. */
    val nat: String? = null,
    /** Cruz vermelha de lesão na coluna "Estado" (x≈0,856–0,876, medido em vídeo 07/11); false = linha lida sem cruz. */
    val injured: Boolean? = null,
    /** Assinatura rica da bandeira (`PixelProbe.flagRich`): reconhece o país pelo Atlas. */
    val natRich: String? = null,
    /** Centro da bandeira na captura (0..1): o recorte NÍTIDO sai da imagem inteira, não da miniatura de análise. */
    /** Texto cru do nome quando foi recusado (para o log achar a causa). */
    val rawName: String? = null,
    val natX: Float? = null,
    val natY: Float? = null
)

data class MatchRead(
    val key: String,
    val label: String,
    val round: Int?,
    val date: String?,
    val time: String?,
    val home: Boolean?,
    val scoreMine: Int?,
    val scoreOpp: Int?,
    val result: String?,
    val opponent: String?,
    val opponentNick: String?,
    /** Centro do escudo do rival no card da captura (0..1); o recorte do escudo sai daqui. */
    val crestX: Float? = null,
    val crestY: Float? = null,
    /** Taça do card: true = copa, false = liga (confirmado), null = não deu para saber. */
    val cupSeen: Boolean? = null
)

data class ListingRead(
    val name: String,
    val age: Int?,
    val posCode: String?,
    val cat: String?,
    val strength: Int?,
    val priceText: String?,
    val club: String?,
    val sellerNick: String?
)

/** state: null = competição em andamento; "vazio" = "+ Começar nova liga"; "procurando" = batalha procurando adversário; "preepoca" = competição nova antes da 1ª jornada. */
data class HubCard(
    val slot: Int, val team: String, val subtitle: String, val roundDone: Int?, val roundTotal: Int?, val state: String? = null,
    /** Deslocamento da grade na tela (a central rola/anima): o escudo é recortado no lugar certo. */
    val dx: Float = 0f, val dy: Float = 0f
)

data class MatchReportRead(
    val round: Int? = null,
    val homeTeam: String? = null,
    val awayTeam: String? = null,
    val homeNick: String? = null,
    val awayNick: String? = null,
    val scoreHome: Int? = null,
    val scoreAway: Int? = null,
    val referee: String? = null,
    val tip: String? = null,
    val advice: String? = null,
    val mom: String? = null,
    val stats: Map<String, Pair<String, String>> = emptyMap(),
    val zones: List<Int> = emptyList(),
    val ratingsHome: List<Pair<String, Int>> = emptyList(),
    val ratingsAway: List<Pair<String, Int>> = emptyList(),
    val events: List<String> = emptyList(),
    /** Fase da copa escrita no cabeçalho do relatório ("Oitavos-de-final") quando não há "Jornada N". */
    val stage: String? = null
)

data class Extraction(
    val type: ScreenType,
    val fields: Map<String, Reading> = emptyMap(),
    val players: List<PlayerRead> = emptyList(),
    val matches: List<MatchRead> = emptyList(),
    val listings: List<ListingRead> = emptyList(),
    val hubCards: List<HubCard> = emptyList(),
    val humans: Map<String, String?> = emptyMap(),
    val ownerTeam: String? = null,
    val ownerNick: String? = null,
    val teamCandidates: List<String> = emptyList(),
    val roundRead: Int? = null,
    val needsAi: Boolean = false,
    val note: String = "",
    val matchReport: MatchReportRead? = null,
    val trainees: List<TraineeRead> = emptyList(),
    /** Leitura das telas novas (Screens): JSON simples por tipo de tela. */
    val extra: JSONObject? = null,
    /** Estádio: obra em andamento por card ("Relvado" -> fim) ou null = card lido sem obra (limpa o aviso). */
    val timers: Map<String, Long?> = emptyMap(),
    /** Calendário no topo: faixa com o escudo + nome de TODOS os clubes da liga (centro do escudo na captura, 0..1). */
    val crests: List<CrestSpot> = emptyList(),
    /** Plantel: linhas com idade, força e valor lidos mas SEM nome legível (o OCR perde nomes curtos, ex. "Ba"): a faixa do nome é relida ampliada. */
    val nameless: List<PlayerRead> = emptyList(),
    /** Linhas com idade lida que NÃO viraram jogador (e por quê): vai ao log ao vivo para achar a causa de jogador sumido. */
    val dropped: List<String> = emptyList()
)

data class CrestSpot(val team: String, val x: Float, val y: Float)

/**
 * Uma coluna da tela de Treinamento: papel do treinador (UNI = universal, ATA, MEI, DEF, GOL), o jogador (nome como o
 * jogo mostra, ex. "BUKAYO SAKA") e o estado: "active" (cronômetro/Concluir), "done" (Treino concluído, falta
 * reclamar) ou "empty" (Seleciona).
 */
data class TraineeRead(val role: String, val name: String?, val state: String, val endAt: Long? = null)

/** Chaves dos campos escalares guardados por slot. */
object K {
    const val TEAM = "team"
    const val HUB_TITLE = "hubTitle"
    /** Estado do slot na central do OSM: "vazio", "procurando" ou "ativo". */
    const val SLOT_STATE = "slot.state"
    /** Estado visto uma vez na central, esperando a 2ª leitura para valer ("estado|hora"). */
    const val SLOT_PENDING = "slot.pending"
    const val COMPETITION = "competition"
    const val COMP_TYPE = "competitionType"
    const val ROUND = "round"
    const val ROUND_DONE = "roundDone"
    const val ROUND_TOTAL = "roundTotal"
    const val MATCH_AT = "matchAt"
    const val HOME = "home"
    const val CASH = "cash"
    const val LEAGUE_POS = "leaguePos"
    const val POINTS = "points"
    const val REFEREE = "referee"
    const val REFEREE_RAW = "refereeRaw"
    const val STADIUM = "stadium"
    const val STADIUM_BONUS = "stadiumBonus"
    const val MY_STADIUM = "my.stadium"
    const val MY_STAD_CAP = "my.stadium.cap"
    const val MY_STAD_PITCH = "my.stadium.pitch"
    const val MY_STAD_TRAIN = "my.stadium.train"
    const val MY_BONUS = "my.bonus"
    /** Forma recente (últimas partidas, ex. "VVDEV") lida no pré-jogo, dos dois times, e o nível da preparação (CRÍTICO…EXCELENTE). */
    const val MY_FORM = "my.form"
    const val RIVAL_FORM = "rival.form"
    const val PREP_LEVEL = "my.prep"
    const val MY_STAD_STATUS = "my.stadium.status"
    const val SELLING = "market.selling"
    const val MY_STRENGTH = "my.strength"
    const val MY_VALUE = "my.value"
    const val MY_FORMATION = "my.formation"
    const val MY_GOL = "my.gol"
    const val MY_DEF = "my.def"
    const val MY_MID = "my.mid"
    const val MY_ATK = "my.atk"
    const val MY_OBJECTIVE = "my.objective"
    const val RIVAL_TEAM = "rival.team"
    const val RIVAL_NICK = "rival.nick"
    const val RIVAL_HUMAN = "rival.human"
    const val RIVAL_STRENGTH = "rival.strength"
    const val RIVAL_VALUE = "rival.value"
    const val RIVAL_FORMATION = "rival.formation"
    const val RIVAL_PLAN = "rival.plan"
    const val RIVAL_MARKING = "rival.marking"
    const val RIVAL_OFFSIDE = "rival.offside"
    const val RIVAL_TACKLE = "rival.tackle"
    const val RIVAL_SECRET = "rival.secretTraining"
    const val RIVAL_CAMP = "rival.trainingCamp"
    const val RIVAL_LOGIN_BONUS = "rival.loginBonus"
    const val RIVAL_PRESSURE = "rival.pressure"
    const val RIVAL_MENTALITY = "rival.mentality"
    const val RIVAL_TEMPO = "rival.tempo"
    const val RIVAL_GOL = "rival.gol"
    const val RIVAL_DEF = "rival.def"
    const val RIVAL_MID = "rival.mid"
    const val RIVAL_ATK = "rival.atk"
}

/** Botões do próprio app por cima do jogo durante a captura: o OCR não pode tratá-los como texto do OSM. */
object Overlay {
    private val CHIPS = setOf("encerrar", "app", "osm", "toque de novo para encerrar", "encerrar captura", "tatica")

    /** Área dos botões/painel flutuantes na tela (0..1: esquerda, topo, direita, base); o OCR ignora o que cai dentro. */
    @Volatile
    var bounds: FloatArray? = null

    /** A foto foi tirada com os botões escondidos: nada na área deles é do app. */
    @Volatile
    var shotClean: Boolean = false

    /** Palavra que começa com o texto de um botão colado em outra ("Encerraroden", "Taticabarnes"). */
    fun glued(text: String): Boolean {
        val n = Txt.norm(text).replace(Regex("[^a-z]"), "")
        // o OCR também lê "Encerar", "Encerr", "TEncerar", "iencerrar…" quando o botão cobre o texto do jogo
        return n.length >= 6 && (Regex("encerr?ar|encerr").containsMatchIn(n) || (n.startsWith("tatica") && n.length > 10))
    }

    /** Texto que veio (todo ou em parte) dos botões do app: "App", "Encerrar", "Tática", e colagens. */
    fun polluted(text: String): Boolean = isChip(text) || glued(text) ||
        Txt.norm(text).split(" ").any { it == "app" || it == "osm" || glued(it) }

    fun covers(xc: Float, yc: Float): Boolean {
        if (shotClean) return false
        val b = bounds ?: return false
        return xc >= b[0] - 0.01f && xc <= b[2] + 0.01f && yc >= b[1] - 0.01f && yc <= b[3] + 0.01f
    }

    fun isChip(text: String): Boolean = Txt.norm(text).replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim() in CHIPS

    /** Mensagens que a bolha mostrou há pouco (a foto da tela as pega: "V Nova gerada pela simulação…" virou "clube" na Classificação, 04/12). */
    private val recent = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Long>>()
    fun remember(text: String) {
        val n = key(text); if (n.length < 6) return
        recent.add(Pair(n, System.currentTimeMillis()))
        while (recent.size > 24) recent.poll()
    }
    private fun key(t: String) = Txt.norm(t).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    private val OWN = Regex(
        "nova tatica|gerada pela simulacao|gerada e revisada|a ia nao foi usada|revisada pela ia|fique e role|^capturando|^capturado|^lendo|incompleto$|" +
            "classificacao lida|classificacao: |resultados: |copa lida|jornada \\d+ lida|nao consegui ler|role devagar|sem o cabecalho|role ate o fim|nada valido lido"
    )

    /** Texto que é da bolha do app (não do jogo): padrões fixos + o que ela mostrou há ≤2 min. */
    fun own(text: String): Boolean {
        val n = key(text)
        if (n.length < 5) return false
        if (OWN.containsMatchIn(n)) return true
        val now = System.currentTimeMillis()
        // nome de clube sozinho ("Alemannia Aachen") está DENTRO da mensagem "…faltam Alemannia Aachen, …": só conta como texto da bolha se for longo (frase), nunca um nome curto
        return recent.any { (m, at) -> now - at <= 120_000L && ((n.length >= 25 && m.contains(n)) || n.contains(m) || (n.length >= 20 && Txt.sim(n, m) >= 0.8)) }
    }
}

object Txt {
    private val RX_MARKS = Regex("\\p{Mn}+")
    private val RX_OTHER = Regex("[^a-z0-9/:.,\\- ]+")
    private val RX_SPACES = Regex("\\s+")
    private val RX_NONKEY = Regex("[^a-z0-9]")
    /** Textos curtos se repetem muito (estilos, posições, rótulos): guarda o resultado. */
    private val memo = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun norm(s: String): String {
        if (s.length <= 48) memo[s]?.let { return it }
        val r = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(RX_MARKS, "")
            .replace(RX_OTHER, " ")
            .replace(RX_SPACES, " ")
            .trim()
        if (s.length <= 48) {
            if (memo.size > 20000) memo.clear()
            memo[s] = r
        }
        return r
    }

    /** Chave só com letras/dígitos, para comparar nomes. */
    fun key(s: String): String = norm(s).replace(RX_NONKEY, "")

    fun letters(s: String): Int = s.count { it.isLetter() }

    fun sim(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = tmp
            }
        }
        return 1.0 - dp[b.length].toDouble() / max(a.length, b.length).toDouble()
    }

    private val DUP_ACCENT = Regex("([áàâãäéèêëíìîïóòôõöúùûüç])\\1+", RegexOption.IGNORE_CASE)

    /** O OCR às vezes repete uma letra acentuada ("Brasileirãão"); nome de clube/liga nunca tem a mesma letra acentuada duas vezes seguidas. */
    fun fixDupAccent(s: String): String = DUP_ACCENT.replace(s) { it.groupValues[1] }

    fun titleCase(s: String): String =
        fixDupAccent(s).lowercase().split(" ").filter { it.isNotEmpty() }
            .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
}

object Money {
    private val re = Regex("^(\\d{1,3}(?:[.,]\\d{1,2})?)\\s*([MKmk])$")

    /** Retorna o valor em milhões, ou null se o texto não for dinheiro válido (precisa de M ou K). */
    fun parse(s: String?): Double? {
        if (s == null) return null
        val m = re.find(s.trim()) ?: return null
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return if (m.groupValues[2].uppercase() == "M") n else n / 1000.0
    }

    fun valid(s: String?): Boolean = parse(s) != null

    fun sanePlayerValue(old: String?, new0: String?): String? {
        if (new0 == null) return old
        // valor absurdo para um jogador (≥250M com 3 dígitos inteiros, ex.: "913,7M"): o 1º dígito é o ícone da moeda lido como número
        fun strip(t: String): String {
            val v = parse(t) ?: return t
            if (v >= 250.0) Regex("^\\d(\\d{2}[,.]\\d{1,2}M)$", RegexOption.IGNORE_CASE).find(t.trim())?.let { return it.groupValues[1] }
            return t
        }
        val new = strip(new0)
        val oldFixed = old?.let { strip(it) }
        val o = parse(oldFixed); val n = parse(new)
        if (o != null && n != null && o > 0 && n > 0) {
            val r = n / o
            // salto de 8× ou mais (vírgula perdida): jogador não muda de valor assim, mantém o anterior (já corrigido)
            if (r >= 8.0 || r <= 0.125) return oldFixed
        }
        return new
    }

    private val reFind = Regex("(\\d{1,3}(?:[.,]\\d{1,2})?)\\s*([MKmk])(?![A-Za-z])")

    /** Acha dinheiro dentro de um token sujo pelo ícone da moeda (ex.: "©7,6M" -> "7,6M"). */
    fun extract(s: String?): String? {
        if (s == null) return null
        val m = reFind.find(s)
        if (m != null) {
            val t = m.groupValues[1] + m.groupValues[2].uppercase()
            if (valid(t)) return t
        }
        // moeda lida como letra e zeros como "O" ("S55OM" = ícone + 55 0 M; 19/11, S1: valor do elenco do rival nunca era lido)
        val core = s.trim().replace(Regex("^[^0-9]+"), "")
        if (core.isNotEmpty() && core.last().uppercaseChar() == 'M' && core.dropLast(1).all { it.isDigit() || it in ".,Oo" } && core.any { it.isDigit() }) {
            val t = core.dropLast(1).replace('O', '0').replace('o', '0') + "M"
            if (valid(t)) return t
        }
        return null
    }

    /**
     * O OCR às vezes perde a vírgula ("27,5M" vira "275M"). Para times fracos (força <= 80),
     * um valor de 3 dígitos em M é implausível: reinsere a vírgula antes do último dígito.
     */
    /**
     * Escolhe entre o valor lido ("106M") e o mesmo valor com a vírgula reinserida ("10,6M") usando uma REFERÊNCIA real
     * (soma dos jogadores do elenco ou valor da tabela da liga). Retorna null se não há referência ou se o lido já é o mais próximo.
     * O palpite por força (fixLostComma) errava elencos de 100M+ com força baixa (106M virava 10,6M).
     */
    fun pickByReference(text: String, reference: Double?): String? {
        if (reference == null || reference <= 0.0) return null
        val raw = parse(text) ?: return null
        val m = Regex("^(\\d+)(\\d)M$").find(text.trim())
        val alt = m?.let { parse(it.groupValues[1] + "," + it.groupValues[2] + "M") }
        fun d(v: Double) = kotlin.math.abs(kotlin.math.ln(v / reference))
        // vírgula sobrando/perdida: lido ×10 ou ÷10 da referência
        val cands = listOfNotNull(raw to text.trim(), alt?.let { it to (m!!.groupValues[1] + "," + m.groupValues[2] + "M") })
        val best = cands.minByOrNull { d(it.first) } ?: return null
        return if (best.second == text.trim()) text.trim() else best.second
    }

    fun fixLostComma(text: String, teamStrength: Int): String? {
        if (teamStrength > 80) return null
        val m = Regex("^(\\d{2})(\\d)M$").find(text.trim()) ?: return null
        return m.groupValues[1] + "," + m.groupValues[2] + "M"
    }
}

object Pos {
    private val gol = setOf("GR", "GK", "G")
    private val def = setOf("DC", "DD", "DE", "LD", "LE", "ZC", "DCE", "DCD")
    private val mei = setOf("MC", "MCO", "MCD", "MD", "ME", "MOC", "MDC", "MCE", "MCDI")
    private val ata = setOf("PL", "ED", "EE", "SA", "AC", "CA", "AT")

    /** ATA, MEI, DEF ou GOL; null se não der para saber. */
    fun cat(code: String?): String? {
        if (code == null) return null
        val c = code.trim().uppercase()
        if (c.isEmpty() || c.length > 4) return null
        if (c in gol) return "GOL"
        if (c in def) return "DEF"
        if (c in mei) return "MEI"
        if (c in ata) return "ATA"
        // código desconhecido: só a primeira letra quando o código tem cara de posição (2-3 letras)
        if (c.length !in 2..3 || !c.all { it in 'A'..'Z' }) return null
        return when (c[0]) {
            'G' -> "GOL"
            'D', 'L', 'Z' -> "DEF"
            'M' -> "MEI"
            'P', 'E', 'A' -> "ATA"
            else -> null
        }
    }

    /**
     * Setor pela "forma" dos três números da linha (Ata, Def, Méd): só quando é inequívoca. Atacante tem Ata bem acima
     * de Def; defensor/goleiro, Def bem acima de Ata; meia, Méd acima dos dois. Casos equilibrados ficam null.
     */
    fun catFromStats(ata: Int?, def: Int?, med: Int?): String? {
        if (ata == null || def == null || med == null) return null
        // o número principal de um jogador profissional nunca fica abaixo de 50: abaixo disso é dígito perdido
        // pelo OCR ("2" no lugar de "72") e a forma da linha não diz nada
        if (maxOf(ata, def, med) < 50) return null
        return when {
            ata >= def + 20 && ata >= med + 8 -> "ATA"
            def >= ata + 20 && def >= med + 8 -> "DEF"
            med >= ata + 8 && med >= def + 8 -> "MEI"
            else -> null
        }
    }

    /**
     * Setor final do jogador: o cabeçalho da seção do jogo ("Avançados", "Médios"...) é o mais confiável; depois o
     * código da posição lido; os números da linha desempatam e corrigem um código mal lido (ex.: meia lido como "ED").
     * Goleiro e defensor têm a mesma forma: o código/seção decide entre os dois.
     */
    fun resolve(code: String?, section: String?, stats: String?): String? {
        fun same(a: String, b: String) = a == b || (a in BACK && b in BACK)
        if (section != null) {
            // goleiro x defensor (mesma família): o código lido decide
            if (code != null && section in BACK && code in BACK) return code
            if (stats == null || same(stats, section)) return section
            // seção e código concordam contra os números: dois sinais contra um
            if (code != null && same(code, section)) return section
            // código e números concordam contra a seção: vale o código (que distingue goleiro de defensor)
            return if (code != null && same(code, stats)) code else stats
        }
        if (code != null) return if (stats == null || same(stats, code)) code else stats
        return stats
    }

    private val BACK = setOf("DEF", "GOL")

    fun catFromSection(normalizedText: String): String? = when {
        normalizedText.startsWith("avancad") -> "ATA"
        normalizedText.startsWith("medio") -> "MEI"
        normalizedText.startsWith("defes") -> "DEF"
        normalizedText.startsWith("guarda") -> "GOL"
        else -> null
    }
}

/**
 * Valores reais das opções do OSM, conferidos no vídeo da tela "Define a tua tática" (OSM 26, português).
 * Tudo que vem da IA, do OCR ou de versões antigas passa por aqui para virar exatamente o texto do jogo.
 */
/**
 * Árbitro pelo termômetro do pré-jogo (5 níveis, do mais brando ao mais rigoroso) e o desarme que cada um pede:
 * azul = Muito brando -> Extremo; verde = Brando -> Agressivo; amarelo = Normal -> Normal;
 * laranja = Rigoroso e vermelho = Muito rigoroso -> Cuidadoso.
 */
object Referee {
    val LEVELS = listOf("Muito brando", "Brando", "Normal", "Rigoroso", "Muito rigoroso")
    val COLORS = listOf("azul", "verde", "amarelo", "laranja", "vermelho")
    /** Desarme MÁXIMO por árbitro (regra do usuário 05/12): azul Agressivo ou Extremo, verde Extremo, amarelo Normal, laranja e vermelho Cuidadoso. */
    val TACKLES = listOf("Extremo", "Extremo", "Normal", "Cuidadoso", "Cuidadoso")
    /** Texto mostrado ao usuário (azul aceita os dois). */
    val TACKLE_TEXT = listOf("Agressivo ou Extremo", "Extremo", "Normal", "Cuidadoso", "Cuidadoso")

    /** Nome válido (aceita variações digitadas/lidas); "Médio" antigo é ambíguo (amarelo ou laranja): não vale. */
    fun norm(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.isBlank() -> null
            n.contains("muito") && n.contains("brand") -> "Muito brando"
            n.contains("muito") && n.contains("rigor") -> "Muito rigoroso"
            n.contains("brand") -> "Brando"
            n.contains("rigor") -> "Rigoroso"
            n == "normal" -> "Normal"
            // a IA às vezes responde pela cor do termômetro
            n.contains("azul") -> "Muito brando"
            n.contains("verde") -> "Brando"
            n.contains("amarel") -> "Normal"
            n.contains("laranja") -> "Rigoroso"
            n.contains("vermelh") -> "Muito rigoroso"
            else -> null
        }
    }

    fun level(s: String?): Int? = norm(s)?.let { LEVELS.indexOf(it) }?.takeIf { it >= 0 }

    /** Desarme que o árbitro pede (null: árbitro não lido). */
    fun tackle(s: String?): String? = level(s)?.let { TACKLES[it] }

    fun color(s: String?): String? = level(s)?.let { COLORS[it] }

    fun strict(s: String?): Boolean = (level(s) ?: -1) >= 3
    fun lenient(s: String?): Boolean = (level(s) ?: 9) <= 1
}

object Osm {
    val STYLES = listOf("Jogar pelas alas", "Jogo de passe", "Contra-ataque", "Remate à vista", "Bola longa")
    val MARKING = listOf("À zona", "Homem-a-homem")
    val TACKLES = listOf("Cuidadoso", "Normal", "Agressivo", "Extremo")
    /** Avançados, na ordem do jogo. */
    val ATTACK = listOf("Atacar apenas", "Apoiar meio-campo", "Ajudar a defender")
    val MIDFIELD = listOf("Pressionar na frente", "Manter posições", "Ajudar a defesa")
    val DEFENSE = listOf("Defender atrás", "Defesas atacantes", "Apoiar meio-campo")

    /** Rótulo que o jogo mostra para cada faixa dos controles deslizantes (0-100). */
    fun pressureLabel(v: Int): String = band(v, "Não pressionar", "Ficar atrás", "Equilibrado", "Chegar perto do adversário", "Pressionar alto")
    fun mentalityLabel(v: Int): String = band(v, "Super defensivo", "Defensivo", "Neutro", "Ofensivo", "Tudo ao ataque")
    fun tempoLabel(v: Int): String = band(v, "Jogar atrás", "Construir de trás para a frente", "Fazer posse", "Passes rápidos", "Futebol ao primeiro toque")

    /** Zonas do jogo nos 3 controles: 0–20, 21–40, 41–60, 61–80 e 81–100 (o 20, 40, 60 e 80 fecham a zona de baixo). */
    fun zone(v: Int): Int { val x = v.coerceIn(0, 100); return if (x <= 20) 0 else ((x - 1) / 20).coerceAtMost(4) }
    fun zoneRange(v: Int): IntRange { val z = zone(v); return if (z == 0) 0..20 else (z * 20 + 1)..((z + 1) * 20) }

    private fun band(v: Int, vararg names: String): String = names[zone(v).coerceAtMost(names.size - 1)]

    fun style(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("alas") || n.contains("wing") -> "Jogar pelas alas"
            n.contains("passe") || n.contains("passing") || n.contains("pass game") -> "Jogo de passe"
            n.contains("contra") || n.contains("counter") -> "Contra-ataque"
            n.contains("remate") || n.contains("shoot") -> "Remate à vista"
            n.contains("bola") || n.contains("long") -> "Bola longa"
            else -> null
        }
    }

    fun marking(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("zona") -> "À zona"
            n.contains("individ") || n.contains("homem") || Regex("\\bman\\b").containsMatchIn(n) -> "Homem-a-homem"
            else -> null
        }
    }

    /**
     * Desarme permitido pelo árbitro: do Cuidadoso até o que o termômetro pede (azul até Extremo, verde até Agressivo,
     * amarelo até Normal, laranja/vermelho só Cuidadoso). Árbitro não lido: no máximo Normal.
     */
    fun allowedTackles(referee: String?): List<String> {
        val max = Referee.tackle(referee) ?: "Normal"
        val order = listOf("Cuidadoso", "Normal", "Agressivo", "Extremo")
        return order.subList(0, order.indexOf(max) + 1)
    }

    /** Rebaixa o desarme para o máximo que o árbitro permite. */
    fun clampTackle(t: String?, referee: String?): String {
        val v = tackle(t) ?: "Normal"
        val ok = allowedTackles(referee)
        return if (v in ok) v else ok.last()
    }

    fun tackle(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("cuidad") || n.contains("cautel") || n.contains("careful") -> "Cuidadoso"
            n.contains("extrem") || n.contains("imprud") || n.contains("reckless") -> "Extremo"
            n.contains("agress") || n.contains("aggress") -> "Agressivo"
            n.contains("normal") -> "Normal"
            else -> null
        }
    }

    fun attack(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("atacar") || n.contains("attack only") || n.contains("stay forward") -> "Atacar apenas"
            n.contains("meio") || n.contains("midfield") -> "Apoiar meio-campo"
            n.contains("defe") || n.contains("help") -> "Ajudar a defender"
            else -> null
        }
    }

    fun midfield(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("pression") || n.contains("press") -> "Pressionar na frente"
            n.contains("manter") || n.contains("position") || n.contains("hold") -> "Manter posições"
            n.contains("ajudar") || n.contains("defesa") || n.contains("protect") || n.contains("defen") -> "Ajudar a defesa"
            else -> null
        }
    }

    fun defense(s: String?): String? {
        val n = Txt.norm(s ?: "")
        return when {
            n.contains("atacante") || n.contains("lateral") || n.contains("attacking") || n.contains("full") || n.contains("wing back") -> "Defesas atacantes"
            n.contains("apoiar") || n.contains("meio") || n.contains("midfield") -> "Apoiar meio-campo"
            n.contains("defender") || n.contains("atras") || n.contains("deep") || n.contains("defend") || n.contains("stay back") -> "Defender atrás"
            else -> null
        }
    }
}

/** Mesmo jogador lido com nomes diferentes pelo OCR (para não virar dois jogadores no elenco). */
object SquadDedupe {
    data class P(val key: String, val name: String, val age: Int?, val strength: Int?, val cat: String?, val value: String?, val seen: Long)

    private fun garbled(name: String) = Regex("^[a-z][A-Z]").containsMatchIn(name) || Txt.letters(name) < 3

    /** Iguais, quase iguais, ou um é o outro com a inicial na frente ("jtimber" x "timber"). */
    fun similarNames(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 3 || b.length < 3) return false
        val s = if (a.length <= b.length) a else b
        val l = if (a.length <= b.length) b else a
        // nome curto lido cortado pelo OCR ("Fat" para "Fati", 25/11): 3 letras só valem como início/fim do outro, com 1 letra a mais
        if (s.length == 3) return l.length - s.length == 1 && (l.startsWith(s) || l.endsWith(s))
        if (l.length - s.length <= 2 && (l.endsWith(s) || l.startsWith(s))) return true
        return Txt.sim(a, b) >= 0.8
    }

    /**
     * Mesma idade e nome muito parecido (como antes), ou nome parecido + mesma força (diferença de até 2, por treino).
     * Força bem diferente nunca é o mesmo jogador (gêmeos com o mesmo sobrenome continuam separados).
     */
    fun samePlayer(k1: String, age1: Int?, str1: Int?, k2: String, age2: Int?, str2: Int?): Boolean {
        if (age1 == null || age2 == null || age1 != age2) return false
        if (str1 != null && str2 != null && kotlin.math.abs(str1 - str2) > 2) return false
        if (Txt.sim(k1, k2) >= 0.88) return true
        return str1 != null && str2 != null && similarNames(k1, k2)
    }

    /**
     * Fantasma de OCR: nome lido errado ("LaiaLal" para "Zalazar") que ficou no elenco com a força antiga. Mesma idade e
     * posição, força até 2 de diferença, nome ainda parecido, e o outro foi visto depois (o fantasma não reaparece mais).
     */
    fun ghosts(list: List<P>, gap: Long = 10 * 60_000L): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val dropped = HashSet<String>()
        for (a in list) for (b in list) {
            if (a.key == b.key || a.key in dropped || b.key in dropped) continue
            if (b.seen < a.seen + gap) continue // a é o mais antigo; b foi visto depois
            if (a.age == null || a.age != b.age || a.cat == null || a.cat != b.cat) continue
            if (a.strength == null || b.strength == null || kotlin.math.abs(a.strength - b.strength) > 2) continue
            if (Txt.sim(a.key, b.key) < 0.4) continue
            dropped.add(a.key)
            out.add(Pair(a.key, b.key))
        }
        return out
    }

    /** Pares (repetido, o que fica). Fica o nome legível; empate: o visto por último. */
    fun duplicates(list: List<P>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val dropped = HashSet<String>()
        for (i in list.indices) for (j in i + 1 until list.size) {
            val a = list[i]
            val b = list[j]
            if (a.key in dropped || b.key in dropped) continue
            if (a.cat != null && b.cat != null && a.cat != b.cat) continue
            if (!samePlayer(a.key, a.age, a.strength, b.key, b.age, b.strength)) continue
            val keepA = when {
                garbled(a.name) != garbled(b.name) -> !garbled(a.name)
                a.seen != b.seen -> a.seen > b.seen
                else -> a.name.length >= b.name.length
            }
            val (bad, keep) = if (keepA) Pair(b.key, a.key) else Pair(a.key, b.key)
            dropped.add(bad)
            out.add(Pair(bad, keep))
        }
        return out
    }
}

/**
 * Nome de jogador lido pelo OCR: tira textos de botões/rótulos do OSM que grudam no nome ("Atribuir número",
 * "MAIS EM BREVE", "JOGO RÁPIDO", "Ata", "189GOL") e recusa lixo ("MdLK", "AUUIKIIUIKUy", "ohl", "RAbdikhoikov").
 */
object PlayerName {
    private val PHRASES = listOf(
        Regex("atribuir\\s+n[uú]mero", RegexOption.IGNORE_CASE), Regex("mais\\s+em\\s+breve", RegexOption.IGNORE_CASE),
        Regex("jogo\\s+r[aá]pido", RegexOption.IGNORE_CASE), Regex("em\\s+breve", RegexOption.IGNORE_CASE)
    )
    private val LABELS = setOf("ata", "def", "med", "mei", "gr", "gol", "idade", "pos", "valor", "nota", "treinando", "fora", "condicao", "moral")

    private fun garbled(w: String): Boolean {
        val letters = w.filter { it.isLetter() }
        if (letters.length < 2) return false
        // maiúsculas depois de uma minúscula ("MdLK", "sARY") ou várias maiúsculas no meio ("AUUIKIIUIKUy")
        if (Regex("[a-z][A-Z]").findAll(letters).count() >= 1 && letters.drop(1).count { it.isUpperCase() } >= 2) return true
        if (letters.length >= 5 && letters.count { it.isUpperCase() } >= 3 && letters.any { it.isLowerCase() }) return true
        // duas maiúsculas e depois minúsculas, colado ("RAbdikhoikov")
        if (Regex("^[A-Z]{2}[a-z]{3,}").containsMatchIn(letters)) return true
        return false
    }

    /** Troca dígitos lidos no lugar de letras: 0→O/o, 8→B, 1→l, 5→S (maiúscula no começo da palavra ou depois de hífen/apóstrofo). */
    internal fun fixDigits(w: String): String {
        val sb = StringBuilder()
        for ((i, c) in w.withIndex()) {
            val start = i == 0 || w[i - 1] == '-' || w[i - 1] == '\'' || w[i - 1] == '’'
            sb.append(when (c) {
                '0' -> if (start) 'O' else 'o'
                '8' -> if (start) 'B' else 'e'
                '1' -> if (start) 'I' else 'l'
                '5' -> if (start) 'S' else 's'
                else -> c
            })
        }
        return sb.toString()
    }

    /** Nome limpo, ou null se o que sobrou não é um nome de jogador. */
    fun clean(raw: String, minLetters: Int = 3): String? {
        var t = raw.trim()
        for (p in PHRASES) t = p.replace(t, " ")
        val out = ArrayList<String>()
        for (w00 in t.split(Regex("\\s+")).filter { it.isNotBlank() }) {
            // Plantel (minLetters<3, linha com força e valor): o OCR troca letra por número ("8a" no lugar de "Ba", "Hudson-0doi" no lugar de "Hudson-Odoi")
            val w0 = if (minLetters < 3 && w00.any { it.isDigit() } && w00.count { it.isLetter() } >= 1 && w00.count { it.isDigit() } <= 2)
                fixDigits(w00) else w00
            // "189GOLAubameyang": número e rótulo em maiúsculas colados na frente do nome
            val w = Regex("^\\d+[A-Z]{2,}(?=[A-Z][a-z])").replace(w0, "")
            if (w.any { it.isDigit() }) continue
            val letters = w.filter { it.isLetter() }
            if (letters.isEmpty()) continue
            if (Txt.norm(w) in LABELS) continue
            // palavra inteira em maiúsculas (BREVE, JOGO, RAPIDO): é texto de botão, não sobrenome
            if (letters.length >= 3 && letters.all { it.isUpperCase() }) continue
            out.add(w)
        }
        if (out.isEmpty()) return null
        // apóstrofo/hífen separam partes do nome ("N'Guessan", "O'Neill", "Al-Hakim"): cada parte é testada sozinha ("NGuessan" colado parecia lixo de OCR)
        if (out.any { w -> w.split('\'', '’', '-').any { garbled(it) } }) return null
        val name = out.joinToString(" ")
        // todo nome do OSM tem pelo menos uma maiúscula ("de Paula" inclusive); "ohl" é pedaço de leitura
        if (Txt.letters(name) < minLetters || name.none { it.isUpperCase() }) return null
        return name
    }
}

/** Telas do fim da competição e da diretoria (resumo da época, classificação final, valor do plantel, direção). */
object SeasonScreens {
    private val WORDS = listOf(
        "a epoca acabou", "epoca acabou", "fim da epoca", "fim de epoca", "final da epoca", "classificacao final", "direcao",
        "diretoria", "administracao", "presidente", "demiss", "despedid", "objetivo da epoca", "lista de treinadores",
        "campeao da liga", "nova epoca", "proxima epoca", "esta liga termina", "promovid", "despromovid", "a gozar",
        "desiludido", "ultimo jogo ja foi realizado"
    )

    fun isSeasonScreen(fullText: String): Boolean {
        val t = Txt.norm(fullText)
        // cabeçalho do plantel ("Jogador estrela", "Melhor marcador", "Número 22 atribuído!") não é fim de época
        if (t.contains("jogador estrela") || t.contains("nota mais alta") || t.contains("atribuid")) return false
        return WORDS.any { t.contains(it) }
    }

    fun seasonOver(text: String): Boolean {
        val t = Txt.norm(text)
        return t.contains("epoca acabou") || t.contains("fim da epoca") || t.contains("classificacao final") ||
            t.contains("nova epoca") || t.contains("proxima epoca") || t.contains("esta liga termina") ||
            (t.contains("a gozar") && t.contains("jogadores"))
    }
}

/** Reconhece as telas do próprio OSM Coach (para nunca serem lidas como tela do jogo). */
object OwnApp {
    private val MARKS = listOf(
        "o numero na camisa e a forca do titular", "gerar tatica", "conferencia entre telas", "osm + captura", "completude:",
        "faltando — toque", "faltando - toque", "o que o app aprendeu", "previsao do jogo", "consultar a ia"
    )

    fun looksLikeApp(fullText: String): Boolean {
        val t = Txt.norm(fullText)
        if ((t.contains("sessoes") || t.contains("agenda")) && t.contains("ajustes") && t.contains("diretor")) return true
        return MARKS.count { t.contains(Txt.norm(it)) } >= 1
    }
}


/** Nível da barra "Preparação para o jogo" do pré-jogo (CRÍTICO, FRACO… BOM/BOA, EXCELENTE): 0 = pior, 4 = melhor. */
object PrepLevel {
    private val RANK = mapOf(
        "critico" to 0, "fraco" to 1, "fraca" to 1, "razoavel" to 2, "medio" to 2, "media" to 2, "regular" to 2,
        "bom" to 3, "boa" to 3, "otimo" to 4, "otima" to 4, "excelente" to 4, "perfeito" to 4, "perfeita" to 4, "maximo" to 4
    )

    fun rank(raw: String?): Int? = raw?.let { RANK[Txt.norm(it).trim()] }

    /** Texto como o jogo mostra (maiúsculas), só se for um nível conhecido. */
    fun canon(raw: String?): String? = raw?.trim()?.takeIf { rank(it) != null }?.uppercase()

    /** Falta fazer coisas na preparação (abaixo de "bom"): vale abrir a lista de afazeres. */
    fun low(raw: String?): Boolean = rank(raw)?.let { it <= 2 } == true
}

package com.osmaicoach.collector

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** Navegação pedida por uma notificação: abre o slot na aba certa. */
object Route {
    var slot by mutableIntStateOf(0)
    var tab by mutableIntStateOf(0)
    var nonce by mutableIntStateOf(0)
    /** Aba principal pedida (ex.: 1 = Agenda, pelo widget); -1 = nenhuma. */
    var main by mutableIntStateOf(-1)
    /** Filtro de Gráficos vindo da bolha (JSON do confronto atual) e o slot dele. */
    var chartFilter: String? = null
    var chartSlot = 0
    /** Partida a abrir em Resultados (toque num ponto de gráfico): slot + ID do Calendário (`mkey`). */
    var resultKey: String? = null
    var resultSlot = 0
}

/** O horário do jogo vem do card do calendário ("22:18"), que é o horário real da partida. */
object MatchClock {
    private val RX_TIME = Regex("^(\\d{1,2}):(\\d{2})$")
    private val RX_DATE = Regex("^(\\d{2})/(\\d{2})/(\\d{2})$")

    fun toMillis(date: String?, time: String, now: Long): Long? {
        val m = RX_TIME.find(time.trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return null
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        var dated = false
        if (date != null) {
            val d = RX_DATE.find(date.trim())
            if (d != null) {
                cal.set(2000 + d.groupValues[3].toInt(), d.groupValues[2].toInt() - 1, d.groupValues[1].toInt())
                dated = true
            }
        }
        cal.set(Calendar.HOUR_OF_DAY, h)
        cal.set(Calendar.MINUTE, min)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        var t = cal.timeInMillis
        // Sem data, o card mostra a hora do PRÓXIMO jogo (ainda sem placar): se essa hora já passou no momento da
        // leitura, o jogo é amanhã. (Antes: "hoje" até 12 h depois — fazia pedir resultado de jogo que não aconteceu.)
        if (!dated && t < now - 5L * 60000L) t += 24L * 3600000L
        return t
    }
}

object Notifier {
    const val CH_GAME = "jogos"
    const val CH_DIRECTOR = "diretor"
    const val CH_TIMER = "cronometros"
    const val CH_RULES = "regras_liga"
    private const val MIN = 60000L

    data class Alarm(val kind: String, val at: Long)

    /** Alarmes futuros para um jogo: tática (1 h antes), reanálise (20 min antes) e resultado (30 min depois). */
    fun alarms(nextAt: Long, now: Long, human: Boolean = false): List<Alarm> =
        listOf(Alarm("tactic", nextAt - 60 * MIN), Alarm("pre", nextAt - preLead(human) * MIN), Alarm("result", nextAt + 30 * MIN))
            .filter { it.at > now + 5000L }

    /** Minutos antes do jogo do aviso de reanálise: contra humano o mais perto possível (ele troca a tática até a última hora),
     *  ainda com tempo de reler a análise (~2 min), gerar (~1 min) e montar no OSM (~3 min). */
    fun preLead(human: Boolean): Long = if (human) 12L else 20L

    /** O lembrete de reserva (calendário) venceu: ainda faz sentido? Mesma partida (horário bate), ela não começou, e — no aviso da tática — a tática ainda falta. Só avisos de JOGO (g<slot>_pre/_tactic). */
    internal fun reserveOk(kind: String, nextAt: Long?, eventStart: Long, now: Long, human: Boolean, tacticReady: Boolean): Boolean {
        if (nextAt == null || now >= nextAt) return false
        val lead = if (kind == "tactic") 60L else preLead(human)
        val expected = nextAt - lead * MIN + Push.LATE_MS + CalendarSync.EXTRA_MS
        if (kotlin.math.abs(eventStart - expected) > Push.TOLERANCE_MS) return false
        if (kind == "tactic" && tacticReady) return false
        return true
    }

    suspend fun reserveStillValid(ctx: Context, seq: String, eventStart: Long, now: Long): Boolean {
        val m = Regex("^g(\\d)_(pre|tactic)$").find(seq) ?: return true   // avisos de treino/obra e o teste não mudam
        val slot = m.groupValues[1].toInt(); val kind = m.groupValues[2]
        if (!enabled(ctx, kind)) return false
        val repo = Repo(ctx)
        val f = repo.fieldMap(slot)
        val nextAt = (runCatching { repo.syncRound(slot, now).at }.getOrNull() ?: f[K.MATCH_AT]?.value?.toLongOrNull())
            ?.takeIf { !Fixtures.seasonEnded(f, repo.dao.matchesOf(slot), now) }
        return reserveOk(kind, nextAt, eventStart, now, f[K.RIVAL_HUMAN]?.value == "Sim", kind == "tactic" && Director.tacticReady(repo, slot))
    }

    /** Já está dentro da janela do aviso (e o jogo ainda não começou)? Então o aviso sai agora. */
    fun dueNow(nextAt: Long, now: Long, human: Boolean = false): Boolean = now >= nextAt - preLead(human) * MIN && now < nextAt - MIN

    fun enabled(ctx: Context, key: String): Boolean = Settings.get(ctx, "notif_$key", "1") == "1"

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val game = NotificationChannel(CH_GAME, "Lembretes de jogo", NotificationManager.IMPORTANCE_HIGH)
        game.description = "20 minutos antes de cada jogo, tática pendente e resultado"
        val dir = NotificationChannel(CH_DIRECTOR, "Alertas do diretor", NotificationManager.IMPORTANCE_DEFAULT)
        dir.description = "Treino livre, preço do mercado, estádio e meta da temporada"
        val tm = NotificationChannel(CH_TIMER, "Treinos e estádio", NotificationManager.IMPORTANCE_HIGH)
        tm.description = "Quando um treino ou uma obra do estádio termina"
        // regra da liga estourando: som de ALARME + vibração forte (o usuário perdeu 2 craques por um aviso mudo)
        val rules = NotificationChannel(CH_RULES, "Regras da liga (urgente)", NotificationManager.IMPORTANCE_HIGH)
        rules.description = "Alerta com som e vibração quando um jogador treinando vai estourar o limite da liga"
        rules.enableVibration(true); rules.vibrationPattern = longArrayOf(0, 600, 250, 600, 250, 900)
        rules.setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build())
        nm.createNotificationChannel(rules)
        nm.createNotificationChannel(game)
        nm.createNotificationChannel(dir)
        nm.createNotificationChannel(tm)
    }

    private fun code(slot: Int, kind: String): Int =
        slot * 10 + (if (kind == "pre") 1 else if (kind == "tactic") 2 else if (kind == "test") 4 else 3)

    /** Últimos eventos de aviso (alarme recebido, notificação enviada ou bloqueada): mostra onde o aviso se perdeu. */
    fun logFire(ctx: Context, text: String) {
        val now = java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val old = prefs(ctx).getString("fire_log", "").orEmpty().split("\n").filter { it.isNotBlank() }
        prefs(ctx).edit().putString("fire_log", (listOf("$now $text") + old).take(6).joinToString("\n")).apply()
    }

    fun fireLog(ctx: Context): List<String> = prefs(ctx).getString("fire_log", "").orEmpty().split("\n").filter { it.isNotBlank() }

    /** Teste real: agenda um aviso para daqui a 1 minuto (feche o app e espere). */
    fun testLater(ctx: Context) {
        ensureChannels(ctx)
        logFire(ctx, "teste agendado para daqui a 1 min")
        setAlarm(ctx, ctx.getSystemService(AlarmManager::class.java), 0, "test", System.currentTimeMillis() + 60000L)
    }

    private fun pending(ctx: Context, slot: Int, kind: String): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, code(slot, kind), Intent(ctx, NotifyReceiver::class.java).putExtra("kind", kind).putExtra("slot", slot),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /**
     * O alarme ainda existe no Android? Se o sistema limpou o app (ex.: ASUS ao deslizar o app para fora dos
     * recentes, "Forçar parada"), os alarmes somem mas as preferências diziam que estavam marcados — e nunca
     * eram refeitos. Agora confere de verdade antes de pular.
     */
    private fun exists(ctx: Context, code: Int, kind: String, slot: Int): Boolean =
        PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, NotifyReceiver::class.java).putExtra("kind", kind).putExtra("slot", slot),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null

    private fun timerCode(slot: Int, key: String): Int = 5000 + slot * 20 + Timers.KEYS.indexOf(key).coerceAtLeast(0)

    private fun timerPending(ctx: Context, slot: Int, key: String): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, timerCode(slot, key),
            Intent(ctx, NotifyReceiver::class.java).putExtra("kind", "timer").putExtra("slot", slot).putExtra("key", key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** Um alarme para o fim de cada treino/obra de cada slot; os que acabaram ou sumiram são cancelados. */
    suspend fun scheduleTimers(ctx: Context): List<Push.Item> {
        ensureChannels(ctx)
        val items = ArrayList<Push.Item>()
        val repo = Repo(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        val on = enabled(ctx, "timers")
        val p = prefs(ctx)
        for (slot in 0..4) {
            val list = repo.timers(slot).associateBy { it.key }
            val sf = repo.fieldMap(slot)
            val teamName = sf[K.TEAM]?.value ?: sf[K.HUB_TITLE]?.value ?: "Slot $slot"
            for (key in Timers.KEYS) {
                val e = list[key]
                val pk = "timer_${slot}_$key"
                if (e == null || !on) {
                    if (p.contains(pk)) { am.cancel(timerPending(ctx, slot, key)); p.edit().remove(pk).apply() }
                    continue
                }
                if (e.at <= now) {
                    // terminou enquanto o celular estava desligado/o alarme sumiu: avisa agora
                    if (p.getLong(pk, -1L) != -2L) { fireTimer(ctx, slot, key); p.edit().putLong(pk, -2L).apply() }
                    continue
                }
                val (ptitle, ptext) = timerText(slot, e, teamName)
                items.add(Push.Item("t${slot}_$key", e.at, ptitle, ptext))
                val stored = p.getLong(pk, -1L)
                val alive = PendingIntent.getBroadcast(
                    ctx, timerCode(slot, key),
                    Intent(ctx, NotifyReceiver::class.java).putExtra("kind", "timer").putExtra("slot", slot).putExtra("key", key),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                ) != null
                if (!alive || kotlin.math.abs(stored - e.at) > MIN) {
                    setAlarmPi(ctx, am, timerPending(ctx, slot, key), e.at, slot)
                    p.edit().putLong(pk, e.at).apply()
                }
            }
        }
        return items
    }

    /** Aviso de fim do treino/obra; o cronômetro sai da lista (a próxima leitura da tela traz o novo). */
    suspend fun fireTimer(ctx: Context, slot: Int, key: String) {
        val repo = Repo(ctx)
        val e = repo.timers(slot).firstOrNull { it.key == key } ?: return
        if (e.at > System.currentTimeMillis() + MIN) return
        if (e.fired) return   // já avisou; o cronômetro continua na Agenda até a tela ser lida de novo
        repo.markTimerFired(slot, key)
        if (!enabled(ctx, "timers") || !canPost(ctx)) return
        ensureChannels(ctx)
        val f = repo.fieldMap(slot)
        val team = f[K.TEAM]?.value ?: f[K.HUB_TITLE]?.value ?: "Slot $slot"
        val (title, text) = timerText(slot, e, team)
        post(ctx, CH_TIMER, timerCode(slot, key), title, text, if (e.mission) 0 else slot, if (e.mission) 0 else if (e.scout) 6 else 5, true)
        runCatching { Push.cancel(ctx, "t${slot}_$key") }
        runCatching { CalendarSync.cancel(ctx, "t${slot}_$key") }
    }

    /** Título e texto do aviso de fim de treino/obra/olheiro/missões (o mesmo no alarme local e na nuvem). */
    private fun timerText(slot: Int, e: Timers.Entry, team: String): Pair<String, String> {
        val label = e.label.substringAfter(": ")
        return when {
            e.mission -> Pair(
                if (e.key == "mission_week") "🎯 A semana de missões reiniciou" else "🎯 Novas missões disponíveis",
                "Abra o OSM → Missões: elas dão Boss Coins e renovam sozinhas."
            )
            e.doctor -> Pair("🩹 S$slot • O tratamento do médico terminou", "$team: abra o OSM → Médico e veja se o jogador foi liberado.")
            e.lawyer -> Pair("⚖ S$slot • O recurso do advogado terminou", "$team: abra o OSM → Advogado e veja se o jogador foi liberado.")
            e.scout -> Pair("🔎 S$slot • O olheiro voltou", "$team: abra o OSM → Olheiro e veja os jogadores que ele encontrou.")
            e.training -> Pair("🏋 S$slot • Treino terminou: $label", "$team: abra o OSM, reclame o treino e coloque outro jogador para não perder tempo de treino.")
            else -> Pair("🏟 S$slot • Obra do estádio terminou: $label", "$team: abra o OSM, conclua o melhoramento e veja se já dá para começar o próximo.")
        }
    }

    /** O Android deixa este app agendar alarmes no minuto exato? (Android 12: permissão "Alarmes e lembretes".) */
    fun canExact(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /**
     * Alarme tipo despertador: dispara no minuto certo mesmo com o app fechado e o celular em economia de
     * bateria (o Android não adia esse tipo). Sem permissão de alarme exato, cai para o modo comum.
     */
    private fun setAlarm(ctx: Context, am: AlarmManager, slot: Int, kind: String, at: Long) =
        setAlarmPi(ctx, am, pending(ctx, slot, kind), at, slot, 7000 + code(slot, kind))

    private fun setAlarmPi(ctx: Context, am: AlarmManager, pi: PendingIntent, at: Long, slot: Int, showCode: Int = 7900 + slot) {
        try {
            if (canExact(ctx)) {
                val show = PendingIntent.getActivity(
                    ctx, showCode, Intent(ctx, MainActivity::class.java).putExtra("slot", slot).putExtra("tab", 4),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /**
     * Verificação periódica (≈ a cada hora), com o app fechado: rearma os lembretes, dispara o aviso de
     * 20 min se a janela já chegou e manda o resumo do diretor quando há novidade.
     */
    private fun armTick(ctx: Context, am: AlarmManager) {
        val pi = PendingIntent.getBroadcast(
            ctx, 9001, Intent(ctx, NotifyReceiver::class.java).putExtra("kind", "tick").putExtra("slot", 0),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR, AlarmManager.INTERVAL_HOUR, pi)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("notifier", Context.MODE_PRIVATE)

    /** Um registro por slot (o jogo do último aviso "pre"), em vez de uma chave nova a cada jogo. */
    private fun firedKey(slot: Int) = "fired_pre_$slot"

    /**
     * Recalcula os alarmes de cada slot a partir do horário do jogo guardado (calendário).
     * [force]: o Android apaga os alarmes ao reiniciar o celular, mas as preferências continuam dizendo
     * que eles existem; depois do boot é preciso armar tudo de novo.
     */
    suspend fun reschedule(ctx: Context, force: Boolean = false) {
        ensureChannels(ctx)
        val repo = Repo(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        val tickAlive = PendingIntent.getBroadcast(
            ctx, 9001, Intent(ctx, NotifyReceiver::class.java).putExtra("kind", "tick").putExtra("slot", 0),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null
        if (force || !tickAlive || !p.getBoolean("tick_armed", false)) {
            armTick(ctx, am)
            p.edit().putBoolean("tick_armed", true).apply()
        }
        // Limpa as chaves "fired_<slot>_<minuto>_pre" da versão anterior (uma por jogo, nunca apagadas).
        val legacy = p.all.keys.filter { it.startsWith("fired_") && !it.startsWith("fired_pre_") }
        if (legacy.isNotEmpty()) {
            val e = p.edit()
            legacy.forEach { e.remove(it) }
            e.apply()
        }
        val gameItems = ArrayList<Push.Item>()
        for (slot in 1..4) {
            val nextAt = (try { repo.syncRound(slot, now).at } catch (e: Exception) { repo.fieldMap(slot)[K.MATCH_AT]?.value?.toLongOrNull() })
                // competição encerrada: não há jogo para avisar
                ?.takeIf { !Fixtures.seasonEnded(repo.fieldMap(slot), repo.dao.matchesOf(slot), now) }
            val human = repo.fieldMap(slot)[K.RIVAL_HUMAN]?.value == "Sim"
            val wanted = if (nextAt == null) emptyList() else alarms(nextAt, now, human)
            if (nextAt != null) {
                // reserva na nuvem (ntfy) dos avisos de jogo
                val pf = repo.fieldMap(slot)
                val head = "S$slot • ${pf[K.TEAM]?.value ?: pf[K.HUB_TITLE]?.value ?: "Slot $slot"} vs ${pf[K.RIVAL_TEAM]?.value ?: "adversário"}"
                for (a in wanted) {
                    if (!enabled(ctx, a.kind)) continue
                    if (a.kind == "pre") gameItems.add(Push.Item("g${slot}_pre", a.at, "⚽ Faltam ${preLead(human)} min: $head", if (human) "Rival HUMANO: abra a Análise do rival agora (ele pode ter trocado a tática), gere a tática de novo se mudou e monte no OSM." else "Abra o OSM e passe pelo Pré-jogo e pela análise do rival para o app reler os dados e revisar a tática."))
                    else if (a.kind == "tactic" && !tacticReady(repo, slot, pf)) gameItems.add(Push.Item("g${slot}_tactic", a.at, "🧠 Falta a tática: $head", "O jogo é em cerca de 1 hora e a tática desta rodada ainda não foi gerada."))
                }
            }
            for (kind in listOf("tactic", "pre", "result")) {
                val key = "alarm_${slot}_$kind"
                val at = wanted.firstOrNull { it.kind == kind }?.at
                val on = enabled(ctx, kind)
                if (at == null || !on) {
                    if (p.contains(key)) {
                        am.cancel(pending(ctx, slot, kind))
                        p.edit().remove(key).apply()
                    }
                    continue
                }
                val stored = p.getLong(key, -1L)
                if (force || stored < 0L || kotlin.math.abs(stored - at) > 2 * MIN || !exists(ctx, code(slot, kind), kind, slot)) {
                    setAlarm(ctx, am, slot, kind, at)
                    p.edit().putLong(key, at).apply()
                }
            }
            if (nextAt != null && enabled(ctx, "pre") && dueNow(nextAt, now, human)) {
                if (p.getLong(firedKey(slot), -1L) != nextAt / MIN) fire(ctx, "pre", slot)
            }
        }
        val timerItems = runCatching { scheduleTimers(ctx) }.getOrNull()
        // só sincroniza com o servidor se a lista de cronômetros foi lida direito (senão apagaria avisos válidos)
        if (timerItems != null) {
            runCatching { Push.sync(ctx, gameItems + timerItems) }
            runCatching { CalendarSync.sync(ctx, gameItems + timerItems) }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun tacticReady(repo: Repo, slot: Int, f: Map<String, StoredField>): Boolean = Director.tacticReady(repo, slot)

    suspend fun fire(ctx: Context, kind: String, slot: Int) {
        if (!canPost(ctx)) return
        if (kind == "test") {
            ensureChannels(ctx)
            post(ctx, CH_GAME, 991, "✅ Aviso com o app fechado funcionando", "Os lembretes de jogo vão chegar mesmo com o OSM AI Coach fechado.", 0, 0, false)
            return
        }
        ensureChannels(ctx)
        val repo = Repo(ctx)
        val clk = try { repo.syncRound(slot) } catch (e: Exception) { null }
        val f = repo.fieldMap(slot)
        val team = f[K.TEAM]?.value ?: f[K.HUB_TITLE]?.value ?: "Slot $slot"
        val rival = f[K.RIVAL_TEAM]?.value ?: "adversário"
        val nextAt = f[K.MATCH_AT]?.value?.toLongOrNull()
        val now = System.currentTimeMillis()
        val head = "S$slot • $team vs $rival"
        if (kind == "pre") {
            if (!enabled(ctx, "pre")) return
            if (nextAt != null) prefs(ctx).edit().putLong(firedKey(slot), nextAt / MIN).apply()
            runCatching { Push.cancel(ctx, "g${slot}_pre") }
            runCatching { CalendarSync.cancel(ctx, "g${slot}_pre") }
            val mins = if (nextAt != null) ((nextAt - now) / MIN).coerceAtLeast(0L).toString() else "~20"
            val (sw, chk) = try { repo.rivalSwitches(slot) } catch (e: Exception) { Pair(0, 0) }
            runCatching { FinalCheck.state(repo, slot, now) }   // guarda a leitura do rival agora para comparar com o Relatório
            val extra = if (sw > 0) " ⚠ Este usuário já trocou a tática na última hora ($sw de $chk): releia a análise dele AGORA e gere de novo." else ""
            post(
                ctx, CH_GAME, slot * 10 + 1, "⚽ Faltam $mins min: $head",
                (if (f[K.RIVAL_HUMAN]?.value == "Sim") "Rival HUMANO: abra a Análise do rival agora (ele pode ter trocado a tática), gere a tática de novo se mudou e monte no OSM antes do jogo."
                else "Abra o OSM e passe pelo Pré-jogo e pela análise do rival para o app reler os dados (rival humano pode mudar a tática) e revisar a tática.") + extra,
                slot, 4, true, confirmTactic = f[K.RIVAL_HUMAN]?.value == "Sim" && repo.dao.plan(slot, "tactic") != null
            )
        } else if (kind == "tactic") {
            if (!enabled(ctx, "tactic") || tacticReady(repo, slot, f)) return
            runCatching { Push.cancel(ctx, "g${slot}_tactic") }
            runCatching { CalendarSync.cancel(ctx, "g${slot}_tactic") }
            post(ctx, CH_GAME, slot * 10 + 2, "🧠 Falta a tática: $head", "O jogo é em cerca de 1 hora e a tática desta rodada ainda não foi gerada. Toque para gerar.", slot, 4, false)
        } else if (kind == "result") {
            if (!enabled(ctx, "result")) return
            // mesma regra da tela Hoje: só o jogo que já passou do horário e ainda não tem placar
            val pending = Fixtures.resultDue(repo.dao.matchesOf(slot), repo.scoredRounds(slot), now, clk?.round, clk?.at)
            if (pending == null) return
            post(
                ctx, CH_GAME, slot * 10 + 3, "📊 Registre o resultado: $head",
                "O jogo já deve ter terminado. Abra a análise do jogo no OSM (o app lê sozinho) ou registre o placar na aba Resultado para a IA aprender.",
                slot, 5, true, confirmTactic = f[K.RIVAL_HUMAN]?.value == "Sim" && repo.dao.plan(slot, "tactic") != null
            )
        }
    }

    /**
     * 3.2: evento "Loucura de transferências" ativo (calendário da comunidade, kind TRANSFER): 1 aviso por dia com o que vender em cada slot e o preço a pedir
     * (excesso do MarketEngine + revendas compradas). Só marca o dia depois de postar; tenta de novo a cada 30 min se ainda não havia nada para listar.
     */
    suspend fun transferEvent(ctx: Context) {
        if (!enabled(ctx, "director") || !canPost(ctx)) return
        val now = System.currentTimeMillis()
        val p = prefs(ctx)
        if (now - p.getLong("xfer_try", 0L) < 30 * MIN) return
        val repo = Repo(ctx)
        val ev = OsmEvents.active(OsmEvents.parse(repo.dao.plan(0, "events")?.json), now).firstOrNull { it.kind == OsmEvents.Kind.TRANSFER } ?: return
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(now))
        if (p.getString("xfer_day", "") == day) return
        p.edit().putLong("xfer_try", now).apply()
        ensureChannels(ctx)
        var posted = 0
        for (slot in 1..4) {
            val f = repo.fieldMap(slot)
            val st = f[K.SLOT_STATE]?.value
            if ((st != null && st != "ativo") || f[K.TEAM] == null) continue
            val lines = runCatching { Resale.transferLines(repo, slot) }.getOrDefault(emptyList())
            if (lines.isEmpty()) continue
            post(ctx, CH_GAME, 9100 + slot, "💰 ${ev.name}: venda no S$slot (${f[K.TEAM]?.value})",
                Resale.transferText(lines) + "\nA CPU paga o máximo hoje: liste até 6 e reponha quando vender. Nunca use venda instantânea (gasta Boss Coins).", slot, 6, false)
            posted++
        }
        if (posted > 0) { p.edit().putString("xfer_day", day).apply(); logFire(ctx, "evento de transferências: $posted aviso(s) enviado(s)") }
    }

    /** Resumo do diretor ao fim da leitura: só avisa se houver novidade desde o último aviso. */
    suspend fun directorSummary(ctx: Context) {
        if (!enabled(ctx, "director") || !canPost(ctx)) return
        val repo = Repo(ctx)
        val lines = ArrayList<String>()
        for (slot in 1..4) {
            val f = repo.fieldMap(slot)
            val plan = Director.marketPlan(repo, slot)
            if (plan != null) {
                val free = 5 - plan.trainingActive
                if (free > 0 && plan.train.isNotEmpty()) lines.add("S$slot: $free treino(s) livre(s)")
            }
            runCatching {
                val st = f[K.SLOT_STATE]?.value
                if ((st == null || st == "ativo") && f[K.TEAM] != null) {
                    Hints.needsFor(repo, slot, null, true).filter { it.urgency >= 2 }.take(2).forEach { n ->
                        lines.add("S$slot: atualize ${Fresh.NAME[n.type] ?: n.type.name} (${n.reason})")
                    }
                }
            }
            lines.addAll(Director.priceDrops(repo, slot))
            val sp = Director.stadiumPlan(f)
            if (sp != null && sp.contains("cabe no caixa")) lines.add("S$slot: um melhoramento do estádio cabe no caixa")
            val gp = f[K.MY_OBJECTIVE]?.value?.toIntOrNull()
            val np = f[K.LEAGUE_POS]?.value?.toIntOrNull()
            if (gp != null && np != null && np > gp) lines.add("S$slot: fora da meta (top $gp, hoje ${np}º)")
        }
        if (lines.isEmpty()) return
        val hash = lines.joinToString("|").hashCode().toString()
        if (prefs(ctx).getString("director_hash", "") == hash) return
        prefs(ctx).edit().putString("director_hash", hash).apply()
        ensureChannels(ctx)
        post(ctx, CH_DIRECTOR, 900, "🧠 Diretor: ${lines.size} aviso(s)", lines.joinToString("\n"), 0, 0, false)
    }

    fun test(ctx: Context) {
        ensureChannels(ctx)
        post(ctx, CH_GAME, 990, "✅ Notificações funcionando", "Você receberá o aviso 20 minutos antes de cada jogo para reler o pré-jogo e a análise do rival.", 0, 0, false)
    }

    /** Regra da liga estourando (🚫): notificação com som de alarme + vibração, abre a aba Tática do slot. */
    fun ruleAlert(ctx: Context, slot: Int, title: String, text: String): Boolean {
        ensureChannels(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // canal ou notificações bloqueados: nada toca, então NÃO se pode registrar como enviado
        if (nm == null || !nm.areNotificationsEnabled() || nm.getNotificationChannel(CH_RULES)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        post(ctx, CH_RULES, 9000 + slot, "🚨 S$slot: " + title.removePrefix("🚫 REGRA DA LIGA — ").take(70), text, slot, 4, true)
        runCatching {
            @Suppress("DEPRECATION")
            val v = ctx.getSystemService(android.os.Vibrator::class.java)
            v?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 600, 250, 600, 250, 900), -1))
        }
        return true
    }

    /** O rival mudou algo depois da tática gerada: abre direto na aba Tática do slot. */
    fun rivalChanged(ctx: Context, slot: Int, rival: String, changes: List<RivalWatch.Change>) {
        val body = changes.take(3).joinToString("\n") { "• " + it.label + ": " + it.from + " → " + it.to + " — " + it.why } +
            "\nToque para gerar uma nova tática."
        post(ctx, CH_GAME, slot * 10 + 6, "⚠ S$slot: $rival mudou a tática", body, slot, 4, false)
    }

    /** Aviso do calendário que venceu sem o alarme local ter tocado (o celular matou o app). */
    fun postCalendarReminder(ctx: Context, seq: String, title: String, text: String) {
        ensureChannels(ctx)
        logFire(ctx, "calendário avisou: " + title.take(40))
        val slot = Regex("^[tg](\\d)_").find(seq)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        post(ctx, CH_TIMER, 7000 + (seq.hashCode() and 0xFFF), title, text, slot, if (seq.startsWith("g")) 4 else 5, true)
    }

    private fun post(ctx: Context, channel: String, id: Int, title: String, text: String, slot: Int, tab: Int, withOsm: Boolean, confirmTactic: Boolean = false) {
        if (!canPost(ctx)) { logFire(ctx, "bloqueado: sem permissão de notificação"); return }
        val nmg = ctx.getSystemService(NotificationManager::class.java)
        if (!nmg.areNotificationsEnabled()) { logFire(ctx, "bloqueado: notificações do app desligadas no Android"); return }
        if (nmg.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) { logFire(ctx, "bloqueado: canal de aviso desligado no Android"); return }
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("slot", slot).putExtra("tab", tab)
        val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (withOsm) {
            val osm = ctx.packageManager.getLaunchIntentForPackage(OSM_PACKAGE)
            if (osm != null) {
                val opi = PendingIntent.getActivity(ctx, id + 5000, osm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_notify), "Abrir OSM", opi).build())
            }
        }
        if (confirmTactic) {
            // 1 toque: "Joguei a sugerida inteira" confirma sem abrir o app; "Mudei algo" abre a tabela Campo|Sugerida|Jogada (aba Tática = 3)
            val yes = Intent(ctx, NotifyReceiver::class.java).putExtra("kind", "confirm").putExtra("slot", slot).putExtra("nid", id)
            val ypi = PendingIntent.getBroadcast(ctx, id + 6000, yes, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_notify), "Joguei a sugerida inteira", ypi).build())
            val no = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("slot", slot).putExtra("tab", 4).putExtra("confirmTactic", true)
            val npi = PendingIntent.getActivity(ctx, id + 7000, no, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_notify), "Mudei algo", npi).build())
        }
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(id, b.build())
            logFire(ctx, "notificação enviada: " + title.take(40))
        } catch (e: Exception) {
            logFire(ctx, "erro ao notificar: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

class NotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Health.install(app)
        val kind = intent.getStringExtra("kind") ?: ""
        val slot = intent.getIntExtra("slot", 0)
        if (kind != "tick") Notifier.logFire(app, "alarme recebido: $kind" + (if (slot > 0) " S$slot" else ""))
        AppScope.scope.launch(Dispatchers.IO) {
            try {
                if (kind == "tick") {
                    EventsRefresh.ifStale(app)
                    Notifier.reschedule(app)
                    Notifier.directorSummary(app)
                    Notifier.transferEvent(app)
                } else if (kind == "confirm") {
                    val msg = PlayedTactic.confirmSuggested(Repo(app), slot)
                    UiBus.bump()
                    val nid = intent.getIntExtra("nid", 0)
                    runCatching { app.getSystemService(android.app.NotificationManager::class.java).cancel(nid) }
                    withContext(Dispatchers.Main) { android.widget.Toast.makeText(app, msg, android.widget.Toast.LENGTH_LONG).show() }
                } else if (kind == "timer") {
                    Notifier.fireTimer(app, slot, intent.getStringExtra("key") ?: "")
                    Notifier.reschedule(app)
                } else {
                    Notifier.fire(app, kind, slot)
                    Notifier.reschedule(app)
                }
            } catch (e: Exception) {
                Diag.lastError = "Notificação: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Reagenda os lembretes depois de reiniciar o celular ou atualizar o app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // só reage às ações do sistema declaradas no manifesto (um intent forjado sem ação não reagenda nada)
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        val pending = goAsync()
        val app = context.applicationContext
        AppScope.scope.launch(Dispatchers.IO) {
            try {
                Notifier.reschedule(app, force = true)
                KeepAliveService.start(app)
            } catch (e: Exception) {
                Diag.lastError = "Notificação: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Recebe o aviso do sistema de agenda (EVENT_REMINDER) e notifica os lembretes do app que venceram. */
class CalendarReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Health.install(app)
        AppScope.scope.launch(Dispatchers.IO) {
            try {
                CalendarSync.onReminder(app)
            } catch (e: Exception) {
                Diag.lastError = "Lembrete do calendário: " + (e.message ?: e.javaClass.simpleName)
            } finally {
                pending.finish()
            }
        }
    }
}

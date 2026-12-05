package com.osmaicoach.collector

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Busca semanal de dicas pelo WorkManager: UM trabalho único (`tips_weekly`), só com rede, backoff exponencial, sem alarme exato e sem notificação.
 * A janela de 7 dias e a varredura completa (cursor) continuam em [TipsWeekly] (`nextAt`/`cursor`/`swept`): o Worker só acorda e pergunta se é hora.
 * Falha de rede = tenta de novo pelo backoff; a base antiga fica.
 */
class TipsWork(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = runCatching {
        val r = TipsWeekly.run(Repo(applicationContext), force = false)
        Diag.log("Dicas semanais (WorkManager): " + r.message)
        // as outras duas fontes de aprendizado também acordam aqui (cada uma com a sua janela própria: Base Web 7 dias, modelo da comunidade 24 h), sem depender de abrir o app
        runCatching { WebKnow.refreshIfStale(applicationContext) }
        runCatching { MetaRefresh.refreshIfStale(applicationContext) }
        if (r.ran && r.message.startsWith("Não foi possível verificar")) Result.retry() else Result.success()
    }.getOrElse { Result.retry() }

    companion object {
        const val NAME = "tips_weekly"
        /** Agenda (idempotente: KEEP mantém o trabalho já agendado, não duplica). */
        fun schedule(ctx: Context) = runCatching {
            val req = PeriodicWorkRequestBuilder<TipsWork>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx.applicationContext).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

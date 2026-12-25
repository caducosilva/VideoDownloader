package com.abobi.video.downloader.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abobi.video.downloader.webui.DownloadEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Agendamento durável da fila. O WorkManager (JobScheduler por baixo) sobrevive a reinício
 * do celular, mas NÃO garante execução imediata: o Android pode adiar por Doze, bucket de
 * espera do app e cotas (no Android 16 workers longos consomem a cota de jobs). Por isso o
 * envio imediato é feito pelo próprio processo ([SyncEngine.kick]); estes trabalhos são a
 * rede de segurança para quando o processo morre ou a rede volta depois.
 */
object SyncScheduler {
    private const val UNIQUE_PERIODIC = "sync-periodic"
    private const val UNIQUE_NOW = "sync-now"
    private const val UNIQUE_RETRY = "sync-retry"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Ciclo de segurança a cada 15 min (mínimo do WorkManager), só com rede. */
    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Seguro contra morte do processo: roda assim que o sistema permitir, com rede. */
    fun enqueueInsurance(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Quando o serviço em primeiro plano foi recusado (app em segundo plano), pede execução
     * acelerada: o sistema a trata como trabalho do usuário e permite subir o serviço.
     * Sem cota, cai para trabalho comum.
     */
    fun enqueueExpedited(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /** Nova tentativa para quando os itens com espera ficarem prontos. */
    fun scheduleRetry(context: Context, atMs: Long) {
        val delay = (atMs - System.currentTimeMillis()).coerceAtLeast(5_000L)
        val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_RETRY, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancelAll(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(UNIQUE_PERIODIC)
        wm.cancelUniqueWork(UNIQUE_NOW)
        wm.cancelUniqueWork(UNIQUE_RETRY)
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    /** Usado pelo WorkManager para o trabalho acelerado no Android 11 ou anterior. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = SyncNotifications.progress(applicationContext, "Baixando e enviando...")
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(SyncNotifications.ID_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(SyncNotifications.ID_PROGRESS, notification)
        }
    }

    override suspend fun doWork(): Result {
        SyncEngine.init(applicationContext)
        // Em paralelo: baixar a atualização não pode segurar a fila.
        val update = CoroutineScope(Dispatchers.IO).launch {
            runCatching { com.abobi.video.downloader.update.AppUpdate.onBackground(applicationContext) }
        }
        // Tenta passar de 10 min (limite de jobs comuns). Em segundo plano o Android pode negar.
        runCatching { setForeground(getForegroundInfo()) }
        DownloadEngine.get(applicationContext).startQueue()?.join()
        SyncEngine.autoPair()
        if (!SyncEngine.settings.enabled) {
            update.join()
            return Result.success()
        }
        SyncEngine.reconcile(includeOld = false)
        SyncEngine.requestDrain().await()
        update.join()
        return Result.success()
    }
}

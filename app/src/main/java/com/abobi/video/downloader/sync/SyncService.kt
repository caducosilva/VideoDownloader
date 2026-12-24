package com.abobi.video.downloader.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.abobi.video.downloader.R
import com.abobi.video.downloader.webui.WebUiActivity

object SyncNotifications {
    const val CHANNEL_PROGRESS = "sync_progress"
    const val CHANNEL_ALERT = "sync_alert"
    const val ID_PROGRESS = 4101
    const val ID_ALERT = 4102

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Envio ao servidor", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Progresso do envio dos downloads para o servidor doméstico" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT, "Avisos do servidor", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Pareamento expirado ou arquivos que o servidor recusou" }
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, WebUiActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun progress(context: Context, text: String, sent: Long = 0, total: Long = 0): Notification {
        ensureChannels(context)
        val b = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_seal)
            .setContentTitle("Video Downloader")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
        if (total > 0) b.setProgress(100, ((sent * 100) / total).toInt().coerceIn(0, 100), false)
        else b.setProgress(0, 0, true)
        return b.build()
    }

    fun alert(context: Context, title: String, text: String) {
        ensureChannels(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat_seal)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ID_ALERT, n) }
    }

    fun clearAlert(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(ID_ALERT) }
    }

    fun updateProgress(context: Context, text: String, sent: Long, total: Long) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(ID_PROGRESS, progress(context, text, sent, total))
        }
    }
}

/**
 * Serviço em primeiro plano (dataSync) que mantém o processo vivo enquanto a fila de envio
 * é esvaziada. O Android 15 limita serviços dataSync a 6 h por 24 h em segundo plano e chama
 * [onTimeout]; nesse caso o serviço para e o WorkManager continua a fila em ciclos curtos.
 */
class SyncService : Service() {

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        if (stopRequested) stopSelf()
        return START_NOT_STICKY
    }

    private fun promote() {
        val notification = SyncNotifications.progress(this, "Baixando e enviando ao servidor...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(SyncNotifications.ID_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(SyncNotifications.ID_PROGRESS, notification)
        }
    }

    /** Android 15+: o limite de 6 h do dataSync venceu. Parar em poucos segundos evita ANR. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "timeout do serviço dataSync (tipo $fgsType); o WorkManager assume a fila")
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        runCatching {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SyncService"

        @Volatile private var instance: SyncService? = null
        @Volatile private var stopRequested = false

        val running: Boolean get() = instance != null

        /** Tenta subir o serviço. Em segundo plano o Android pode recusar: devolve false. */
        fun tryStart(context: Context): Boolean {
            stopRequested = false
            return runCatching {
                ContextCompat.startForegroundService(context.applicationContext, Intent(context.applicationContext, SyncService::class.java))
                true
            }.onFailure { Log.w(TAG, "serviço em primeiro plano recusado: ${it.javaClass.simpleName}") }
                .getOrDefault(false)
        }

        /** Pede o encerramento; se o serviço ainda não promoveu a notificação, para logo depois. */
        fun requestStop() {
            stopRequested = true
            instance?.let { svc -> runCatching { svc.stopSelf() } }
        }
    }
}

package com.abobi.video.downloader

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.abobi.video.downloader.util.NotificationUtil
import com.abobi.video.downloader.util.NotificationUtil.SERVICE_NOTIFICATION_ID

private const val TAG = "DownloadService"

/**
 * Started foreground service that keeps the process alive while downloads run.
 * Must be started with [androidx.core.content.ContextCompat.startForegroundService].
 * Do not rely on bind/unbind: unbinding used to stop the service mid-start and
 * crash with ForegroundServiceDidNotStartInTimeException.
 */
class DownloadService : Service() {

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate")
        promoteToForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand startId=$startId")
        promoteToForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        super.onDestroy()
    }

    private fun promoteToForeground() {
        try {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, com.abobi.video.downloader.webui.WebUiActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationUtil.makeServiceNotification(pendingIntent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    SERVICE_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(SERVICE_NOTIFICATION_ID, notification)
            }
            Log.d(TAG, "startForeground ok")
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            // Still try a minimal foreground promotion so the system timeout does not fire.
            runCatching {
                val fallback = NotificationUtil.makeServiceNotification(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, com.abobi.video.downloader.webui.WebUiActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                startForeground(SERVICE_NOTIFICATION_ID, fallback)
            }
        }
    }
}

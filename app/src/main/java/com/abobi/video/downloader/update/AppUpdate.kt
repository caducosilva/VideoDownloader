package com.abobi.video.downloader.update

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.abobi.video.downloader.util.NotificationUtil
import com.abobi.video.downloader.util.UpdateUtil
import com.abobi.video.downloader.util.UpdateUtil.toVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Atualização obrigatória. Enquanto houver versão mais nova publicada, a tela do app fica
 * bloqueada. O instalador é baixado sozinho; a pessoa só confirma a instalação.
 * Sem resposta do GitHub não há bloqueio novo, mas o que já era conhecido continua valendo.
 */
object AppUpdate {
    sealed interface Step {
        data class Downloading(val percent: Int) : Step
        data object Ready : Step
        data object Failed : Step
    }

    data class Required(val version: String, val step: Step)

    private const val TAG = "AppUpdate"
    private const val PREFS = "app_update"
    private const val KEY_VERSION = "required_version"
    private const val KEY_CHECKED = "checked_at"
    private const val KEY_NOTIFIED = "notified_at"
    const val FOREGROUND_INTERVAL_MS = 5 * 60_000L
    const val BACKGROUND_INTERVAL_MS = 60 * 60_000L
    const val NOTIFY_INTERVAL_MS = 3 * 60 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val mutable = MutableStateFlow<Required?>(null)
    val required: StateFlow<Required?> = mutable

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Relógio alterado para trás também libera a busca. */
    fun due(last: Long, now: Long, interval: Long) = last <= 0L || now < last || now - last >= interval

    fun isNewer(candidate: String?, installed: String?) =
        !candidate.isNullOrBlank() && candidate.toVersion() > installed.toVersion()

    private fun installed(context: Context) =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName

    /** Bloqueia já na abertura se a versão nova foi vista antes, mesmo sem internet. */
    fun restore(context: Context) {
        val known = prefs(context).getString(KEY_VERSION, null)
        if (isNewer(known, installed(context))) {
            if (mutable.value == null) mutable.value = Required(known!!, Step.Downloading(0))
        } else if (known != null) {
            prefs(context).edit().remove(KEY_VERSION).apply()
            NotificationUtil.cancelUpdateNotification()
        }
    }

    fun onForeground(context: Context) {
        val app = context.applicationContext
        scope.launch { run(app, foreground = true, force = false) }
    }

    fun retry(context: Context) {
        val app = context.applicationContext
        mutable.value = mutable.value?.copy(step = Step.Downloading(0))
        scope.launch { run(app, foreground = true, force = true) }
    }

    suspend fun onBackground(context: Context) = run(context.applicationContext, foreground = false, force = false)

    private suspend fun run(context: Context, foreground: Boolean, force: Boolean) = mutex.withLock {
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val pending = mutable.value
        val interval = if (foreground) FOREGROUND_INTERVAL_MS else BACKGROUND_INTERVAL_MS
        // Com atualização conhecida e ainda não baixada, a tela aberta não espera o intervalo.
        val waiting = foreground && pending != null && pending.step != Step.Ready
        if (!force && !waiting && !due(prefs.getLong(KEY_CHECKED, 0L), now, interval)) return@withLock
        val release = runCatching { UpdateUtil.checkForUpdate(context) }.getOrElse {
            Log.w(TAG, "busca falhou: ${it.message}")
            mutable.value = mutable.value?.copy(step = Step.Failed)
            return@withLock
        }
        prefs.edit().putLong(KEY_CHECKED, now).apply()
        if (release == null) {
            prefs.edit().remove(KEY_VERSION).apply()
            mutable.value = null
            NotificationUtil.cancelUpdateNotification()
            return@withLock
        }
        val version = release.name.toVersion().toVersionName()
        prefs.edit().putString(KEY_VERSION, version).apply()
        val sameReady = pending?.version == version && pending.step == Step.Ready
        if (!sameReady) mutable.value = Required(version, Step.Downloading(0))
        if (!foreground && due(prefs.getLong(KEY_NOTIFIED, 0L), now, NOTIFY_INTERVAL_MS)) {
            NotificationUtil.notifyUpdateAvailable(version)
            prefs.edit().putLong(KEY_NOTIFIED, now).apply()
        }
        if (sameReady) return@withLock
        // Com o app fechado, só baixa em rede sem cobrança por dados.
        val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        if (!foreground && metered) return@withLock
        var ready = false
        runCatching {
            UpdateUtil.downloadApk(context, release).collect {
                when (it) {
                    is UpdateUtil.DownloadStatus.Progress ->
                        mutable.value = Required(version, Step.Downloading(it.percent))
                    is UpdateUtil.DownloadStatus.Finished -> ready = true
                    else -> Unit
                }
            }
        }.onFailure { Log.w(TAG, "download falhou: ${it.message}") }
        mutable.value = Required(version, if (ready) Step.Ready else Step.Failed)
    }
}

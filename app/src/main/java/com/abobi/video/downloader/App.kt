package com.abobi.video.downloader

import android.annotation.SuppressLint
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.core.content.getSystemService
import com.google.android.material.color.DynamicColors
import com.abobi.video.downloader.ui.page.settings.directory.Directory
import com.abobi.video.downloader.util.AUDIO_DIRECTORY
import com.abobi.video.downloader.util.DatabaseUtil
import com.abobi.video.downloader.util.COMMAND_DIRECTORY
import com.abobi.video.downloader.util.DownloadUtil
import com.abobi.video.downloader.util.FileUtil
import com.abobi.video.downloader.util.FileUtil.createEmptyFile
import com.abobi.video.downloader.util.FileUtil.getCookiesFile
import com.abobi.video.downloader.util.StoragePermissionHelper
import com.abobi.video.downloader.util.FileUtil.getExternalPrivateDownloadDirectory
import com.abobi.video.downloader.util.NotificationUtil
import com.abobi.video.downloader.util.PreferenceUtil
import com.abobi.video.downloader.util.PreferenceUtil.getString
import com.abobi.video.downloader.util.PreferenceUtil.updateBoolean
import com.abobi.video.downloader.util.PreferenceUtil.updateLong
import com.abobi.video.downloader.util.PreferenceUtil.updateString
import com.abobi.video.downloader.util.SDCARD_URI
import com.abobi.video.downloader.util.SUBDIRECTORY_EXTRACTOR
import com.abobi.video.downloader.util.SUBDIRECTORY_PLAYLIST_TITLE
import com.abobi.video.downloader.util.UpdateUtil
import com.abobi.video.downloader.util.VIDEO_DIRECTORY
import com.abobi.video.downloader.util.YT_DLP_UPDATE_TIME
import com.abobi.video.downloader.util.YT_DLP_VERSION
import com.tencent.mmkv.MMKV
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@HiltAndroidApp
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        MMKV.initialize(this)
        context = applicationContext
        packageInfo = packageManager.run {
            if (Build.VERSION.SDK_INT >= 33) getPackageInfo(
                packageName, PackageManager.PackageInfoFlags.of(0)
            ) else getPackageInfo(packageName, 0)
        }
        applicationScope = CoroutineScope(SupervisorJob())
        DynamicColors.applyToActivitiesIfAvailable(this)
        // Flat layout only: Download/VideoDownloader/{mp4|mp3}/filename
        SUBDIRECTORY_EXTRACTOR.updateBoolean(false)
        SUBDIRECTORY_PLAYLIST_TITLE.updateBoolean(false)

        clipboard = getSystemService()!!
        connectivityManager = getSystemService()!!

        initJob = applicationScope.launch((Dispatchers.IO)) {
            try {
                // youtubedl-android so extrai o yt-dlp embutido se o arquivo nao existir; apos
                // atualizar o APK o binario antigo ficaria (e nao conhece opcoes novas da lib,
                // ex. --js-runtimes). Remove-o uma vez por instalacao para forcar a reextracao.
                val installMarker = packageInfo.lastUpdateTime.toString()
                if ("bundled_ytdlp_marker".getString("") != installMarker) {
                    File(noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
                    check(
                        getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)
                            .edit()
                            .remove("dlpVersion")
                            .remove("dlpVersionName")
                            .commit()
                    ) { "Could not reset the bundled yt-dlp version cache" }
                    YT_DLP_VERSION.updateString("")
                    YT_DLP_UPDATE_TIME.updateLong(0L)
                    "bundled_ytdlp_marker".updateString(installMarker)
                }
                YoutubeDL.init(this@App)
                FFmpeg.init(this@App)
                Aria2c.init(this@App)
                DownloadUtil.getCookiesContentFromDatabase().getOrNull()?.let {
                    FileUtil.writeContentToFile(it, getCookiesFile())
                }
                UpdateUtil.deleteOutdatedApk()
                // Limpa historico deixado por versoes anteriores do app.
                DatabaseUtil.purgeDownloadHistory()
                // Notify (not just the in-app dialog) when GitHub has a newer release.
                UpdateUtil.checkForUpdateAndNotify()
            } catch (th: Throwable) {
                withContext(Dispatchers.Main) {
                    startCrashReportActivity(th)
                }
            }
        }

        initializeDownloadDirectories()

        // Fila de envio ao servidor doméstico: recupera o que ficou pendente e agenda a rede de segurança.
        runCatching { com.abobi.video.downloader.sync.SyncEngine.init(this) }
            .onFailure { android.util.Log.w("App", "sincronização indisponível: ${it.message}") }
        // Retoma pedidos que ficaram na fila quando o app foi fechado ou o celular reiniciou.
        applicationScope.launch(Dispatchers.IO) {
            runCatching { com.abobi.video.downloader.webui.DownloadEngine.get(this@App).startQueue() }
        }

        if (Build.VERSION.SDK_INT >= 26) NotificationUtil.createNotificationChannel()


        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            startCrashReportActivity(e)
        }
    }

    private fun initializeDownloadDirectories() {
        val defaultVideo = StoragePermissionHelper.defaultVideoDir(this).absolutePath
        val defaultAudio = StoragePermissionHelper.defaultAudioDir(this).absolutePath

        videoDownloadDir = defaultVideo
        audioDownloadDir = defaultAudio
        VIDEO_DIRECTORY.updateString(defaultVideo)
        AUDIO_DIRECTORY.updateString(defaultAudio)

        if (!PreferenceUtil.containsKey(COMMAND_DIRECTORY)) {
            COMMAND_DIRECTORY.updateString(videoDownloadDir)
        }
    }

    private fun startCrashReportActivity(th: Throwable) {
        th.printStackTrace()
        startActivity(Intent(
            this, CrashReportActivity::class.java
        ).setAction("$packageName.error_report").apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra("error_report", getVersionReport() + "\n" + th.stackTraceToString())
        })
    }

    companion object {
        lateinit var clipboard: ClipboardManager
        lateinit var videoDownloadDir: String
        lateinit var audioDownloadDir: String
        lateinit var applicationScope: CoroutineScope
        lateinit var connectivityManager: ConnectivityManager
        lateinit var packageInfo: PackageInfo

        @Volatile
        var isServiceRunning = false

        @Volatile
        var initJob: Job? = null

        suspend fun awaitInitialization() {
            initJob?.join()
        }

        @Volatile
        private var serviceDesired = false

        /**
         * Starts a real foreground service so downloads survive when the UI is closed
         * or the share activity finishes. No bind/unbind: that raced with stop and
         * caused ForegroundServiceDidNotStartInTimeException.
         */
        @Synchronized
        fun startService() {
            serviceDesired = true
            val appContext = context.applicationContext
            val intent = Intent(appContext, DownloadService::class.java)
            try {
                androidx.core.content.ContextCompat.startForegroundService(appContext, intent)
                isServiceRunning = true
            } catch (e: Exception) {
                e.printStackTrace()
                isServiceRunning = false
                serviceDesired = false
            }
        }

        @Synchronized
        fun stopService() {
            if (!serviceDesired && !isServiceRunning) return
            serviceDesired = false
            isServiceRunning = false
            val appContext = context.applicationContext
            try {
                appContext.stopService(Intent(appContext, DownloadService::class.java))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }


        val privateDownloadDir: String
            get() = getExternalPrivateDownloadDirectory().run {
                createEmptyFile(".nomedia")
                absolutePath
            }

        fun updateDownloadDir(uri: Uri, directoryType: Directory) {
            when (directoryType) {
                Directory.AUDIO -> {
                    val path = FileUtil.getRealPath(uri)
                    audioDownloadDir = path
                    PreferenceUtil.encodeString(AUDIO_DIRECTORY, path)
                }

                Directory.VIDEO -> {
                    val path = FileUtil.getRealPath(uri)
                    videoDownloadDir = path
                    PreferenceUtil.encodeString(VIDEO_DIRECTORY, path)
                }

                Directory.CUSTOM_COMMAND -> {
                    val path = FileUtil.getRealPath(uri)


                }

                Directory.SDCARD -> {
                    context.contentResolver?.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    PreferenceUtil.encodeString(SDCARD_URI, uri.toString())

                }
            }
        }

        fun getVersionReport(): String {
            val versionName = packageInfo.versionName
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                packageInfo.versionCode.toLong()
            }
            val release = if (Build.VERSION.SDK_INT >= 30) {
                Build.VERSION.RELEASE_OR_CODENAME
            } else {
                Build.VERSION.RELEASE
            }
            return StringBuilder().append("App version: $versionName ($versionCode)\n")
                .append("Device information: Android $release (API ${Build.VERSION.SDK_INT})\n")
                .append("Supported ABIs: ${Build.SUPPORTED_ABIS.contentToString()}\n")
                .append("Yt-dlp version: ${YT_DLP_VERSION.getString()}\n").toString()
        }

        fun isFDroidBuild(): Boolean = packageInfo.versionName?.contains("F-Droid") ?: false

        @SuppressLint("StaticFieldLeak")
        lateinit var context: Context
    }
}

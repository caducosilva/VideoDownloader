package com.abobi.video.downloader.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.abobi.video.downloader.App
import com.abobi.video.downloader.App.Companion.context
import com.abobi.video.downloader.R
import com.abobi.video.downloader.util.FileUtil.getFileProvider
import com.abobi.video.downloader.util.PreferenceUtil.getInt
import com.abobi.video.downloader.util.PreferenceUtil.updateLong
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.util.regex.Pattern

object UpdateUtil {

    private const val OWNER = "caducosilva"
    private const val REPO = "VideoDownloader"
    private const val ARM64 = "arm64-v8a"
    private const val ARM32 = "armeabi-v7a"
    private const val X86 = "x86"
    private const val X64 = "x86_64"
    private const val TAG = "UpdateUtil"

    private val client = OkHttpClient()
    private val requestForLatestRelease =
        Request.Builder().url("https://api.github.com/repos/${OWNER}/${REPO}/releases/latest")
            .build()

    private val requestForReleases =
        Request.Builder()
            .url("https://api.github.com/repos/${OWNER}/${REPO}/releases")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "VideoDownloader-Android")
            .build()

    private const val ytdlpNightlyBuildRelease =
        "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest"

    private val jsonFormat = Json { ignoreUnknownKeys = true }

    suspend fun updateYtDlp(): YoutubeDL.UpdateStatus? =
        withContext(Dispatchers.IO) {
            val channel = when (YT_DLP_UPDATE_CHANNEL.getInt()) {
                YT_DLP_NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                else -> YoutubeDL.UpdateChannel.STABLE
            }

            YoutubeDL.getInstance().updateYoutubeDL(
                appContext = context,
                updateChannel = channel
            ).also {
                if (it == YoutubeDL.UpdateStatus.DONE ||
                    it == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
                ) {
                    YoutubeDL.getInstance().version(context)?.let {
                        PreferenceUtil.encodeString(YT_DLP_VERSION, it)
                    }
                    YT_DLP_UPDATE_TIME.updateLong(System.currentTimeMillis())
                }
            }
        }


    private fun getLatestRelease(): LatestRelease =
        runCatching { latestFromApi() }.getOrElse {
            Log.w(TAG, "API do GitHub indisponível (${it.message}); usando a página da versão")
            latestFromPage()
        }

    private fun latestFromApi(): LatestRelease =
        client.newCall(requestForReleases).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            jsonFormat.decodeFromString<List<LatestRelease>>(response.body.string())
                .filter {
                    it.draft != true && it.preRelease != true && it.name.toVersion() is Version.Stable &&
                        it.assets.orEmpty().any { asset -> asset.name?.endsWith(".apk") == true }
                }
                .maxByOrNull { it.name.toVersion() } ?: error("nenhuma versão publicada")
        }

    /**
     * A API aceita 60 consultas por hora por endereço de internet, dividido com outras pessoas
     * na rede móvel. A página pública não tem esse limite e redireciona para a última versão.
     */
    private fun latestFromPage(): LatestRelease {
        val request = Request.Builder().head()
            .url("https://github.com/${OWNER}/${REPO}/releases/latest").build()
        return client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            releaseFromTag(response.request.url.pathSegments.last())
        }
    }

    internal fun releaseFromTag(tag: String): LatestRelease {
        require(Regex("""v\d+\.\d+\.\d+""").matches(tag)) { "endereço inesperado: $tag" }
        val version = tag.removePrefix("v")
        return LatestRelease(
            tagName = tag,
            name = "$REPO $version",
            assets = listOf(ARM64, ARM32, X64, X86, "universal").map {
                val file = "$REPO-$version-$it-release.apk"
                AssetsItem(name = file, browserDownloadUrl = "https://github.com/$OWNER/$REPO/releases/download/$tag/$file")
            },
        )
    }

    suspend fun checkForUpdate(context: Context = App.context): LatestRelease? {
        val currentVersion = context.getCurrentVersion()
        val latestRelease = getLatestRelease()
        val latestVersion = latestRelease.name.toVersion()
        return if (currentVersion < latestVersion) latestRelease
        else null
    }

    private fun Context.getCurrentVersion(): Version =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName, PackageManager.PackageInfoFlags.of(0)
            ).versionName.toVersion()
        } else {
            packageManager.getPackageInfo(
                packageName, 0
            ).versionName.toVersion()
        }


    private fun Context.getLatestApk() =
        File(getExternalFilesDir("apk"), "latest.apk")


    fun installLatestApk(context: Context = App.context) = context.run {
        kotlin.runCatching {
            val contentUri = FileProvider.getUriForFile(this, getFileProvider(), getLatestApk())
            val intent = Intent(Intent.ACTION_VIEW).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setDataAndType(contentUri, "application/vnd.android.package-archive")
            }
            startActivity(intent)
        }.onFailure { throwable: Throwable ->
            throwable.printStackTrace()
            ToastUtil.makeToast(R.string.app_update_failed)
        }
    }

    suspend fun deleteOutdatedApk(
        context: Context = App.context,
    ) = context.runCatching {
        val apkFile = getLatestApk()
        if (apkFile.exists()) {
            val apkVersion = context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath, 0
            )?.versionName.toVersion()
            if (apkVersion <= context.getCurrentVersion()) {
                apkFile.delete()
            }
        }
    }


    suspend fun downloadApk(
        context: Context = App.context,
        latestRelease: LatestRelease
    ): Flow<DownloadStatus> = withContext(Dispatchers.IO) {
        val apkVersion = context.packageManager.getPackageArchiveInfo(
            context.getLatestApk().absolutePath, 0
        )?.versionName.toVersion()

        Log.d(TAG, apkVersion.toString())

        if (apkVersion >= latestRelease.name.toVersion()) {
            return@withContext flow<DownloadStatus> { emit(DownloadStatus.Finished(context.getLatestApk())) }
        }

        val abiList = Build.SUPPORTED_ABIS
        val preferredArch = abiList.firstOrNull() ?: ARM64

        val targetUrl = (
            latestRelease.assets?.find { it.name?.contains("-$preferredArch-") == true && it.name.endsWith(".apk") }
                ?: latestRelease.assets?.find { it.name?.contains("universal") == true && it.name.endsWith(".apk") }
                ?: latestRelease.assets?.find { it.name?.endsWith(".apk") == true }
            )?.browserDownloadUrl ?: return@withContext emptyFlow()
        val request = Request.Builder().url(targetUrl).build()
        try {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                response.close()
                return@withContext emptyFlow()
            }
            val responseBody = response.body
            return@withContext responseBody.downloadFileWithProgress(context.getLatestApk())
        } catch (e: Exception) {
            e.printStackTrace()
        }
        emptyFlow()
    }


    private fun ResponseBody.downloadFileWithProgress(saveFile: File): Flow<DownloadStatus> = flow {
        emit(DownloadStatus.Progress(0))

        var deleteFile = true
        val partial = File(saveFile.path + ".part")

        try {
            byteStream().use { inputStream ->
                partial.outputStream().use { outputStream ->
                    val totalBytes = contentLength()
                    val data = ByteArray(8_192)
                    var progressBytes = 0L

                    while (true) {
                        val bytes = inputStream.read(data)

                        if (bytes == -1) {
                            break
                        }

                        outputStream.write(data, 0, bytes)
                        progressBytes += bytes
                        if (totalBytes > 0L) {
                            emit(DownloadStatus.Progress(percent = ((progressBytes * 100) / totalBytes).toInt().coerceIn(0, 100)))
                        }
                    }

                    when {
                        totalBytes > 0L && progressBytes < totalBytes -> throw Exception("missing bytes")
                        totalBytes > 0L && progressBytes > totalBytes -> throw Exception("too many bytes")
                        progressBytes <= 0L -> throw Exception("empty apk download")
                        else -> deleteFile = false
                    }
                }
            }

            saveFile.delete()
            check(partial.renameTo(saveFile)) { "could not save apk" }
            emit(DownloadStatus.Finished(saveFile))
        } finally {
            if (deleteFile) {
                partial.delete()
            }
        }
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    @Serializable
    data class LatestRelease(
        @SerialName("html_url") val htmlUrl: String? = null,
        @SerialName("tag_name") val tagName: String? = null,
        val name: String? = null,
        val draft: Boolean? = null,
        @SerialName("prerelease") val preRelease: Boolean? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("published_at") val publishedAt: String? = null,
        val assets: List<AssetsItem>? = null,
        val body: String? = null,
    )

    @Serializable
    data class AssetsItem(
        val name: String? = null,
        @SerialName("content_type") val contentType: String? = null,
        val size: Int? = null,
        @SerialName("download_count") val downloadCount: Int? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
        @SerialName("browser_download_url") val browserDownloadUrl: String? = null,
    )

    sealed class DownloadStatus {
        object NotYet : DownloadStatus()
        data class Progress(val percent: Int) : DownloadStatus()
        data class Finished(val file: File) : DownloadStatus()
    }

    private val pattern = Pattern.compile("""v?(\d+)\.(\d+)\.(\d+)(-(\w+)\.(\d+))?""")
    private val EMPTY_VERSION = Version.Stable()

    fun String?.toVersion(): Version = this?.run {
        val matcher = pattern.matcher(this)
        if (matcher.find()) {
            val major = matcher.group(1)?.toInt() ?: 0
            val minor = matcher.group(2)?.toInt() ?: 0
            val patch = matcher.group(3)?.toInt() ?: 0
            val buildNumber = matcher.group(6)?.toInt() ?: 0
            when (matcher.group(5)) {
                "beta" -> Version.Beta(major, minor, patch, buildNumber)
                "rc" -> Version.ReleaseCandidate(major, minor, patch, buildNumber)
                else -> Version.Stable(major, minor, patch)
            }
        } else EMPTY_VERSION
    } ?: EMPTY_VERSION


    sealed class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val build: Int = 0
    ) : Comparable<Version> {
        companion object {
            private const val BUILD = 1L
            private const val PATCH = 100L
            private const val MINOR = 10_000L
            private const val MAJOR = 1_000_000L
        }

        abstract fun toVersionName(): String
        abstract fun toNumber(): Long

        class Beta(versionMajor: Int, versionMinor: Int, versionPatch: Int, versionBuild: Int) :
            Version(versionMajor, versionMinor, versionPatch, versionBuild) {
            override fun toVersionName(): String =
                "${major}.${minor}.${patch}-beta.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD

        }

        class Stable(versionMajor: Int = 0, versionMinor: Int = 0, versionPatch: Int = 0) :
            Version(versionMajor, versionMinor, versionPatch) {
            override fun toVersionName(): String =
                "${major}.${minor}.${patch}"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + 100
            // Prioritize stable versions

        }

        class ReleaseCandidate(
            versionMajor: Int,
            versionMinor: Int,
            versionPatch: Int,
            versionBuild: Int
        ) :
            Version(versionMajor, versionMinor, versionPatch, versionBuild) {
            override fun toVersionName(): String =
                "${major}.${minor}.${patch}-rc.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + 25
        }

        class Alpha(versionMajor: Int = 0, versionMinor: Int = 0, versionPatch: Int = 0) :
            Version(versionMajor, versionMinor, versionPatch) {
            override fun toVersionName(): String =
                "${major}.${minor}.${patch}-alpha.$build"

            override fun toNumber(): Long =
                major * MAJOR + minor * MINOR + patch * PATCH + build * BUILD + 50

        }

        override operator fun compareTo(other: Version): Int =
            this.toNumber().compareTo(other.toNumber())

    }
}
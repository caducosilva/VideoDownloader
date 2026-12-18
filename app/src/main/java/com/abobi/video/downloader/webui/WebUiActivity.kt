package com.abobi.video.downloader.webui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import com.abobi.video.downloader.App
import com.abobi.video.downloader.R
import com.abobi.video.downloader.util.ClipboardUtil
import com.abobi.video.downloader.util.StoragePermissionHelper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import com.abobi.video.downloader.ui.theme.SealTheme
import java.io.File

/**
 * A interface do app e exatamente a mesma que rodava no PC: o HTML fica em assets/webui e
 * conversa com um servidor local em Kotlin que usa o yt-dlp embarcado.
 */
class WebUiActivity : ComponentActivity() {

    private lateinit var server: LocalApiServer
    private var webView: WebView? = null
    private var lastSharedTime = 0L
    @Volatile
    private var canGoBackInWeb = false
    private var lastBackPressTime = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        checkAllFilesAccess()
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) {
                permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }

        if (permissions.isNotEmpty()) {
            permissionLauncher.launch(permissions.toTypedArray())
        } else {
            checkAllFilesAccess()
        }
    }

    private fun checkAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager() && !StoragePermissionHelper.hasStorageAccess(this)) {
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
            }
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun sessionKey(): String = server.session

        @JavascriptInterface
        fun openReleases() {
            runOnUiThread {
                val url = Uri.parse("https://github.com/caducosilva/VideoDownloader/releases/latest")
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
            }
        }

        @JavascriptInterface
        fun getClipboardText(): String {
            return ClipboardUtil.readText(this@WebUiActivity)
        }

        @JavascriptInterface
        fun setClipboardText(text: String): Boolean {
            return runCatching {
                val clip = ClipData.newPlainText("text", text)
                (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    ?.setPrimaryClip(clip) ?: App.clipboard.setPrimaryClip(clip)
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun updateBackState(canGoBack: Boolean) {
            canGoBackInWeb = canGoBack
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WebView.setWebContentsDebuggingEnabled(false)
        server = LocalApiServer(applicationContext)
        val porta = server.start()
        val bridge = AndroidBridge()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (canGoBackInWeb) {
                    webView?.evaluateJavascript(
                        "(function(){ if (typeof window.handleAndroidBack === 'function') { return window.handleAndroidBack(); } return false; })();"
                    ) { result ->
                        if (result == "false") {
                            canGoBackInWeb = false
                        }
                    }
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressTime < 2000L) {
                        finish()
                    } else {
                        lastBackPressTime = now
                        Toast.makeText(
                            this@WebUiActivity,
                            getString(R.string.press_again_to_exit),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        })

        setContent {
            SealTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    WebUi(
                        url = "http://127.0.0.1:$porta/",
                        bridge = bridge,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(WindowInsets.systemBars.asPaddingValues()),
                        onReady = { webView = it },
                        onPageFinished = { verificarAutoPaste() }
                    )
                }
            }
        }
        entregarLinkCompartilhado(intent)
        checkAndRequestPermissions()
    }

    override fun onResume() {
        super.onResume()
        webView?.evaluateJavascript("window.refreshAccounts?.()", null)
        verificarAutoPaste()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            verificarAutoPaste()
        }
    }

    private fun verificarAutoPaste() {
        if (System.currentTimeMillis() - lastSharedTime < 2500L) return
        webView?.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            webView?.evaluateJavascript(
                """
                (function(){
                  if (typeof checkAutoPaste === 'function') {
                    checkAutoPaste(false);
                  }
                })();
                """.trimIndent(), null
            )
        }, 300)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        entregarLinkCompartilhado(intent)
    }

    /** Link vindo de "compartilhar" cai direto no campo da interface. */
    private fun entregarLinkCompartilhado(intent: Intent?) {
        val texto = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }?.trim().orEmpty()
        val link = Regex("""https?://\S+""").find(texto)?.value ?: return
        lastSharedTime = System.currentTimeMillis()
        webView?.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            webView?.evaluateJavascript(
                """
                (function(){
                  if (typeof state === 'undefined') return;
                  state.url = ${jsonString(link)};
                  if (typeof lastPastedUrl !== 'undefined') { lastPastedUrl = ${jsonString(link)}; }
                  var campo = document.getElementById('urlInput');
                  if (campo) { campo.value = state.url; campo.dispatchEvent(new Event('input')); }
                  var btnClear = document.getElementById('btnClear');
                  if (btnClear) { btnClear.style.display = 'grid'; }
                  if (typeof startFromInput === 'function') startFromInput();
                })();
                """.trimIndent(), null
            )
        }, 1000)
    }

    private fun jsonString(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.repeatCount == 0) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        server.stop()
        super.onDestroy()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebUi(
    url: String,
    bridge: WebUiActivity.AndroidBridge,
    modifier: Modifier = Modifier,
    onReady: (WebView) -> Unit,
    onPageFinished: () -> Unit,
) {
    val context = LocalContext.current
    val view = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = false
            setBackgroundColor(0x00000000)
            addJavascriptInterface(bridge, "AndroidBridge")
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                    android.util.Log.d("WebUi", "[js] ${m.messageLevel()} ${m.message()} @${m.lineNumber()}")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(
                        "if (typeof window.syncBackState === 'function') window.syncBackState();",
                        null
                    )
                    onPageFinished()
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val destino = request?.url ?: return false
                    if (destino.host == "127.0.0.1") return destino.port != android.net.Uri.parse(url).port
                    if (destino.scheme == "http" || destino.scheme == "https") {
                        InAppBrowserActivity.open(context, destino.toString(), destino.host ?: "Navegador")
                    }
                    return true
                }
            }
            loadUrl(url)
        }
    }
    DisposableEffect(Unit) {
        onReady(view)
        onDispose { view.destroy() }
    }
    AndroidView(factory = { view }, modifier = modifier)
}

/** Abre o arquivo baixado no player padrao do sistema. */
object MediaOpener {
    fun open(context: Context, caminho: String) {
        if (caminho.isBlank()) return
        val arquivo = File(caminho)
        val uri: Uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.provider", arquivo
            )
        }.getOrElse { arquivo.toUri() }
        val tipo = when (arquivo.extension.lowercase()) {
            "mp3" -> "audio/*"
            "jpg", "jpeg", "webp", "png" -> "image/*"
            else -> "video/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, tipo)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Log(context) }
    }

    private fun Log(context: Context) {
        android.util.Log.w("MediaOpener", "nenhum app para abrir o arquivo")
    }
}

/** Abre o login do site no navegador interno do app, para os cookies ficarem no app. */
object LoginLauncher {
    private val SITES = mapOf(
        "google" to ("Conta Google" to "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fm.youtube.com%2F"),
        "instagram" to ("Instagram" to "https://www.instagram.com/accounts/login/"),
        "facebook" to ("Facebook" to "https://m.facebook.com/login/"),
        "deezer" to ("Deezer" to "https://www.deezer.com/login"),
        "tiktok" to ("TikTok" to "https://www.tiktok.com/login"),
    )

    fun abrir(context: Context, site: String): Boolean {
        val (titulo, url) = SITES[site] ?: return false
        InAppBrowserActivity.open(context, url, titulo)
        return true
    }
}

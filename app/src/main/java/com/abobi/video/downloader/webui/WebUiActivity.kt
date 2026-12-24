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
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.RenderProcessGoneDetail
import android.view.ViewGroup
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
import java.util.concurrent.atomic.AtomicBoolean
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import com.abobi.video.downloader.update.AppUpdate
import com.abobi.video.downloader.update.UpdateGate
import com.abobi.video.downloader.util.UpdateUtil

/**
 * A interface do app e exatamente a mesma que rodava no PC: o HTML fica em assets/webui e
 * conversa com um servidor local em Kotlin que usa o yt-dlp embarcado.
 */
class WebUiActivity : ComponentActivity() {

    private lateinit var server: LocalApiServer
    private var webView by mutableStateOf<WebView?>(null)
    private var webViewGeneration by mutableIntStateOf(0)
    private var showWebError by mutableStateOf(false)
    private var blankRecoveryAttempts = 0
    private var linkPendente: String? = null
    private var lastSharedTime = 0L
    @Volatile
    private var canGoBackInWeb = false
    private var lastBackPressTime = 0L
    private var instalacaoAberta = false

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

        /** O que ainda falta liberar para funcionar com o app fechado: "battery", "autostart" ou "". */
        @JavascriptInterface
        fun backgroundPending(): String = BackgroundAccess.pending(this@WebUiActivity)

        @JavascriptInterface
        fun allowBackground() {
            runOnUiThread { BackgroundAccess.request(this@WebUiActivity) }
        }

        /** O KA Família tem o endereço do servidor e abre a conexão deste app. */
        @JavascriptInterface
        fun openFamily(): Boolean {
            val abrir = packageManager.getLaunchIntentForPackage("com.caduco.kafamilia") ?: return false
            runOnUiThread { runCatching { startActivity(abrir) } }
            return true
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
        AppUpdate.restore(this)
        server = LocalApiServer(applicationContext)
        val porta = server.start()
        val bridge = AndroidBridge()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (AppUpdate.required.value != null) {
                    finish()
                } else if (canGoBackInWeb) {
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
                    Box(Modifier.fillMaxSize()) {
                        key(webViewGeneration) {
                            WebUi(
                                url = "http://${server.host}:$porta/",
                                bridge = bridge,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(WindowInsets.systemBars.asPaddingValues()),
                                onReady = { webView = it },
                                onPageFinished = { view ->
                                    verificarAutoPaste()
                                    view.postDelayed({
                                        if (webView !== view || isFinishing || isDestroyed) return@postDelayed
                                        view.evaluateJavascript(
                                            "!!document.querySelector('#viewport .page')"
                                        ) { rendered ->
                                            if (webView !== view) return@evaluateJavascript
                                            if (rendered == "true") {
                                                blankRecoveryAttempts = 0
                                                showWebError = false
                                            } else if (blankRecoveryAttempts++ == 0) {
                                                view.reload()
                                            } else {
                                                showWebError = true
                                            }
                                        }
                                    }, 3000)
                                },
                                onPageError = { showWebError = true },
                                onRenderGone = {
                                    webView = null
                                    canGoBackInWeb = false
                                    showWebError = false
                                    webViewGeneration++
                                },
                            )
                        }
                        if (showWebError) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("A tela não carregou.")
                                Button(onClick = {
                                    showWebError = false
                                    blankRecoveryAttempts = 0
                                    webView?.reload()
                                }) { Text("Recarregar") }
                            }
                        }
                        val update by AppUpdate.required.collectAsState()
                        // Some com a página por baixo: sem toque, teclado nem leitor de tela nela.
                        LaunchedEffect(update != null, webView, webViewGeneration) {
                            webView?.visibility = if (update != null) View.INVISIBLE else View.VISIBLE
                        }
                        update?.let {
                            LaunchedEffect(it.step == AppUpdate.Step.Ready) {
                                if (it.step == AppUpdate.Step.Ready && !instalacaoAberta) {
                                    instalacaoAberta = true
                                    UpdateUtil.installLatestApk()
                                }
                            }
                            UpdateGate(
                                required = it,
                                onInstall = { UpdateUtil.installLatestApk() },
                                onRetry = { AppUpdate.retry(this@WebUiActivity) },
                                onBrowser = {
                                    val url = Uri.parse("https://github.com/caducosilva/VideoDownloader/releases/latest")
                                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                                },
                            )
                        }
                    }
                }
            }
        }
        entregarLinkCompartilhado(intent)
        checkAndRequestPermissions()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { DownloadEngine.get(applicationContext).retryAll() } }
        // Ao voltar para o app e, com ele aberto, a cada minuto. O AppUpdate controla o intervalo real.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    AppUpdate.onForeground(applicationContext)
                    delay(60_000L)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        webView?.evaluateJavascript("window.refreshAccounts?.(); window.refreshBackground?.()", null)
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

    /** Link vindo de "compartilhar" cai no campo; a pessoa toca em Música ou Vídeo. */
    private fun entregarLinkCompartilhado(intent: Intent?) {
        val texto = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }?.trim().orEmpty()
        val link = Regex("""https?://\S+""").find(texto)?.value ?: return
        lastSharedTime = System.currentTimeMillis()
        linkPendente = link
        entregarPendente(40)
    }

    /** Repete até a página estar pronta: em celular lento ela demora mais que um atraso fixo. */
    private fun entregarPendente(tentativas: Int) {
        val link = linkPendente ?: return
        if (tentativas <= 0 || isFinishing || isDestroyed) return
        val repetir = { window.decorView.postDelayed({ entregarPendente(tentativas - 1) }, 500); Unit }
        val view = webView ?: return repetir()
        lastSharedTime = System.currentTimeMillis()
        view.evaluateJavascript(
            """
            (function(){
              var campo = document.getElementById('urlInput');
              if (typeof state === 'undefined' || !campo) return false;
              state.url = ${jsonString(link)};
              if (typeof lastPastedUrl !== 'undefined') { lastPastedUrl = state.url; }
              campo.value = state.url; campo.dispatchEvent(new Event('input'));
              var btnClear = document.getElementById('btnClear');
              if (btnClear) { btnClear.style.display = 'grid'; }
              return true;
            })();
            """.trimIndent()
        ) { entregue -> if (entregue == "true") { if (linkPendente == link) linkPendente = null } else repetir() }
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
    onPageFinished: (WebView) -> Unit,
    onPageError: () -> Unit,
    onRenderGone: () -> Unit,
) {
    val context = LocalContext.current
    val destroyed = remember { AtomicBoolean(false) }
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
                private var mainFrameFailed = false

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    mainFrameFailed = false
                    super.onPageStarted(view, url, favicon)
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        mainFrameFailed = true
                        onPageError()
                    }
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    if (view != null && destroyed.compareAndSet(false, true)) {
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.destroy()
                    }
                    onRenderGone()
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (mainFrameFailed || view == null) return
                    view?.evaluateJavascript(
                        "if (typeof window.syncBackState === 'function') window.syncBackState();",
                        null
                    )
                    onPageFinished(view)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val destino = request?.url ?: return false
                    if (destino.host == android.net.Uri.parse(url).host) return destino.port != android.net.Uri.parse(url).port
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
        onDispose {
            if (destroyed.compareAndSet(false, true)) {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
        }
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

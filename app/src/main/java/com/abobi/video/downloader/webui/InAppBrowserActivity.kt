package com.abobi.video.downloader.webui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.abobi.video.downloader.util.CookieHelper
import kotlin.concurrent.thread

/**
 * Navegador interno do app. O login acontece aqui dentro (e nao no Chrome externo) para que
 * os cookies fiquem no CookieManager do proprio app, de onde o CookieHelper gera o cookies.txt
 * usado pelo yt-dlp.
 */
class InAppBrowserActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private var avisouLogin = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        val titulo = intent.getStringExtra(EXTRA_TITLE) ?: "Navegador"

        val tituloView = TextView(this).apply {
            text = titulo
            textSize = 16f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        val concluir = Button(this).apply {
            text = "Concluir"
            setOnClickListener { salvarESair() }
        }
        val barra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1B1F26"))
            setPadding(32, 8, 16, 8)
            addView(tituloView)
            addView(concluir)
        }
        val progresso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 6)
        }

        CookieManager.getInstance().setAcceptCookie(true)
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            // O Google recusa login em WebView identificado pelo token "wv" no user agent.
            settings.userAgentString = settings.userAgentString
                .replace("; wv", "")
                .replace(Regex("""Version/\d+\.\d+ """), "")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progresso.progress = newProgress
                    progresso.alpha = if (newProgress >= 100) 0f else 1f
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?, request: WebResourceRequest?
                ): Boolean {
                    val esquema = request?.url?.scheme ?: return false
                    // Tudo que e web fica aqui dentro; esquemas de outros apps sao ignorados.
                    return esquema != "http" && esquema != "https"
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    tituloView.text = view?.title?.takeIf { it.isNotBlank() } ?: titulo
                    if (!avisouLogin && CookieHelper.sessionSites().isNotEmpty()) {
                        avisouLogin = true
                        Toast.makeText(
                            this@InAppBrowserActivity,
                            "Login detectado. Toque em Concluir para salvar.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            loadUrl(url)
        }

        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1B1F26"))
            addView(barra)
            addView(progresso)
            addView(webView)
        }
        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(raiz)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else salvarESair()
            }
        })
    }

    private fun salvarESair() {
        thread {
            val resultado = CookieHelper.refreshAllCookiesFiles()
            val sites = CookieHelper.sessionSites()
            runOnUiThread {
                val msg = resultado.fold(
                    onSuccess = {
                        if (sites.isEmpty()) "Cookies salvos (${it.cookieCount}), mas nenhuma sessão conectada detectada"
                        else "Login salvo: ${sites.joinToString(", ")}"
                    },
                    onFailure = { "Falha ao salvar cookies: ${it.message}" }
                )
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"

        fun open(context: Context, url: String, title: String) {
            context.startActivity(
                Intent(context, InAppBrowserActivity::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_TITLE, title)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

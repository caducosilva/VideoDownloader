package com.abobi.video.downloader.util

import android.content.ClipData
import android.util.Log
import com.abobi.video.downloader.App

/**
 * Leitura de clipboard resiliente.
 *
 * O `LocalClipboardManager` do Compose so devolve conteudo quando o primeiro item do
 * ClipData carrega um CharSequence (`item.text`). Links copiados de apps que colocam
 * Uri ou Intent no ClipData (TikTok, Instagram, alguns navegadores e gerenciadores de
 * arquivos) voltavam nulos e o botao de colar falhava em silencio.
 *
 * Aqui percorremos todos os itens e usamos `coerceToText`, que resolve Uri e Intent.
 * Nao existe permissao de runtime para clipboard no Android: a partir do Android 10 a
 * leitura so e permitida com a janela do app em foco, e o retorno nulo nesse caso e
 * registrado no log para diagnostico.
 */
object ClipboardUtil {

    private const val TAG = "ClipboardUtil"

    /** Texto completo do clipboard, ou string vazia quando nao ha nada legivel. */
    fun readText(context: android.content.Context? = null): String {
        val manager = runCatching {
            (context?.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                ?: App.clipboard
        }.getOrElse {
            Log.w(TAG, "ClipboardManager indisponivel", it)
            return ""
        }

        val clip: ClipData? = runCatching { manager.primaryClip }.getOrElse {
            Log.w(TAG, "primaryClip lancou excecao", it)
            null
        }

        if (clip == null) {
            Log.w(TAG, "primaryClip nulo (clipboard vazio ou app sem foco de janela)")
            return ""
        }

        val ctx = context ?: runCatching { App.context }.getOrNull()
        val builder = StringBuilder()
        for (index in 0 until clip.itemCount) {
            val item = runCatching { clip.getItemAt(index) }.getOrNull() ?: continue
            val text = item.text
                ?: runCatching { if (ctx != null) item.coerceToText(ctx) else null }.getOrNull()
                ?: item.uri?.toString()
            if (text.isNullOrBlank()) continue
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append(text)
        }

        val result = builder.toString().trim()
        Log.d(TAG, "readText: itemCount=${clip.itemCount} chars=${result.length}")
        return result
    }

    /**
     * Regra da colagem automatica, isolada aqui para ser testavel sem Android.
     *
     * @param clipboardUrl URL ja extraida do clipboard ("" quando nao ha nenhuma)
     * @param currentUrl   conteudo atual do campo de URL
     * @param lastPastedUrl ultima URL que o proprio app colou
     * @return a URL a aplicar, ou null quando o campo deve ficar como esta
     */
    fun resolveAutoPaste(
        clipboardUrl: String,
        currentUrl: String,
        lastPastedUrl: String,
    ): String? {
        if (clipboardUrl.isEmpty()) return null
        if (currentUrl == clipboardUrl) return null
        // Campo preenchido com algo que o app nao colou: foi digitado ou editado.
        if (currentUrl.isNotEmpty() && currentUrl != lastPastedUrl) return null
        return clipboardUrl
    }
}

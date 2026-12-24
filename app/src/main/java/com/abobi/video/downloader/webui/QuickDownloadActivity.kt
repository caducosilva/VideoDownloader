package com.abobi.video.downloader.webui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.abobi.video.downloader.ui.theme.SealTheme
import com.abobi.video.downloader.update.AppUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Download rápido" do menu Compartilhar: pergunta Vídeo ou Música, grava na fila e some,
 * sem abrir o app. O pedido só é confirmado depois de estar gravado no banco.
 */
class QuickDownloadActivity : ComponentActivity() {
    private var saving by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUpdate.restore(this)
        val links = QuickLinks.extract(intent.getStringExtra(Intent.EXTRA_TEXT))
        val name = QuickLinks.title(intent.getStringExtra(Intent.EXTRA_SUBJECT))
        when {
            links.isEmpty() -> {
                toast("Não achei nenhum link para baixar")
                finish()
            }
            links.any(QuickLinks::needsApp) -> {
                toast("Isto é uma lista. Escolha no app o que baixar.")
                openApp(links.first(QuickLinks::needsApp))
            }
            links.all(QuickLinks::onlyAudio) -> save(links, name, "audio")
            else -> ask(links, name)
        }
    }

    private fun ask(links: List<String>, name: String) = setContent {
        SealTheme {
            Box(
                Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() },
                contentAlignment = Alignment.BottomCenter,
            ) {
                Surface(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)
                        .clickable(remember { MutableInteractionSource() }, null) {},
                    shape = RoundedCornerShape(28.dp),
                    tonalElevation = 6.dp,
                    shadowElevation = 12.dp,
                ) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Download rápido", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (links.size > 1) "${links.size} links" else name.ifBlank { links.first() },
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = { save(links, name, "video") }, enabled = !saving,
                                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                            ) { Text("Vídeo") }
                            Button(
                                onClick = { save(links, name, "audio") }, enabled = !saving,
                                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                            ) { Text("Música") }
                        }
                        TextButton(onClick = { openApp(links.first()) }, enabled = !saving) { Text("Abrir no app") }
                    }
                }
            }
        }
    }

    private fun save(links: List<String>, name: String, mode: String) {
        if (saving) return
        saving = true
        val entries = JSONArray()
        links.forEach { entries.put(JSONObject().put("url", it).put("title", if (links.size == 1) name else "")) }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val engine = DownloadEngine.get(applicationContext)
                    engine.enqueue(entries, mode, null) to engine.pending()
                }
            }
            result.onSuccess { (added, pending) ->
                toast(
                    when {
                        added == 0 -> "Já está na fila"
                        pending > 1 -> "Na fila. $pending pedidos aguardando."
                        else -> "Na fila. Já vai começar."
                    }
                )
                // O link já está guardado; a atualização obrigatória aparece em seguida.
                if (AppUpdate.required.value != null) openApp(null) else finish()
            }.onFailure {
                saving = false
                toast("Não consegui guardar na fila. Tente de novo.")
                if (links.all(QuickLinks::onlyAudio)) finish()
            }
        }
    }

    private fun openApp(link: String?) {
        val open = Intent(this, WebUiActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (link != null) open.setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        startActivity(open)
        finish()
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
}

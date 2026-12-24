package com.abobi.video.downloader.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Cobre o app inteiro e consome os toques: não há como fechar sem atualizar. */
@Composable
fun UpdateGate(
    required: AppUpdate.Required,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onBrowser: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Atualização obrigatória", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "Saiu a versão ${required.version}. Para continuar usando o app, instale a atualização.",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            when (val step = required.step) {
                is AppUpdate.Step.Downloading -> {
                    LinearProgressIndicator(progress = { step.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                    Text("Baixando a atualização: ${step.percent}%")
                }
                AppUpdate.Step.Ready -> {
                    Button(onClick = onInstall, modifier = Modifier.fillMaxWidth()) { Text("Instalar agora") }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Se o Android pedir, permita instalar apps desta fonte e toque em Atualizar.",
                        style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                    )
                }
                AppUpdate.Step.Failed -> {
                    Text("Não consegui baixar a atualização. Confira a internet.", textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("Tentar de novo") }
                    TextButton(onClick = onBrowser) { Text("Baixar pelo navegador") }
                }
            }
        }
    }
}

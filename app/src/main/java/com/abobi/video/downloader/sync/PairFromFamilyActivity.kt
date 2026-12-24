package com.abobi.video.downloader.sync

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject

/**
 * Pareamento iniciado pelo KA Família, que já tem o endereço e o token de acesso: aqui só se digita
 * a senha. Aceita apenas chamadas do próprio KA Família (startActivityForResult).
 */
class PairFromFamilyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val family = intent.getStringExtra("ka_family").orEmpty()
        if (callingPackage != "com.caduco.kafamilia" || family.isEmpty()) {
            finish()
            return
        }
        val pin = EditText(this).apply {
            hint = "Senha"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Enviar downloads ao servidor")
            .setMessage("Digite a senha para conectar. Os próximos downloads serão enviados sozinhos.")
            .setView(pin)
            .setPositiveButton("Conectar", null)
            .setNegativeButton("Cancelar") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setOnClickListener {
            button.isEnabled = false
            val body = JSONObject()
                .put("url", intent.getStringExtra("ka_url").orEmpty())
                .put("url2", intent.getStringExtra("ka_url2").orEmpty())
                .put("familyToken", family)
                .put("pin", pin.text.toString())
            Thread {
                val result = runCatching { SyncApi.pairFromFamily(body) }
                    .getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName) }
                runOnUiThread {
                    if (result.optBoolean("ok")) {
                        Toast.makeText(this, "Conectado ao servidor.", Toast.LENGTH_LONG).show()
                        setResult(RESULT_OK)
                        dialog.dismiss()
                        finish()
                    } else {
                        button.isEnabled = true
                        Toast.makeText(this, result.optString("error", "Não foi possível conectar."), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }
}

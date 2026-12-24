package com.abobi.video.downloader.sync

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject

/**
 * Conexão iniciada pelo KA Família, que já tem o endereço e o token da família: aqui a pessoa só
 * escolhe o próprio perfil e, se ele tiver senha, digita. Aceita apenas chamadas do KA Família.
 */
class PairFromFamilyActivity : Activity() {
    private val urls by lazy { listOf("ka_url", "ka_url2").mapNotNull { intent.getStringExtra(it) }.filter { it.isNotBlank() } }
    private val family by lazy { intent.getStringExtra("ka_family").orEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (callingPackage != "com.caduco.kafamilia" || family.isEmpty()) {
            finish()
            return
        }
        Thread {
            val people = runCatching { SyncApi.profiles(urls, family) }.getOrNull().orEmpty()
            runOnUiThread { if (!isFinishing) choose(people) }
        }.start()
    }

    private fun choose(people: List<FamilyProfile>) {
        if (people.isEmpty()) return fail("O servidor não respondeu. Tente de novo em instantes.")
        AlertDialog.Builder(this)
            .setTitle("Quem usa este celular?")
            .setItems(people.map { it.name }.toTypedArray()) { _, i ->
                if (people[i].hasPin) askPin(people[i]) else connect(people[i], "")
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun askPin(person: FamilyProfile) {
        val pin = EditText(this).apply {
            hint = "Senha"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle(person.name)
            .setMessage("Digite a sua senha do KA Família.")
            .setView(pin)
            .setPositiveButton("Conectar") { _, _ -> connect(person, pin.text.toString()) }
            .setNegativeButton("Cancelar") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun connect(person: FamilyProfile, pin: String) {
        Thread {
            val result = runCatching { SyncApi.pair(urls, family, person, pin) }
                .getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (result.optBoolean("ok")) {
                    Toast.makeText(this, "Conectado ao servidor.", Toast.LENGTH_LONG).show()
                    setResult(RESULT_OK)
                    finish()
                } else {
                    val message = result.optString("error", "Não foi possível conectar.")
                    if (person.hasPin) {
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        askPin(person)
                    } else fail(message)
                }
            }
        }.start()
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}

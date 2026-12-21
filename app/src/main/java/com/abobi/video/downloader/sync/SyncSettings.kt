package com.abobi.video.downloader.sync

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifra os segredos do pareamento com uma chave AES-256-GCM do Android Keystore.
 * A chave não sai do aparelho e não entra em backup; se for perdida (restauração em outro
 * aparelho, limpeza de credenciais), o texto cifrado simplesmente deixa de abrir e o app
 * pede um novo pareamento.
 */
object SecretBox {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "vd_sync_secrets_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    fun decrypt(blob: String): String? = runCatching {
        val (iv, ct) = blob.split(":", limit = 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()
}

/**
 * Preferências da sincronização. Os segredos (token da sessão, token de acesso e PIN para
 * renovar) ficam cifrados; nada disso entra no código, no repositório ou em log.
 */
class SyncSettings(context: Context) : SecretStore {
    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences("sync_settings", Context.MODE_PRIVATE)
    private val secrets: SharedPreferences = context.applicationContext
        .getSharedPreferences("sync_secrets", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) {
            if (v && !prefs.getBoolean("enabled", false) && enabledSince == 0L) {
                prefs.edit().putLong("enabled_since", System.currentTimeMillis()).apply()
            }
            prefs.edit().putBoolean("enabled", v).apply()
        }

    var deleteLocal: Boolean
        get() = prefs.getBoolean("delete_local", true)
        set(v) = prefs.edit().putBoolean("delete_local", v).apply()

    var autoRenew: Boolean
        get() = prefs.getBoolean("auto_renew", true)
        set(v) = prefs.edit().putBoolean("auto_renew", v).apply()

    /** Só arquivos modificados depois deste instante entram pela varredura (0 = todos). */
    var enabledSince: Long
        get() = prefs.getLong("enabled_since", 0L)
        set(v) = prefs.edit().putLong("enabled_since", v).apply()

    var urls: List<String>
        get() = (prefs.getString("urls", "") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString("urls", v.joinToString("\n")).apply()

    val deviceId: String
        get() = prefs.getString("device_id", null) ?: ("vd-" + UUID.randomUUID().toString().replace("-", "").take(20))
            .also { prefs.edit().putString("device_id", it).apply() }

    val deviceName: String get() = "VideoDownloader ${Build.MODEL ?: "Android"}".take(60)

    var pairedAt: Long
        get() = prefs.getLong("paired_at", 0L)
        set(v) = prefs.edit().putLong("paired_at", v).apply()

    var lastLink: LinkState
        get() = runCatching { LinkState.valueOf(prefs.getString("last_link", "IDLE") ?: "IDLE") }.getOrDefault(LinkState.IDLE)
        set(v) = prefs.edit().putString("last_link", v.name).putLong("last_link_at", System.currentTimeMillis()).apply()

    val lastLinkAt: Long get() = prefs.getLong("last_link_at", 0L)

    var lastEndpoint: String
        get() = prefs.getString("last_endpoint", "") ?: ""
        set(v) = prefs.edit().putString("last_endpoint", v).apply()

    val paired: Boolean get() = !token().isNullOrEmpty() && urls.isNotEmpty()

    fun config(): SyncConfig = SyncConfig(
        enabled = enabled,
        deleteLocalAfterVerified = deleteLocal,
        urls = urls,
        autoRenew = autoRenew,
    )

    // ------------------------------------------------------------------ SecretStore
    override fun token(): String? = secrets.getString("token", null)?.let(SecretBox::decrypt)

    override fun saveToken(token: String?) {
        secrets.edit().apply {
            if (token == null) remove("token") else putString("token", SecretBox.encrypt(token))
        }.apply()
    }

    fun saveRenewal(familyToken: String, pin: String) {
        secrets.edit()
            .putString("family", SecretBox.encrypt(familyToken))
            .putString("pin", SecretBox.encrypt(pin))
            .apply()
    }

    override fun renewal(): Renewal? {
        val family = secrets.getString("family", null)?.let(SecretBox::decrypt) ?: return null
        val pin = secrets.getString("pin", null)?.let(SecretBox::decrypt) ?: return null
        return Renewal(family, pin, deviceId, deviceName)
    }

    val hasRenewal: Boolean get() = secrets.contains("family") && secrets.contains("pin")

    override fun clearRenewal() {
        secrets.edit().remove("family").remove("pin").apply()
    }

    /** Esquece sessão, credenciais de renovação e endereços. A fila de envio é mantida. */
    fun unpair() {
        secrets.edit().clear().apply()
        prefs.edit().remove("urls").remove("paired_at").apply()
    }
}

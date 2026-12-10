package com.nuvio.app.core.storage

import android.content.SharedPreferences
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import android.os.Build
import java.io.IOException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * String values sealed with an AES-GCM key from the Android Keystore, for the stores that hold credentials
 * (MDBList, media servers, Simkl).
 *
 * A broken keystore (cheap TV boxes: key generation throws ProviderException; the TV app crashed three times in a
 * day) never reaches the caller: existing key, STANDARD spec, one SIMPLIFIED retry ([KeystoreKeySource]); if all
 * fail the value is kept UNSEALED in the same private preferences (`plain.<key>`), the downgrade is recorded in
 * `keystore_health` and counted once as `keystore_degraded` (store name, stage, exception class, SDK int; no values).
 * In degraded mode the value is app-private but NOT encrypted at rest; never describe it as encrypted.
 *
 * Bytes that cannot be opened because the KEYSTORE failed are kept; only bytes that fail authentication
 * (tampered, copied under another key name, key replaced) are dropped.
 */
internal class ProtectedPreferenceStore(
    private val preferences: SharedPreferences,
    private val health: SharedPreferences,
    private val storeName: String,
    private val keyAlias: String,
    keySource: KeystoreKeySource = androidKeySource(keyAlias),
    private val onDegraded: (store: String, failure: KeystoreFailure) -> Unit = { store, failure -> reportDegraded(store, failure) },
) {
    private val sealer = KeystoreSealer(keySource)
    private val lock = Any()

    fun read(key: String): String? = synchronized(lock) {
        val value = preferences.getString(key, null)
        if (value != null) {
            val parts = value.split('.', limit = 2)
            val iv = parts.getOrNull(0)?.let(::decodeOrNull)
            val body = parts.getOrNull(1)?.let(::decodeOrNull)
            if (iv == null || body == null) return@synchronized dropCorrupt(key)
            when (val opened = sealer.open(aad(key), iv, body)) {
                is OpenResult.Opened -> return@synchronized opened.plain.toString(Charsets.UTF_8)
                OpenResult.Corrupt -> return@synchronized dropCorrupt(key)
                is OpenResult.KeyUnavailable -> noteDegraded(opened.failure)
            }
        }
        preferences.getString(PLAIN + key, null)
    }

    /** [durable] true waits for the disk (commit) and throws [IOException] on failure; false uses apply(). */
    fun write(key: String, value: String?, durable: Boolean = true) = synchronized(lock) {
        val editor = preferences.edit()
        if (value == null) {
            editor.remove(key).remove(PLAIN + key)
        } else {
            when (val sealed = sealer.seal(aad(key), value.toByteArray(Charsets.UTF_8))) {
                is SealResult.Sealed -> editor.putString(key, "${encode(sealed.iv)}.${encode(sealed.ciphertext)}").remove(PLAIN + key)
                is SealResult.Unavailable -> {
                    noteDegraded(sealed.failure)
                    editor.putString(PLAIN + key, value).remove(key)
                }
            }
        }
        if (durable) {
            if (!editor.commit()) throw IOException("Unable to save protected credentials")
        } else {
            editor.apply()
        }
    }

    fun clear() = synchronized(lock) {
        if (!preferences.edit().clear().commit()) throw IOException("Unable to clear protected credentials")
    }

    val isDegraded: Boolean get() = health.getBoolean("degraded.$storeName", false)

    private fun dropCorrupt(key: String): String? {
        if (!preferences.edit().remove(key).commit()) throw IOException("Unable to clear protected credentials")
        return null
    }

    private fun noteDegraded(failure: KeystoreFailure) {
        runCatching {
            if (!health.getBoolean("degraded.$storeName", false)) health.edit().putBoolean("degraded.$storeName", true).commit()
            if (!health.getBoolean("reported.$storeName", false)) {
                health.edit().putBoolean("reported.$storeName", true).commit()
                onDegraded(storeName, failure)
            }
        }
    }

    private fun aad(key: String) = "$keyAlias:$key".toByteArray(Charsets.UTF_8)
    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decodeOrNull(value: String): ByteArray? = try { Base64.decode(value, Base64.NO_WRAP) } catch (_: IllegalArgumentException) { null }

    companion object {
        /** Key prefix of the unsealed copy; callers that delete keys by name also delete `PLAIN + key`. */
        const val PLAIN = "plain."

        fun androidKeySource(alias: String) = KeystoreKeySource(
            lookup = { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null) as? SecretKey },
            generate = { attempt -> generateAndroidKey(alias, attempt) },
        )

        private fun generateAndroidKey(alias: String, attempt: KeyAttempt): SecretKey {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .apply { if (attempt == KeyAttempt.SIMPLIFIED) setKeySize(128) }
                .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(spec)
                generateKey()
            }
        }

        private fun reportDegraded(store: String, failure: KeystoreFailure) {
            runCatching {
                TelemetryAccess.emit(
                    "keystore_degraded",
                    mapOf(
                        "store" to store,
                        "stage" to failure.stage.name.lowercase(),
                        "error" to failure.errorClass,
                        "sdk" to Build.VERSION.SDK_INT,
                    ),
                )
            }
        }
    }
}

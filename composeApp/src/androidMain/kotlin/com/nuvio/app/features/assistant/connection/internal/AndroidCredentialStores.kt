package com.nuvio.app.features.assistant.connection.internal

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.app.features.assistant.connection.api.ChatGptCredential
import com.nuvio.app.features.assistant.connection.api.ChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.api.SecureStorageUnavailableException
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.api.SiwcInstallStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The ChatGPT session on Android: the record is sealed with AES-256-GCM under a key that lives in the Android
 * Keystore (never extractable) and the sealed bytes sit in app-private SharedPreferences. Same pattern as the
 * MDBList credential store, with its own key alias. The record's name is bound in as AAD. NO plaintext fallback:
 * when the Keystore cannot seal, [save] throws [SecureStorageUnavailableException] (sign-in then reports it).
 * A blob that cannot be opened (key lost after a restore or a screen-lock reset) reads as signed out and is removed.
 * `android:allowBackup="false"`, and the key never leaves the device, so a restored blob would be unreadable anyway.
 */
internal class AndroidChatGptCredentialStore(context: Context) : ChatGptCredentialStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()

    override suspend fun load(): ChatGptCredential? = lock.withLock {
        withContext(Dispatchers.IO) {
            val stored = prefs.getString(RECORD, null) ?: return@withContext null
            try {
                json.decodeFromString(ChatGptCredential.serializer(), open(stored))
            } catch (_: Exception) {
                prefs.edit().remove(RECORD).commit()
                null
            }
        }
    }

    override suspend fun save(credential: ChatGptCredential) = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val sealed = seal(json.encodeToString(ChatGptCredential.serializer(), credential))
                if (!prefs.edit().putString(RECORD, sealed).commit()) throw SecureStorageUnavailableException("preferences refused the write")
            } catch (e: SecureStorageUnavailableException) {
                throw e
            } catch (_: Exception) {
                throw SecureStorageUnavailableException("the Android Keystore could not seal the assistant session")
            }
        }
    }

    override suspend fun clear() = lock.withLock {
        withContext(Dispatchers.IO) {
            prefs.edit().clear().commit()
            runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS_CREDENTIAL) }
            Unit
        }
    }

    private fun seal(plain: String): String = AndroidKeystoreSeal.seal(ALIAS_CREDENTIAL, RECORD, plain)
    private fun open(stored: String): String = AndroidKeystoreSeal.open(ALIAS_CREDENTIAL, RECORD, stored)

    private companion object {
        const val FILE = "tuvora_assistant_chatgpt"
        const val RECORD = "chatgpt-session"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS_CREDENTIAL = "com.nuvio.media.assistant.chatgpt.v1"
    }
}

/** The non-secret install record (host id + issued client id) in app-private SharedPreferences. */
internal class AndroidSiwcInstallStore(context: Context) : SiwcInstallStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("tuvora_assistant_install", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun read(): SiwcInstallRecord? = withContext(Dispatchers.IO) {
        prefs.getString("install", null)?.let { runCatching { json.decodeFromString(SiwcInstallRecord.serializer(), it) }.getOrNull() }
    }

    override suspend fun write(record: SiwcInstallRecord) = withContext(Dispatchers.IO) {
        check(prefs.edit().putString("install", json.encodeToString(SiwcInstallRecord.serializer(), record)).commit()) { "could not save the install record" }
    }
}

/** AES-256-GCM under an AndroidKeyStore key: `<iv>.<ciphertext+tag>` in base64, the record name bound as AAD. */
internal object AndroidKeystoreSeal {
    private const val KEYSTORE = "AndroidKeyStore"

    fun seal(alias: String, name: String, plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(alias))
        cipher.updateAAD("$alias:$name".toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return "${b64(cipher.iv)}.${b64(encrypted)}"
    }

    fun open(alias: String, name: String, stored: String): String {
        val parts = stored.split('.', limit = 2)
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, unb64(parts[0])))
        cipher.updateAAD("$alias:$name".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(unb64(parts[1])).toString(Charsets.UTF_8)
    }

    private fun key(alias: String): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun b64(v: ByteArray) = Base64.encodeToString(v, Base64.NO_WRAP)
    private fun unb64(v: String) = Base64.decode(v, Base64.NO_WRAP)
}

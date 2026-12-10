package com.nuvio.app.features.simkl

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.storage.ProtectedPreferenceStore
import java.security.MessageDigest
import java.security.SecureRandom

internal actual object SimklPlatformClock {
    actual fun nowEpochMs(): Long = System.currentTimeMillis()
}

internal actual object SimklPkceCrypto {
    private val secureRandom = SecureRandom()

    actual fun secureRandomBytes(size: Int): ByteArray =
        ByteArray(size).also(secureRandom::nextBytes)

    actual fun sha256(value: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(value)
}

internal actual object SimklAuthStorage {
    private const val PREFERENCES_NAME = "nuvio_simkl_auth"
    private const val METADATA_KEY = "simkl_auth_metadata"
    private const val ACCESS_TOKEN_KEY = "simkl_access_token"
    private const val CODE_VERIFIER_KEY = "simkl_code_verifier"
    private const val KEY_ALIAS = "nuvio.simkl.credentials.v1"

    private var preferences: SharedPreferences? = null
    private var protectedStore: ProtectedPreferenceStore? = null

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences = prefs
        protectedStore = ProtectedPreferenceStore(
            preferences = prefs,
            health = context.applicationContext.getSharedPreferences("keystore_health", Context.MODE_PRIVATE),
            storeName = "simkl",
            keyAlias = KEY_ALIAS,
        )
    }

    actual fun loadMetadataPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(METADATA_KEY), null)

    actual fun saveMetadataPayload(payload: String) {
        preferences?.edit()?.putString(ProfileScopedKey.of(METADATA_KEY), payload)?.apply()
    }

    actual fun loadAccessToken(): String? = loadEncrypted(ACCESS_TOKEN_KEY)

    actual fun saveAccessToken(value: String?) = saveEncrypted(ACCESS_TOKEN_KEY, value)

    actual fun loadCodeVerifier(): String? = loadEncrypted(CODE_VERIFIER_KEY)

    actual fun saveCodeVerifier(value: String?) = saveEncrypted(CODE_VERIFIER_KEY, value)

    actual fun removeProfile(profileId: Int) {
        preferences?.edit()
            ?.remove(ProfileScopedKey.of(METADATA_KEY, profileId))
            ?.remove(ProfileScopedKey.of(ACCESS_TOKEN_KEY, profileId))
            ?.remove(ProfileScopedKey.of(CODE_VERIFIER_KEY, profileId))
            ?.remove(ProtectedPreferenceStore.PLAIN + ProfileScopedKey.of(ACCESS_TOKEN_KEY, profileId))
            ?.remove(ProtectedPreferenceStore.PLAIN + ProfileScopedKey.of(CODE_VERIFIER_KEY, profileId))
            ?.apply()
    }

    private fun loadEncrypted(key: String): String? = protectedStore?.read(ProfileScopedKey.of(key))

    private fun saveEncrypted(key: String, value: String?) {
        val scopedKey = ProfileScopedKey.of(key)
        // Writes were apply() (async) before: kept, the keystore round trip is the only blocking part left.
        protectedStore?.write(scopedKey, value?.takeUnless { it.isBlank() }, durable = false)
    }
}

package com.tuvora.tvos.assistant

import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.features.assistant.api.ApplePairingCrypto
import com.nuvio.app.features.assistant.api.ApplePairingCryptoBridge
import com.nuvio.app.features.assistant.api.AssistantPrefsPort
import com.nuvio.app.features.assistant.api.ChatHistoryStore
import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import com.nuvio.app.features.assistant.connection.api.createIosChatGptConnection
import com.nuvio.app.features.assistant.connection.api.createIosPairingCrypto
import com.nuvio.app.features.assistant.connection.internal.HandoverAcceptance
import com.nuvio.app.features.assistant.connection.internal.IosAuthCrypto
import com.nuvio.app.features.assistant.connection.internal.IosJwsVerifier
import com.nuvio.app.features.assistant.internal.FileBackedAssistantPrefs
import com.nuvio.app.features.assistant.internal.FileBackedChatHistoryStore
import com.nuvio.app.features.assistant.internal.IosPrivateTextFiles
import com.nuvio.app.features.assistant.internal.PrivateTextFiles
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.timeIntervalSince1970

/*
 * Apple TV's OS mechanisms for Ask. Apple TV compiles NuvioMobile `iosMain`, so it REUSES the phone's (lane P2):
 * the Keychain credential store (`AfterFirstUnlockThisDeviceOnly`, no plaintext fallback), the CryptoKit pairing
 * bridge, RS256 via Security.framework. This is the ONE file that names those factories, so a rename there changes
 * only this file. What differs on a TV is said here:
 *  - no browser and no loopback: the pairing replaces sign-in (TvPairingSignIn), so the phone's browser/loopback
 *    doors are registered as "not on this device" by Swift and never called;
 *  - tvOS has no writable Application Support: chats live in Caches (purgeable — the system may drop them while the
 *    app is closed; named gap), and the two small choices go to the durable user-defaults tier.
 */
internal object TvAskPlatform {
    /** The shared connection over the Keychain; its `signIn` is replaced by the pairing. */
    fun connection(): ChatGptConnection = TvPairingSignIn(createIosChatGptConnection(telemetryPlatform = "apple_tv"))

    fun pairingCrypto(): PairingCrypto = createIosPairingCrypto()

    /** For the XCTest conformance run: the real CryptoKit bridge Swift hands in. */
    fun pairingCrypto(bridge: ApplePairingCryptoBridge): PairingCrypto = ApplePairingCrypto(bridge, IosAuthCrypto::secureRandomBytes)

    /** §1 step 5: OpenAI's discovery + JWKS, then the ID token as a normal sign-in checks it. */
    fun acceptance(): HandoverAcceptance = HandoverAcceptance(
        HttpClient(Darwin) {
            install(HttpTimeout) {
                connectTimeoutMillis = 30_000
                requestTimeoutMillis = 60_000
            }
            expectSuccess = false
        },
        IosJwsVerifier,
    ) { NSDate().timeIntervalSince1970.toLong() }

    fun history(): ChatHistoryStore = FileBackedChatHistoryStore(IosPrivateTextFiles(cachesDirectory() + "/assistant"))

    fun prefs(profileId: () -> String?): AssistantPrefsPort = FileBackedAssistantPrefs(DefaultsTextFiles, profileId)

    private fun cachesDirectory(): String =
        NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String ?: "."

    /** The prefs "file" as one user-defaults value under [TvAskStorage.PREFS_KEY_PREFIX] (durable tier). */
    private object DefaultsTextFiles : PrivateTextFiles {
        private fun key(name: String) = TvAskStorage.PREFS_KEY_PREFIX + name
        override fun read(name: String): String? = NSUserDefaults.standardUserDefaults.stringForKey(key(name))
        override fun write(name: String, text: String) = NSUserDefaults.standardUserDefaults.setObject(text, forKey = key(name))
        override fun delete(name: String) = NSUserDefaults.standardUserDefaults.removeObjectForKey(key(name))
    }
}

/** `assistant_pairing_create` / `take` / `cancel` over the app's Supabase session (authenticated-only RPCs). */
internal object SupabaseTvPairingRelay : TvPairingRelay {
    override suspend fun create(tvLabel: String, tvPublicKey: String): TvPairingCreated = try {
        TvPairingWire.created(
            rpc("assistant_pairing_create", buildJsonObject { put("p_tv_label", tvLabel); put("p_tv_public_key", tvPublicKey) }),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        TvPairingCreated.Refused(TvPairingWire.createRefusal(e.message))
    }

    override suspend fun take(pairingId: String): TvPairingTake =
        TvPairingWire.take(rpc("assistant_pairing_take", buildJsonObject { put("p_id", pairingId) }))

    /** `returns void`: nothing to decode. */
    override suspend fun cancel(pairingId: String) {
        SupabaseProvider.client.postgrest.rpc("assistant_pairing_cancel", buildJsonObject { put("p_id", pairingId) })
    }

    private suspend fun rpc(name: String, params: kotlinx.serialization.json.JsonObject): JsonElement =
        SupabaseProvider.client.postgrest.rpc(name, params).decodeAs<JsonElement>()
}

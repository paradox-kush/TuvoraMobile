package com.nuvio.app.features.assistant.connection.api

import android.app.Activity
import android.content.Context
import com.nuvio.app.features.assistant.api.AndroidPairingCrypto
import com.nuvio.app.features.assistant.api.AssistantPrefsPort
import com.nuvio.app.features.assistant.api.ChatHistoryStore
import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.connection.internal.AndroidAuthCrypto
import com.nuvio.app.features.assistant.connection.internal.AndroidChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.internal.AndroidJwsVerifier
import com.nuvio.app.features.assistant.connection.internal.AndroidLoopbackListener
import com.nuvio.app.features.assistant.connection.internal.AndroidSiwcInstallStore
import com.nuvio.app.features.assistant.connection.internal.ConnectionPlatform
import com.nuvio.app.features.assistant.connection.internal.CustomTabBrowserLauncher
import com.nuvio.app.features.assistant.connection.internal.DefaultChatGptConnection
import com.nuvio.app.features.assistant.connection.internal.ShortServiceKeepAlive
import com.nuvio.app.features.assistant.connection.internal.SiwcAuthorizationFlow
import com.nuvio.app.features.assistant.internal.AndroidPrivateTextFiles
import com.nuvio.app.features.assistant.internal.AssistantDeadlines
import com.nuvio.app.features.assistant.internal.FileBackedAssistantPrefs
import com.nuvio.app.features.assistant.internal.FileBackedChatHistoryStore
import com.nuvio.app.features.assistant.internal.pairing.TvAuthorizationSigner
import com.nuvio.app.features.assistant.internal.pairing.asTvAuthorizer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/*
 * The Android side of Ask's platform mechanisms, called once each from the composition root (the UI lane wires
 * them; none is wired here). Every factory takes what it needs as parameters, so this feature names no foreign global.
 */

/**
 * The phone's ChatGPT connection: Custom Tab + loopback listener held by a `shortService` foreground service,
 * Keystore-sealed credential store. Sign-in waits 3 minutes (DR-53, phone).
 *
 * The HTTP client has NO client-wide or engine-wide request timeout (OkHttp's 10 s read default would cut a long
 * answer): each text call sets its own 60 s limit and the stream is bounded by its 25 s stall deadline.
 */
fun createAndroidChatGptConnection(context: Context, currentActivity: () -> Activity?): ChatGptConnection =
    DefaultChatGptConnection(
        platform(context, currentActivity, AndroidChatGptCredentialStore(context)),
        signInWait = AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE).milliseconds,
        onConnected = AssistantConnectedTelemetry.reporter("android", com.nuvio.app.core.telemetry.api.TelemetryAccess::emit),
    )

/**
 * "Connect a TV", signer side: a SEPARATE authorization run through the same flow. It is built with a credential
 * store that refuses every call, so it cannot read, refresh or overwrite this phone's own session.
 */
fun createAndroidSignerAuthorization(
    context: Context,
    currentActivity: () -> Activity?,
    relay: PairingRelayPort,
): SignerAuthorizationPort {
    val platform = platform(context, currentActivity, NoCredentialStore)
    return TvAuthorizationSigner(
        authorizer = SiwcAuthorizationFlow.create(
            platform,
            AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE).milliseconds,
        ).asTvAuthorizer(),
        installs = platform.install,
        authCrypto = AndroidAuthCrypto,
        crypto = AndroidPairingCrypto(),
        relay = relay,
    )
}

fun createAndroidPairingCrypto(): PairingCrypto = AndroidPairingCrypto()

/** Chats per profile, on this device only. */
fun createAndroidChatHistoryStore(context: Context): ChatHistoryStore = FileBackedChatHistoryStore(AndroidPrivateTextFiles(context))

/** Choices on this device; the watch-history switch follows [activeProfileId] at every call. */
fun createAndroidAssistantPrefs(context: Context, activeProfileId: () -> String?): AssistantPrefsPort =
    FileBackedAssistantPrefs(AndroidPrivateTextFiles(context), activeProfileId)

private fun platform(context: Context, currentActivity: () -> Activity?, credentials: ChatGptCredentialStore): ConnectionPlatform {
    val app = context.applicationContext
    return ConnectionPlatform(
        http = HttpClient(OkHttp) {
            engine {
                config {
                    readTimeout(0, TimeUnit.MILLISECONDS)
                    callTimeout(0, TimeUnit.MILLISECONDS)
                    followRedirects(false)
                }
            }
            install(HttpTimeout) {
                connectTimeoutMillis = 30_000
                socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            }
            expectSuccess = false
            followRedirects = false
        },
        credentials = credentials,
        install = AndroidSiwcInstallStore(app),
        crypto = AndroidAuthCrypto,
        jws = AndroidJwsVerifier,
        browser = CustomTabBrowserLauncher(app, currentActivity),
        loopback = AndroidLoopbackListener(ShortServiceKeepAlive(app)),
        nowEpochSeconds = { System.currentTimeMillis() / 1000 },
    )
}

/** For the signer: any use is a bug (the TV's authorization is never stored here), so it fails loudly. */
private object NoCredentialStore : ChatGptCredentialStore {
    override suspend fun load(): ChatGptCredential? = error("the TV authorization never reads the device's credential")
    override suspend fun save(credential: ChatGptCredential) = error("the TV authorization never writes the device's credential")
    override suspend fun clear() = error("the TV authorization never clears the device's credential")
}

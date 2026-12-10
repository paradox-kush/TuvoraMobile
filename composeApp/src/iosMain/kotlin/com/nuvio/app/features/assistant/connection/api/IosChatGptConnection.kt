package com.nuvio.app.features.assistant.connection.api

import com.nuvio.app.features.assistant.api.ApplePairingCrypto
import com.nuvio.app.features.assistant.api.AssistantPrefsPort
import com.nuvio.app.features.assistant.api.ChatHistoryStore
import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.connection.internal.AppleAssistantBridge
import com.nuvio.app.features.assistant.connection.internal.ConnectionPlatform
import com.nuvio.app.features.assistant.connection.internal.DefaultChatGptConnection
import com.nuvio.app.features.assistant.connection.internal.IosAuthCrypto
import com.nuvio.app.features.assistant.connection.internal.IosBrowserLauncher
import com.nuvio.app.features.assistant.connection.internal.IosChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.internal.IosJwsVerifier
import com.nuvio.app.features.assistant.connection.internal.IosLoopbackListener
import com.nuvio.app.features.assistant.connection.internal.IosSiwcInstallStore
import com.nuvio.app.features.assistant.connection.internal.SiwcAuthorizationFlow
import com.nuvio.app.features.assistant.internal.AssistantDeadlines
import com.nuvio.app.features.assistant.internal.FileBackedAssistantPrefs
import com.nuvio.app.features.assistant.internal.FileBackedChatHistoryStore
import com.nuvio.app.features.assistant.internal.IosPrivateTextFiles
import com.nuvio.app.features.assistant.internal.pairing.TvAuthorizationSigner
import com.nuvio.app.features.assistant.internal.pairing.asTvAuthorizer
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.timeIntervalSince1970
import kotlin.time.Duration.Companion.milliseconds

/*
 * The iPhone/iPad side of Ask's platform mechanisms. Called once each from the composition root (the UI lane wires
 * them; none is wired here). Swift registers its three doors at launch (iosApp: AssistantBridges.swift):
 * `AppleAssistantBridge.register(browser, loopback, crypto)`: the in-app browser, the NWListener and CryptoKit.
 */

/**
 * The phone's ChatGPT connection: in-app `SFSafariViewController` + a loopback `NWListener` (Swift), Keychain
 * credential store. Sign-in waits 3 minutes (DR-53, phone). [telemetryPlatform] names the device in
 * `assistant_connected`: `ios` here, `apple_tv` when :tvosCore builds the Apple TV's connection from this factory.
 */
fun createIosChatGptConnection(telemetryPlatform: String = "ios"): ChatGptConnection = DefaultChatGptConnection(
    platform(IosChatGptCredentialStore()),
    signInWait = AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE).milliseconds,
    onConnected = AssistantConnectedTelemetry.reporter(telemetryPlatform, com.nuvio.app.core.telemetry.api.TelemetryAccess::emit),
)

/** "Connect a TV", signer side: a SEPARATE authorization; its platform has a credential store that refuses every call. */
fun createIosSignerAuthorization(relay: PairingRelayPort): SignerAuthorizationPort {
    val platform = platform(NoCredentialStore)
    return TvAuthorizationSigner(
        authorizer = SiwcAuthorizationFlow.create(
            platform,
            AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE).milliseconds,
        ).asTvAuthorizer(),
        installs = platform.install,
        authCrypto = IosAuthCrypto,
        crypto = createIosPairingCrypto(),
        relay = relay,
    )
}

fun createIosPairingCrypto(): PairingCrypto = ApplePairingCrypto(
    AppleAssistantBridge.crypto() ?: error("the CryptoKit bridge is not registered (iosApp: AssistantBridges.swift)"),
    IosAuthCrypto::secureRandomBytes,
)

/** Chats per profile, on this device only (Application Support, excluded from backups). */
fun createIosChatHistoryStore(): ChatHistoryStore = FileBackedChatHistoryStore(IosPrivateTextFiles(directory()))

/** Choices on this device; the watch-history switch follows [activeProfileId] at every call. */
fun createIosAssistantPrefs(activeProfileId: () -> String?): AssistantPrefsPort =
    FileBackedAssistantPrefs(IosPrivateTextFiles(directory()), activeProfileId)

private fun directory(): String {
    val base = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String ?: "."
    return "$base/assistant"
}

private fun platform(credentials: ChatGptCredentialStore) = ConnectionPlatform(
    http = HttpClient(Darwin) {
        // No client-wide request limit: each text call sets its own 60 s, the stream its 25 s stall deadline.
        install(HttpTimeout) {
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
        expectSuccess = false
        followRedirects = false
    },
    credentials = credentials,
    install = IosSiwcInstallStore(),
    crypto = IosAuthCrypto,
    jws = IosJwsVerifier,
    browser = IosBrowserLauncher(),
    loopback = IosLoopbackListener(),
    nowEpochSeconds = { NSDate().timeIntervalSince1970.toLong() },
)

private object NoCredentialStore : ChatGptCredentialStore {
    override suspend fun load(): ChatGptCredential? = error("the TV authorization never reads the device's credential")
    override suspend fun save(credential: ChatGptCredential) = error("the TV authorization never writes the device's credential")
    override suspend fun clear() = error("the TV authorization never clears the device's credential")
}

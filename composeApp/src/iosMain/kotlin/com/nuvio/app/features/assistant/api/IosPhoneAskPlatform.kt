package com.nuvio.app.features.assistant.api

import com.nuvio.app.features.assistant.connection.api.createIosAssistantPrefs
import com.nuvio.app.features.assistant.connection.api.createIosChatGptConnection
import com.nuvio.app.features.assistant.connection.api.createIosChatHistoryStore
import com.nuvio.app.features.assistant.connection.api.createIosSignerAuthorization
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import platform.Foundation.NSLocale
import platform.Foundation.NSURL
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.UIKit.UIApplication

/**
 * iPhone/iPad's half of the phone Ask: in-app Safari + loopback NWListener and the Keychain (Swift bridges registered by
 * `registerAssistantBridges()` in iOSApp.init), on-device stores and the TV signer. Handed to `registerFeatureContributions`.
 */
fun createIosPhoneAskPlatform(): PhoneAskPlatform = PhoneAskPlatform(
    connection = createIosChatGptConnection(),
    toolsHttp = HttpClient(Darwin) {
        install(HttpTimeout) {
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        }
        expectSuccess = false
    },
    history = createIosChatHistoryStore(),
    prefs = { profileId -> createIosAssistantPrefs(profileId) },
    // Built on first use: the CryptoKit bridge is read when the signer is made, and registration may run before Swift
    // has registered it.
    signer = { relay -> LazySigner { createIosSignerAuthorization(relay) } },
    openInBrowser = { url ->
        if (url.startsWith("https://")) NSURL.URLWithString(url)?.let { UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any?>(), null) }
    },
    regionCode = { NSLocale.currentLocale.countryCode?.takeIf { it.isNotBlank() } },
)

private class LazySigner(make: () -> SignerAuthorizationPort) : SignerAuthorizationPort {
    private val real by lazy(make)
    override suspend fun connectTv(pairingId: String, tvPublicKey: String, source: PairingKeySource): TvConnectOutcome =
        real.connectTv(pairingId, tvPublicKey, source)
}

package com.nuvio.app.features.assistant.api

import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import io.ktor.client.HttpClient

/**
 * The OS mechanisms the phone's Ask needs, built by each platform's process entry (Android `NuvioApplication`, iOS
 * `MainViewController`) from its own factories and handed to `registerFeatureContributions`. The composition root
 * adds the app facts (profile, session, device data) and registers the surface. A platform that passes none gets no
 * Ask, never a fake.
 */
class PhoneAskPlatform(
    /** The phone's own ChatGPT session: Custom Tab / in-app Safari + loopback, Keystore / Keychain. */
    val connection: ChatGptConnection,
    /** For `/api/assistant/tools`: no client-wide read or request limit (each call sets its own). */
    val toolsHttp: HttpClient,
    val history: ChatHistoryStore,
    /** The device's choices; the watch-history switch follows the active profile at every call. */
    val prefs: (activeProfileId: () -> String?) -> AssistantPrefsPort,
    /** "Connect a TV": a separate authorization over [PairingRelayPort], never this device's own session. */
    val signer: (PairingRelayPort) -> SignerAuthorizationPort,
    val openInBrowser: (String) -> Unit,
    /** This device's region as the OS reports it (`GB`), or null. */
    val regionCode: () -> String?,
)

/** `/api/assistant/tools` over [http] with the app's Tuvora [session] (the shared Ktor client). */
fun createAssistantTools(http: HttpClient, session: TuvoraSessionPort): AssistantToolsPort =
    com.nuvio.app.features.assistant.internal.endpoint.KtorAssistantTools(http, session)

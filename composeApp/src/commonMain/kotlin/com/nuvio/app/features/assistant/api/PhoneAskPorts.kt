package com.nuvio.app.features.assistant.api

import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import kotlinx.coroutines.flow.StateFlow

/**
 * Port: what decides whether "Ask" is offered on this phone or tablet (D52, mirrors NuvioTV's AssistantEntryPolicy).
 * Fed at the composition root from the profile and backend the app already holds.
 */
interface AskEntryPort {
    /** The active profile is a kids profile; null before a profile is chosen. */
    val activeProfileIsKids: StateFlow<Boolean?>

    /** The app talks to Tuvora's own backend (not a self-hosted one): the tools and the pairing relay exist only there. */
    val onTuvoraBackend: StateFlow<Boolean>

    /**
     * This device holds a real (non-anonymous) Tuvora session. False means no account on this profile (local-only):
     * Ask is still offered, and the sheet shows the sign-in gate (DR-56 F17, owner decision A).
     */
    val signedInToTuvora: StateFlow<Boolean>
}

/**
 * Everything the phone's Ask surface needs, provided at the composition root (`FeatureWiring.kt`). The TV-signer
 * pair ([pairingRelay], [signerAuthorization]; the latter holds the platform's PairingCrypto) is optional: without
 * both this device does not offer "Connect a TV" (the row is absent), never a fake.
 */
class PhoneAskDependencies(
    val connection: ChatGptConnection,
    val tools: AssistantToolsPort,
    val history: ChatHistoryStore,
    val host: AssistantHostPort,
    val prefs: AssistantPrefsPort,
    val entry: AskEntryPort,
    /** Local facts for the device tools (history, progress, stored guide); null = the assistant asks instead. */
    val deviceData: AssistantDeviceDataPort? = null,
    val pairingRelay: PairingRelayPort? = null,
    val signerAuthorization: SignerAuthorizationPort? = null,
)

package com.nuvio.app.features.trackersync.api

import com.nuvio.app.core.contracts.TrackerKind
import com.nuvio.app.core.contracts.TrackerSignIn
import com.nuvio.app.core.contracts.TrackerSignInEventsAccess
import com.nuvio.app.features.trackersync.internal.TrackerPhoneLoginController
import com.nuvio.app.features.trackersync.internal.TrackerSignInCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * "Keep tracker sign-ins in my Tuvora account" (per profile, opt-in, default off) and "Sign in from your phone"
 * for TVs. Backend: nuvio-backend 20261210160000_tracker_tokens.sql + 20261210170000_tracker_sign_in_guard.sql.
 *
 * Tokens are stored on the server as plaintext columns, like every other credential there — never claim encryption.
 * Nothing here logs a token or sends one to telemetry, and no token is ever put in a URL.
 */
object TrackerSignInSyncFeature {
    private var coordinator: TrackerSignInCoordinator? = null
    private var phone: TrackerPhoneLoginController? = null

    /** Process init (composition root). Registers the events port the Trakt/Simkl auth code calls. */
    fun install(ports: TrackerSignInPorts) {
        if (coordinator != null) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = TrackerSignInCoordinator(ports, scope)
        coordinator = c
        phone = TrackerPhoneLoginController(ports, scope)
        TrackerSignInEventsAccess.register(c)
        c.start()
    }

    /** The settings row's state holder; null when the feature is not installed (previews, tests). */
    val settings: TrackerSignInSettings? get() = coordinator

    /** "Sign in from your phone" on TV surfaces; null when the feature is not installed. */
    val phoneLogin: TrackerPhoneLogin? get() = phone
}

/** What the feature needs from the app, adapted at the composition root (it names no foreign object). */
class TrackerSignInPorts(
    /** The device's own sign-ins: read the current one, install one restored from the account. */
    val local: TrackerLocalSessions,
    /** One RPC on the signed-in Supabase client. Throws [TrackerRpcError] on any failure. */
    val rpc: TrackerRpc,
    /** The active profile while a real (non-anonymous) account is signed in on a backend with these RPCs; else null. */
    val activeProfile: StateFlow<Int?>,
    /** tuvora.co base, e.g. "https://tuvora.co" (the approve page is <base>/link/tracker). */
    val webBaseUrl: () -> String,
    val nowEpochMs: () -> Long,
)

interface TrackerLocalSessions {
    fun current(kind: TrackerKind, profileId: Int): TrackerSignIn?

    /** Install [signIn] as this device's sign-in for [kind] on [profileId] WITHOUT reporting it back as a new sign-in. */
    suspend fun install(kind: TrackerKind, profileId: Int, signIn: TrackerSignIn)
}

fun interface TrackerRpc {
    suspend fun call(name: String, params: JsonObject): JsonElement
}

/** An RPC failure. [sqlState] is the Postgres code when the server sent one (e.g. 54000 = too many sign-ins). */
class TrackerRpcError(val sqlState: String?, cause: Throwable? = null) : Exception("tracker rpc failed", cause)

/** The settings row. */
interface TrackerSignInSettings {
    val view: StateFlow<TrackerKeepView>

    /** Re-read the setting for the active profile (opening the screen, or Retry). */
    fun refresh()

    fun setEnabled(enabled: Boolean)
}

data class TrackerKeepView(
    /** False while no Tuvora account is signed in: the row explains and stays off. */
    val accountSignedIn: Boolean = false,
    val status: TrackerKeepStatus = TrackerKeepStatus.Loading,
    /** A change is being saved: the switch is disabled until it lands. */
    val saving: Boolean = false,
)

sealed interface TrackerKeepStatus {
    data object Loading : TrackerKeepStatus
    data class Ready(val enabled: Boolean) : TrackerKeepStatus

    /** Reading or saving failed: say so and offer Retry (DR-46), never show it as "off". */
    data class Failed(val whileSaving: Boolean) : TrackerKeepStatus
}

/** "Sign in from your phone": the TV shows a code / QR for tuvora.co and waits, bounded, for the phone to finish. */
interface TrackerPhoneLogin {
    val state: StateFlow<PhoneLoginState>

    fun start(kind: TrackerKind)

    /** The viewer left the screen: stop polling. */
    fun cancel()
}

sealed interface PhoneLoginState {
    data object Idle : PhoneLoginState
    data class Starting(val kind: TrackerKind) : PhoneLoginState
    data class Waiting(
        val kind: TrackerKind,
        val code: String,
        /** The approve page with the code; shown as a QR. Holds no token. */
        val url: String,
        /** Shown as text under the QR: "<host>/link/tracker". */
        val shortUrl: String,
        val deadlineEpochMs: Long,
    ) : PhoneLoginState
    data class SignedIn(val kind: TrackerKind) : PhoneLoginState
    data class Failed(val kind: TrackerKind, val reason: PhoneLoginFailure) : PhoneLoginState
}

enum class PhoneLoginFailure {
    /** The code ran out before the phone finished. */
    EXPIRED,

    /** No Tuvora account on this TV. */
    NOT_SIGNED_IN,

    /** Five sign-ins already waiting on this account. */
    TOO_MANY,

    /** Could not reach Tuvora. */
    NETWORK,
}

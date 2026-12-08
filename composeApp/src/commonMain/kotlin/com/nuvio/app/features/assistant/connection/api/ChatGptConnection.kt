package com.nuvio.app.features.assistant.connection.api

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * The assistant's connection to the user's ChatGPT plan. One instance per app process; it owns the session's
 * single-flight refresh, so every caller shares it.
 */
interface ChatGptConnection {
    /** Signed-in state as stored on this device (no network). */
    suspend fun status(): ConnectionStatus

    /**
     * Runs the whole browser sign-in: binds the loopback listener, opens the browser, waits (bounded), exchanges
     * the code and validates the tokens. Cancel the calling coroutine to cancel the sign-in; the listener closes.
     */
    suspend fun signIn(): SignInOutcome

    /** Revokes the refresh token (bounded retries) and deletes the tokens. The install record stays. */
    suspend fun signOut(): SignOutOutcome

    suspend fun listModels(): ConnectionResult<List<ChatGptModel>>

    /** One streamed turn. Cold: the request starts on collection. Ends with Completed or Failed. */
    fun respond(request: ResponsesRequest): Flow<AssistantStreamEvent>

    /** Hands this device's session to another (e.g. a TV); this device's copy is deleted once the receiver confirms. */
    suspend fun handOver(transport: HandoverTransport): HandoverOutcome

    /** Takes a record handed over by another device and stores it under this install's own host id. */
    suspend fun acceptHandover(record: ChatGptHandoverRecord): ConnectionResult<Unit>
}

/** A tiny result type so errors stay typed (kotlin.Result only carries Throwable). */
sealed interface ConnectionResult<out T> {
    data class Ok<T>(val value: T) : ConnectionResult<T>
    data class Err(val error: ConnectionError) : ConnectionResult<Nothing>
}

sealed interface ConnectionStatus {
    data object SignedOut : ConnectionStatus

    /** [email] for the "Signed in as" line; nothing secret. */
    data class SignedIn(val email: String?, val clientIdPrefix: String) : ConnectionStatus
}

sealed interface SignInOutcome {
    data class SignedIn(val email: String?, val newRegistration: Boolean) : SignInOutcome
    data class Failed(val error: ConnectionError) : SignInOutcome
}

data class SignOutOutcome(
    /** False when revocation never got a 200 (network/5xx after retries); the local tokens are deleted anyway. */
    val revoked: Boolean,
)

sealed interface HandoverOutcome {
    data object Sent : HandoverOutcome
    data object NotSignedIn : HandoverOutcome
    /** The receiver never confirmed; this device keeps its session. */
    data object TransportFailed : HandoverOutcome
}

/**
 * The credential record as it travels between devices. It carries no host id: the receiver uses its own.
 * Live tokens inside — [toString] is redacted, and the transport must be end-to-end protected.
 */
@Serializable
data class ChatGptHandoverRecord(
    val version: Int = 1,
    val clientId: String,
    val accessToken: String,
    val refreshToken: String?,
    val idToken: String? = null,
    val expiresAtEpochSeconds: Long,
    val scopes: List<String> = emptyList(),
    val email: String? = null,
    val subject: String? = null,
    val issuer: String? = null,
) {
    override fun toString(): String = "ChatGptHandoverRecord(v$version, clientId=${clientId.take(7)}…, tokens=<redacted>)"
}

package com.nuvio.app.features.assistant.api

import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord

/**
 * Ports for the signer side of TV pairing (PAIRING_CONTRACT §1 steps 2–4): a phone or computer signed in to the same
 * Tuvora account signs in to ChatGPT FOR a TV. The screens and every decision live in shared code
 * (`internal/phone/TvSignerController`); a platform supplies only these two mechanisms (lane P2), plus [PairingCrypto].
 * Kept minimal on purpose: nothing here knows about screens.
 */

/** The backend relay's two signer RPCs (nuvio-backend `assistant_pairing_list_open`, `assistant_pairing_deliver`). */
interface PairingRelayPort {
    /** This account's unexpired, undelivered pairings, newest first. A failed call is [RelayResult.Failed], never empty. */
    suspend fun listOpen(): RelayResult<List<OpenPairing>>

    /** One delivery of the sealed envelope (base64url, ≤ 16 KiB). */
    suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus>
}

/** One row of `assistant_pairing_list_open`. [tvPublicKey] is base64url of the 65-byte uncompressed P-256 point. */
data class OpenPairing(
    val id: String,
    val tvLabel: String,
    val tvPublicKey: String,
    val code: String,
    val expiresAtMs: Long,
)

/** `assistant_pairing_deliver`'s `status` column. Anything unknown maps to [NOT_FOUND] in the adapter, never to DELIVERED. */
enum class DeliverStatus { DELIVERED, ALREADY_DELIVERED, NOT_FOUND, INVALID_ENVELOPE }

sealed interface RelayResult<out T> {
    data class Ok<T>(val value: T) : RelayResult<T>

    /** The call did not complete. [reason] is a stable key for telemetry, never a host or server message. */
    data class Failed(val reason: RelayFailure) : RelayResult<Nothing>
}

enum class RelayFailure {
    /** No signed-in, non-anonymous Tuvora session on this device. */
    NOT_SIGNED_IN,
    /** No connection, DNS, TLS, or the per-call time limit. */
    NETWORK,
    /** Any other refusal (5xx, an unexpected shape). */
    SERVER,
}

/**
 * A NEW, separate ChatGPT authorization made for a TV (PAIRING_CONTRACT §1 step 3): never this device's own session,
 * never its tokens, and nothing of it is stored here. The implementation runs the platform's normal sign-in
 * mechanism (Custom Tab / in-app browser + loopback, lane P2) and validates the id token as a normal sign-in does.
 */
interface SignerAuthorizationPort {
    suspend fun authorizeForTv(): SignerAuthorization
}

sealed interface SignerAuthorization {
    /**
     * The record to seal for the TV. It holds live tokens: the caller seals it, delivers once and drops every
     * reference ([ChatGptHandoverRecord.toString] redacts). The implementation keeps no copy.
     */
    class Authorized(val record: ChatGptHandoverRecord) : SignerAuthorization {
        override fun toString(): String = "Authorized(<redacted>)"
    }

    /** The person closed the sign-in. Nothing was sent. */
    data object Cancelled : SignerAuthorization

    /** The account is on a plan that cannot power other apps (E1). */
    data object NotEligible : SignerAuthorization

    /** The sign-in did not finish inside its deadline (phone 3 minutes, DR-53). */
    data object TimedOut : SignerAuthorization

    /** Anything else that stopped it (no browser, no secure place to hold it while sealing, a refused token). */
    data object Failed : SignerAuthorization
}

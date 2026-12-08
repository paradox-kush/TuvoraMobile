package com.nuvio.app.features.assistant.api

import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.internal.pairing.SupabasePairingRelay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

/*
 * "Connect a TV" on the signer side (a phone or Desktop signed in to the same Tuvora account), PAIRING_CONTRACT
 * §1-§4. Two ports: the relay (Supabase RPCs) and the signer (the separate ChatGPT authorization + one delivery).
 * Both are provided at the composition root. A lane that defines the same names elsewhere is reconciled by the
 * integrator: these are the minimal shapes the phone platform lane needs.
 */

/** One of this account's open pairings, as `assistant_pairing_list_open` returns it. */
data class OpenPairing(
    val id: String,
    val tvLabel: String,
    /** base64url of the TV's uncompressed P-256 point, as the server holds it. */
    val tvPublicKey: String,
    /** The 4-character code the TV shows. */
    val code: String,
    val expiresAt: Instant,
)

enum class DeliverStatus { DELIVERED, ALREADY_DELIVERED, NOT_FOUND, INVALID_ENVELOPE }

sealed interface RelayResult<out T> {
    data class Ok<T>(val value: T) : RelayResult<T>

    /** No Tuvora session, or the server refused it. */
    data object NotSignedIn : RelayResult<Nothing>

    /** Network, timeout or an answer that is not the contract's shape. Never shown as "nothing open". */
    data object Failed : RelayResult<Nothing>
}

/** The relay's signer-side calls. Never `create`, `take` or `cancel` (the TV's). */
interface PairingRelayPort {
    suspend fun listOpen(): RelayResult<List<OpenPairing>>

    /** Delivers the sealed envelope once. */
    suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus>
}

/** How the TV's key reached the signer (PAIRING_CONTRACT §4). */
sealed interface PairingKeySource {
    /** Scanned from the QR link: checked against the server's key, so even the server cannot swap it. */
    data class Qr(val qrKey: String) : PairingKeySource

    /** Picked from the list or typed by code: the key comes from the server, which this path trusts. */
    data object Server : PairingKeySource
}

sealed interface TvConnectOutcome {
    /** Sent. Every copy the signer held is gone. */
    data object Delivered : TvConnectOutcome

    /** QR key differs from the server's: "This code doesn't match your TV. Nothing was sent." */
    data object KeyMismatch : TvConnectOutcome

    /** The pairing is not open any more (expired, delivered, or another account's). Nothing was sent. */
    data object PairingGone : TvConnectOutcome

    /** The ChatGPT authorization for the TV failed; the connection error is the same one a normal sign-in reports. */
    data class AuthorizationFailed(val error: ConnectionError) : TvConnectOutcome

    /** Could not reach the relay or it refused the envelope. The TV's authorization was given back. */
    data object DeliveryFailed : TvConnectOutcome

    /** Not signed in to Tuvora. */
    data object NotSignedIn : TvConnectOutcome
}

/**
 * Runs a NEW, separate ChatGPT authorization "for the TV" (never this device's own session or tokens), seals the
 * resulting credential to the TV's key, delivers it once and wipes every copy.
 */
interface SignerAuthorizationPort {
    suspend fun connectTv(pairingId: String, tvPublicKey: String, source: PairingKeySource): TvConnectOutcome
}

/**
 * One Supabase RPC call. The composition root wires it to the signed-in client
 * (`client.postgrest.rpc(name, params).decodeAs<JsonElement>()`), so this feature names no foreign global. Throws on
 * any transport or server error; the relay classifies it.
 */
fun interface RelayRpc {
    suspend fun call(name: String, params: JsonObject): JsonElement
}


/** The relay over Supabase RPCs; [rpc] is wired at the composition root. */
fun createPairingRelay(rpc: RelayRpc): PairingRelayPort = SupabasePairingRelay(rpc)

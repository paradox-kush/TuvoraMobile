package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.internal.Base64Url
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingCredentialJson
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope
import com.nuvio.app.features.assistant.internal.pairing.PairingWaitDecision
import com.nuvio.app.features.assistant.internal.pairing.PairingWaitPolicy
import com.nuvio.app.features.assistant.internal.pairing.TakeStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// ------------------------------------------------------------------ ports (PAIRING_CONTRACT §2)

/** The relay RPCs the TV calls (`assistant_pairing_create` / `take` / `cancel`). Supabase in the app, a fake in tests. */
interface TvPairingRelay {
    suspend fun create(tvLabel: String, tvPublicKey: String): TvPairingCreated

    /** A thrown error or a null status is a failed call (network, an unknown answer): never read as "waiting". */
    suspend fun take(pairingId: String): TvPairingTake

    suspend fun cancel(pairingId: String)
}

sealed interface TvPairingCreated {
    data class Created(val id: String, val code: String) : TvPairingCreated
    data class Refused(val reason: TvPairingCreateRefusal) : TvPairingCreated
}

/** `not_authenticated`, `too_many_pairings`, or anything else (network, `invalid_*`, a timeout). */
enum class TvPairingCreateRefusal { NOT_SIGNED_IN, TOO_MANY, FAILED }

/** `assistant_pairing_take`'s answer: [status] is the server's word (`waiting`, `delivered`, …), null when the call failed. */
class TvPairingTake(val status: String?, val envelope: String?) {
    override fun toString(): String = "TvPairingTake($status, envelope=${if (envelope == null) "none" else "<withheld>"})"
}

/** What this TV does with an opened record: check it as a normal sign-in would, store it, make one test request. */
fun interface TvPairingReceiver {
    suspend fun receive(record: ChatGptHandoverRecord): TvPairingReceived
}

sealed interface TvPairingReceived {
    data class Connected(val email: String?) : TvPairingReceived
    data class Refused(val error: ConnectionError) : TvPairingReceived
}

// ------------------------------------------------------------------ what the Connect screen draws

/** The Connect ChatGPT screen's steps (kit K3 "Connect on a TV", PAIRING_CONTRACT §5). */
enum class TvPairingStep {
    /** Making the key and asking the relay for a code. */
    PREPARING,
    /** QR, code, TV name and the countdown; Close is focused. */
    WAITING,
    /** The phone delivered: opening, checking and storing it. */
    CONNECTING,
    /** "That code ran out. Nothing was connected." + New code (focused) + Close. */
    EXPIRED,
    /** Three `take` calls failed in a row: lost touch with Tuvora's server + Retry. Never drawn as waiting. */
    LOST_TOUCH,
    /** The relay refused to make a code ([TvPairingUi.createRefusal]) + Retry. */
    CREATE_FAILED,
    /** Terminal: handed to the panel (plan notice, or the shared connect-failure card). */
    FINISHED,
}

/**
 * One frame of the Connect screen. [expiresAtMs] is wall-clock (`Date`) for the countdown text only; the stop
 * decision runs on the monotonic clock inside [TvPairingSession]. Holds no key and no envelope.
 */
data class TvPairingUi(
    val step: TvPairingStep,
    val code: String? = null,
    /** `https://tuvora.co/pair?p=<id>&k=<key>` (§4) for the QR. Public: the key in it is the TV's PUBLIC key. */
    val link: String? = null,
    val tvName: String = "",
    val expiresAtMs: Long? = null,
    val createRefusal: TvPairingCreateRefusal? = null,
)

/** How the session ended, for the panel. Screen-local endings (expired, lost touch, no code) are [Stopped]. */
sealed interface TvPairingEnd {
    data class Connected(val email: String?) : TvPairingEnd
    data class Refused(val error: ConnectionError) : TvPairingEnd
    data object Stopped : TvPairingEnd
}

/** `assistant_tv_pairing.outcome` (§5). */
enum class TvPairingOutcome(val wire: String) { DELIVERED("delivered"), EXPIRED("expired"), CANCELLED("cancelled"), FAILED("failed") }

// ------------------------------------------------------------------ the session

/**
 * The TV side of one pairing (PAIRING_CONTRACT §1, §5): a fresh P-256 key pair that never leaves the TV,
 * `create`, then `take` on [PairingWaitPolicy]'s cadence until delivered, expired or lost touch; then open the
 * envelope with the TV's key and hand the record to [receiver].
 *
 * Lifecycle-bound by construction: [pair] is called from the Connect screen's SwiftUI `.task`, so leaving the screen
 * cancels it; cancelling (and every other ending without a delivery) calls `cancel` so the relay row goes at once.
 * Every relay call has its own deadline ([callTimeoutMs], as Android TV's ASSISTANT_PAIRING 20 s); the whole wait has
 * the code's 5:00. Telemetry carries the outcome and seconds only — never an id, a code, a key or a token.
 */
class TvPairingSession(
    private val relay: TvPairingRelay,
    private val crypto: PairingCrypto,
    private val receiver: TvPairingReceiver,
    private val tvLabel: String,
    private val monoMs: () -> Long,
    private val wallMs: () -> Long,
    private val report: (outcome: TvPairingOutcome, seconds: Long) -> Unit,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val callTimeoutMs: Long = CALL_TIMEOUT_MS,
    private val receiveTimeoutMs: Long = RECEIVE_TIMEOUT_MS,
) {
    suspend fun pair(onUi: (TvPairingUi) -> Unit): TvPairingEnd {
        val label = TvPairingLabel.clean(tvLabel)
        onUi(TvPairingUi(TvPairingStep.PREPARING, tvName = label))
        val key = crypto.generateKeyPair()
        val publicKey = Base64Url.encode(key.publicKey)
        val created = call { relay.create(label, publicKey) } ?: TvPairingCreated.Refused(TvPairingCreateRefusal.FAILED)
        if (created is TvPairingCreated.Refused) {
            onUi(TvPairingUi(TvPairingStep.CREATE_FAILED, tvName = label, createRefusal = created.reason))
            report(TvPairingOutcome.FAILED, 0)
            return TvPairingEnd.Stopped
        }
        created as TvPairingCreated.Created
        val startedMono = monoMs()
        val waiting = TvPairingUi(
            step = TvPairingStep.WAITING,
            code = created.code,
            link = link(created.id, publicKey),
            tvName = label,
            expiresAtMs = wallMs() + PairingWaitPolicy.TTL_MS,
        )
        onUi(waiting)
        fun seconds() = (monoMs() - startedMono).coerceAtLeast(0) / 1000

        var taken = false
        var envelope: String? = null
        try {
            var last: TakeStatus? = null
            var failures = 0
            loop@ while (true) {
                when (val decision = PairingWaitPolicy.next(monoMs() - startedMono, last, failures)) {
                    is PairingWaitDecision.PollAfter -> {
                        sleep(decision.delayMs)
                        val answer = call { relay.take(created.id) } ?: TvPairingTake(null, null)
                        val parsed = TakeStatus.parse(answer.status)
                        // A "delivered" without an envelope is a broken answer: count it as a failed call.
                        val status = if (parsed == TakeStatus.DELIVERED && answer.envelope == null) TakeStatus.FAILED else parsed
                        failures = if (status == TakeStatus.FAILED) failures + 1 else 0
                        last = status
                        if (status == TakeStatus.DELIVERED) envelope = answer.envelope
                    }
                    PairingWaitDecision.Delivered -> { taken = true; break@loop }
                    PairingWaitDecision.Expired -> {
                        onUi(waiting.copy(step = TvPairingStep.EXPIRED))
                        report(TvPairingOutcome.EXPIRED, seconds())
                        return TvPairingEnd.Stopped
                    }
                    PairingWaitDecision.LostTouch -> {
                        onUi(waiting.copy(step = TvPairingStep.LOST_TOUCH))
                        report(TvPairingOutcome.FAILED, seconds())
                        return TvPairingEnd.Stopped
                    }
                }
            }
        } catch (e: CancellationException) {
            report(TvPairingOutcome.CANCELLED, seconds())
            throw e
        } finally {
            // `take` deleted a delivered row itself; any other ending removes ours now (§2 cancel), even when cancelled.
            if (!taken) withContext(NonCancellable) { withTimeoutOrNull(CANCEL_TIMEOUT_MS) { runCatching { relay.cancel(created.id) } } }
        }

        onUi(waiting.copy(step = TvPairingStep.CONNECTING))
        val end = receive(key, created.id, envelope!!)
        report(if (end is TvPairingEnd.Connected) TvPairingOutcome.DELIVERED else TvPairingOutcome.FAILED, seconds())
        onUi(waiting.copy(step = TvPairingStep.FINISHED))
        return end
    }

    private suspend fun receive(key: com.nuvio.app.features.assistant.api.PairingKeyPair, pairingId: String, envelope: String): TvPairingEnd {
        val plain = when (val opened = PairingEnvelope.open(crypto, key, pairingId, envelope)) {
            is EnvelopeResult.Ok -> opened.value
            is EnvelopeResult.Refused -> return TvPairingEnd.Refused(ConnectionError.SignIn.SignatureInvalid("envelope"))
        }
        val record = PairingCredentialJson.decode(plain)
            ?: return TvPairingEnd.Refused(ConnectionError.SignIn.SignatureInvalid("record"))
        // A stalled check is a network failure ("Couldn't connect ChatGPT"), never SignIn.TimedOut: that copy says
        // "we stopped waiting after 5 minutes", which is the code's wait, not this one.
        val received = try {
            withTimeoutOrNull(receiveTimeoutMs) { receiver.receive(record) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return TvPairingEnd.Refused(ConnectionError.Network)
        return when (received) {
            is TvPairingReceived.Connected -> TvPairingEnd.Connected(received.email)
            is TvPairingReceived.Refused -> TvPairingEnd.Refused(received.error)
        }
    }

    /** One relay call with its own deadline; a thrown error is a failed call (null), never "waiting". */
    private suspend fun <T> call(block: suspend () -> T): T? = try {
        withTimeoutOrNull(callTimeoutMs) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val CALL_TIMEOUT_MS = 20_000L
        const val CANCEL_TIMEOUT_MS = 5_000L
        /** Discovery + JWKS + the keychain write + one test request. */
        const val RECEIVE_TIMEOUT_MS = 45_000L
        const val LINK_BASE = "https://tuvora.co/pair"

        fun link(pairingId: String, tvPublicKey: String) = "$LINK_BASE?p=$pairingId&k=$tvPublicKey"
    }
}

/** `p_tv_label`: the relay accepts 1–60 trimmed characters (`invalid_label` otherwise). */
object TvPairingLabel {
    const val MAX = 60
    const val FALLBACK = "Apple TV"

    fun clean(raw: String): String = raw.trim().take(MAX).trim().ifEmpty { FALLBACK }
}

/**
 * The contract's "makes one test request" after storing the record (§1 step 5). Only an answer that says the session
 * itself is unusable refuses it — a blip (offline, a 5xx, a stall) must not throw away a good connection the person
 * just made on their phone; the panel's own failure cards cover those on the first real question.
 */
object TvPairingTestRequestPolicy {
    fun refuses(error: ConnectionError): Boolean = when (error) {
        ConnectionError.NotSignedIn, is ConnectionError.SignInExpired, ConnectionError.NotEligible, is ConnectionError.ClientMisconfigured -> true
        else -> false
    }
}

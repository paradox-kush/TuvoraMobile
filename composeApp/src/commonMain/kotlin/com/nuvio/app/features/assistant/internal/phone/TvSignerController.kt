package com.nuvio.app.features.assistant.internal.phone

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayFailure
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.api.SignerAuthorization
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.internal.AssistantDeadlines
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingCodes
import com.nuvio.app.features.assistant.internal.pairing.PairingCredentialJson
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope
import com.nuvio.app.features.assistant.internal.pairing.PairingKeyCheck
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadOutcome
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the "Connect a TV" screens draw (PATTERN §4.5 phone side, PAIRING_CONTRACT §1 and §4). One state at a time. */
sealed interface TvSignerState {
    /** Listing this account's open pairings. [status] carries the UI's own deadline (bounded-load rule 3). */
    data class Loading(val status: LoadStatus.Loading) : TvSignerState

    /**
     * The open pairings and the type-a-code field. [codeError] is set after a code that no open TV shows was
     * submitted; an empty [pairings] list is a real "no TV is waiting" answer, never a failed call.
     */
    data class Choose(
        val pairings: List<OpenPairing>,
        val typedCode: String = "",
        val codeError: CodeError? = null,
    ) : TvSignerState

    /** The list could not be read. Says so, with Retry; never drawn as "no TVs" (bounded-load rule 2). */
    data class ListFailed(val reason: RelayFailure?, val timedOut: Boolean) : TvSignerState

    /** "Connect ChatGPT to ‹TV›?" with the code large. [viaQr]: the key was checked against the QR (§4). */
    data class Confirm(val pairing: OpenPairing, val viaQr: Boolean) : TvSignerState

    /** The separate ChatGPT sign-in for the TV is running (browser on top). */
    data class Authorizing(val pairing: OpenPairing) : TvSignerState

    /** Sealing and delivering the envelope. */
    data class Sending(val pairing: OpenPairing) : TvSignerState

    /** "Sent to your TV. You can put the phone down." Terminal. */
    data class Sent(val tvLabel: String) : TvSignerState

    /** The QR's key is not the server's key for that pairing: refused, nothing sent (§4). Terminal. */
    data object KeyMismatch : TvSignerState

    /** The TV's code ran out (or the pairing is gone): "That code ran out. Nothing was connected." Terminal. */
    data object Expired : TvSignerState

    /** The sign-in or the delivery failed; [pairing] is kept so Retry starts the sign-in again. */
    data class Failed(val pairing: OpenPairing, val reason: SignerFailure) : TvSignerState
}

enum class CodeError {
    /** Not 4 characters of the code alphabet. */
    NOT_A_CODE,
    /** A well-formed code no open TV on this account shows. */
    NO_SUCH_TV,
}

enum class SignerFailure { CANCELLED, NOT_ELIGIBLE, TIMED_OUT, SIGN_IN_FAILED, SEND_FAILED, NOT_SIGNED_IN }

/**
 * The state holder of the phone's "Connect a TV" screens (thin composables; no ViewModel layer). It signs in to
 * ChatGPT FOR a TV and hands the result over, encrypted to the TV's own key:
 *
 *  - The credential is a NEW authorization from [auth], never this device's own ChatGPT session; this class has no
 *    access to that session at all.
 *  - It is sealed with [PairingEnvelope] to the TV's key, delivered once, and every reference dropped (§1 step 4).
 *  - The QR path uses the key from the QR and refuses unless it equals the server's (§4); the code path trusts the
 *    server's key, and the copy says no more than that.
 *  - Every relay call has a deadline ([LoadSurface.ASSISTANT_SIGNER]); the sign-in has the phone's 3 minutes (DR-53).
 *  - Nothing repeats: the list is read when the screen opens or the person presses Retry.
 *
 * All methods are called on [scope]'s dispatcher (the UI thread in the app, a test dispatcher in tests).
 */
class TvSignerController(
    private val relay: PairingRelayPort,
    private val auth: SignerAuthorizationPort,
    private val crypto: PairingCrypto,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
) {
    private val _state = MutableStateFlow<TvSignerState>(TvSignerState.Choose(emptyList()))
    val state: StateFlow<TvSignerState> = _state.asStateFlow()

    private var job: Job? = null

    /** The key a scanned QR carried, for the pairing it named; checked once the list is read. */
    private var pendingLink: com.nuvio.app.features.assistant.internal.pairing.PairingLink? = null

    /** Opens the list (Settings › Assistant › Connect a TV, or the sheet's More). */
    fun start() {
        pendingLink = null
        load()
    }

    /**
     * The QR path (§4): `https://tuvora.co/pair?p=…&k=…` opened in the app. A link that is not ours is refused
     * the same way as a mismatched key: nothing is sent.
     */
    fun openLink(url: String) {
        val link = PairingKeyCheck.parseLink(url)
        if (link == null) {
            _state.value = TvSignerState.KeyMismatch
            return
        }
        pendingLink = link
        load()
    }

    fun retry() {
        when (val s = _state.value) {
            is TvSignerState.Failed -> continueWithChatGpt(s.pairing)
            else -> load()
        }
    }

    fun typeCode(text: String) {
        val s = _state.value as? TvSignerState.Choose ?: return
        _state.value = s.copy(typedCode = text.take(TYPED_MAX), codeError = null)
    }

    /** The typed code, matched against this account's open pairings (Crockford folding: O→0, I/L→1). */
    fun submitCode() {
        val s = _state.value as? TvSignerState.Choose ?: return
        val code = PairingCodes.normalize(s.typedCode)
        if (code == null) {
            _state.value = s.copy(codeError = CodeError.NOT_A_CODE)
            return
        }
        val match = s.pairings.firstOrNull { it.code.equals(code, ignoreCase = true) }
        _state.value = if (match == null) s.copy(codeError = CodeError.NO_SUCH_TV) else confirmOrExpired(match, viaQr = false)
    }

    fun pick(pairingId: String) {
        val s = _state.value as? TvSignerState.Choose ?: return
        val match = s.pairings.firstOrNull { it.id == pairingId } ?: return
        _state.value = confirmOrExpired(match, viaQr = false)
    }

    /** "Continue with ChatGPT" on the confirm step: the separate sign-in, then seal, deliver, wipe. */
    fun continueWithChatGpt() {
        val s = _state.value as? TvSignerState.Confirm ?: return
        continueWithChatGpt(s.pairing)
    }

    /** Cancel on any step before Sent: back to the list; a running sign-in is stopped and nothing is sent. */
    fun cancel() {
        job?.cancel()
        job = null
        pendingLink = null
        load()
    }

    private fun continueWithChatGpt(pairing: OpenPairing) {
        if (job?.isActive == true) return
        if (nowMs() >= pairing.expiresAtMs) {
            _state.value = TvSignerState.Expired
            return
        }
        _state.value = TvSignerState.Authorizing(pairing)
        job = scope.launch {
            val signedIn = BoundedLoad.run(
                LoadSurface.ASSISTANT_SIGNER,
                budgetMs = AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE) + SIGN_IN_GRACE_MS,
            ) { auth.authorizeForTv() }
            val authorization = when (signedIn) {
                is LoadOutcome.Loaded -> signedIn.value
                is LoadOutcome.Empty -> signedIn.value
                is LoadOutcome.Failed -> if (signedIn.timedOut) SignerAuthorization.TimedOut else SignerAuthorization.Failed
            }
            val failure = when (authorization) {
                is SignerAuthorization.Authorized -> null
                SignerAuthorization.Cancelled -> SignerFailure.CANCELLED
                SignerAuthorization.NotEligible -> SignerFailure.NOT_ELIGIBLE
                SignerAuthorization.TimedOut -> SignerFailure.TIMED_OUT
                SignerAuthorization.Failed -> SignerFailure.SIGN_IN_FAILED
            }
            if (failure != null) {
                _state.value = TvSignerState.Failed(pairing, failure)
                return@launch
            }
            // The sign-in can take minutes: the TV's code may have run out meanwhile. Nothing is sealed then.
            if (nowMs() >= pairing.expiresAtMs) {
                _state.value = TvSignerState.Expired
                return@launch
            }
            _state.value = TvSignerState.Sending(pairing)
            // Sealed here, in one expression, so no named copy of the plaintext outlives this block (§1 step 4).
            val sealed = PairingEnvelope.seal(
                crypto = crypto,
                tvPublicKey = pairing.tvPublicKey,
                pairingId = pairing.id,
                plaintext = PairingCredentialJson.encode((authorization as SignerAuthorization.Authorized).record),
            )
            val envelope = when (sealed) {
                is EnvelopeResult.Ok -> sealed.value
                is EnvelopeResult.Refused -> {
                    // A key the server stored but that is not a usable point: the same refusal as a mismatch.
                    _state.value = TvSignerState.KeyMismatch
                    return@launch
                }
            }
            val delivered = BoundedLoad.run(LoadSurface.ASSISTANT_SIGNER) { relay.deliver(pairing.id, envelope) }
            _state.value = when (val r = (delivered as? LoadOutcome.Loaded)?.value) {
                is RelayResult.Ok -> when (r.value) {
                    DeliverStatus.DELIVERED, DeliverStatus.ALREADY_DELIVERED -> TvSignerState.Sent(pairing.tvLabel)
                    DeliverStatus.NOT_FOUND -> TvSignerState.Expired
                    DeliverStatus.INVALID_ENVELOPE -> TvSignerState.Failed(pairing, SignerFailure.SEND_FAILED)
                }
                is RelayResult.Failed -> TvSignerState.Failed(
                    pairing,
                    if (r.reason == RelayFailure.NOT_SIGNED_IN) SignerFailure.NOT_SIGNED_IN else SignerFailure.SEND_FAILED,
                )
                null -> TvSignerState.Failed(pairing, SignerFailure.SEND_FAILED)
            }
        }
    }

    private fun load() {
        job?.cancel()
        val loading = BoundedLoad.begin(LoadSurface.ASSISTANT_SIGNER, nowMs())
        _state.value = TvSignerState.Loading(loading)
        job = scope.launch {
            val outcome = BoundedLoad.run(LoadSurface.ASSISTANT_SIGNER) { relay.listOpen() }
            val result = (outcome as? LoadOutcome.Loaded)?.value
            if (result !is RelayResult.Ok) {
                _state.value = TvSignerState.ListFailed(
                    reason = (result as? RelayResult.Failed)?.reason,
                    timedOut = (outcome as? LoadOutcome.Failed)?.timedOut == true,
                )
                return@launch
            }
            val now = nowMs()
            val open = result.value.filter { it.expiresAtMs > now }
            val link = pendingLink
            pendingLink = null
            _state.value = if (link == null) {
                TvSignerState.Choose(open)
            } else {
                val server = open.firstOrNull { it.id.equals(link.pairingId, ignoreCase = true) }
                when {
                    server == null -> TvSignerState.Expired
                    !PairingKeyCheck.qrMatchesServer(link.tvPublicKey, server.tvPublicKey) -> TvSignerState.KeyMismatch
                    else -> TvSignerState.Confirm(server.copy(tvPublicKey = link.tvPublicKey), viaQr = true)
                }
            }
        }
    }

    private fun confirmOrExpired(pairing: OpenPairing, viaQr: Boolean): TvSignerState =
        if (nowMs() >= pairing.expiresAtMs) TvSignerState.Expired else TvSignerState.Confirm(pairing, viaQr)

    companion object {
        /** A pasted code with spaces or a dash ("4F 7K", "4F-7K") still fits; anything longer is cut. */
        const val TYPED_MAX = 9

        /** The port's own deadline is the phone's 3 minutes; the UI backstop waits a little longer than that. */
        const val SIGN_IN_GRACE_MS = 10_000L
    }
}

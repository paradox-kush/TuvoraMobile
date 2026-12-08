package com.nuvio.app.features.assistant.internal.pairing

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.api.PairingKeySource
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.api.TvConnectOutcome
import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.api.SiwcInstallStore
import com.nuvio.app.features.assistant.connection.internal.AuthorizationResult
import com.nuvio.app.features.assistant.connection.internal.CredentialHandover
import com.nuvio.app.features.assistant.connection.internal.SiwcAuthorize
import com.nuvio.app.features.assistant.connection.internal.SiwcAuthorizationFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The one authorization step the signer needs; [SiwcAuthorizationFlow] is the real one. */
internal interface TvAuthorizer {
    suspend fun authorize(install: SiwcInstallRecord): AuthorizationResult
    suspend fun giveBack(granted: AuthorizationResult.Granted)
}

internal fun SiwcAuthorizationFlow.asTvAuthorizer(): TvAuthorizer = object : TvAuthorizer {
    override suspend fun authorize(install: SiwcInstallRecord) = run(install)
    override suspend fun giveBack(granted: AuthorizationResult.Granted) = revoke(granted)
}

/**
 * "Connect a TV", signer side (PAIRING_CONTRACT §1 steps 3-4, §4, §6).
 *
 *  1. QR path: the QR's key must equal the server's key, else stop before anything is asked of ChatGPT.
 *  2. A NEW authorization, run through the same flow as a normal sign-in, with a fresh host id for the TV and this
 *     install's issued client id (no second consent screen). This device's own credential is never read, refreshed,
 *     copied or written: the signer holds no [ChatGptCredentialStore] at all, so it cannot.
 *  3. Seal the record to the TV's key, deliver once.
 *  4. Wipe: the grant's tokens are dropped on every path. When nothing was delivered the TV's grant is given back
 *     (revoked) so no live token is left behind.
 */
internal class TvAuthorizationSigner(
    private val authorizer: TvAuthorizer,
    private val installs: SiwcInstallStore,
    private val authCrypto: AuthCrypto,
    private val crypto: PairingCrypto,
    private val relay: PairingRelayPort,
) : SignerAuthorizationPort {
    override suspend fun connectTv(pairingId: String, tvPublicKey: String, source: PairingKeySource): TvConnectOutcome {
        if (source is PairingKeySource.Qr && !PairingKeyCheck.qrMatchesServer(source.qrKey, tvPublicKey)) return TvConnectOutcome.KeyMismatch
        if (!PairingKeyCheck.isPairingId(pairingId) || PairingKeyCheck.decodePublicKey(tvPublicKey) == null) return TvConnectOutcome.PairingGone

        // Only the non-secret client id is borrowed; the host id is new (the TV re-registers under its own).
        val issuedClientId = installs.read()?.issuedClientId
        val granted = when (val result = authorizer.authorize(SiwcInstallRecord(SiwcAuthorize.newHostId(authCrypto), issuedClientId))) {
            is AuthorizationResult.Failed -> return TvConnectOutcome.AuthorizationFailed(result.error)
            is AuthorizationResult.Granted -> result
        }
        var delivered = false
        try {
            val record = CredentialHandover.toRecord(granted.credential)
            var plaintext: String? = PairingCredentialJson.encode(record)
            val sealed = try {
                PairingEnvelope.seal(crypto, tvPublicKey, pairingId, plaintext!!)
            } finally {
                plaintext = null
            }
            val envelope = (sealed as? EnvelopeResult.Ok)?.value ?: return TvConnectOutcome.DeliveryFailed
            // A lost answer may hide a stored envelope: deliver is idempotent, so one retry tells (ALREADY_DELIVERED
            // after a failed first try means our first call landed). Never revoke a grant the TV may hold.
            var first = relay.deliver(pairingId, envelope)
            var landedBefore = false
            if (first is RelayResult.Failed) {
                first = relay.deliver(pairingId, envelope)
                landedBefore = (first as? RelayResult.Ok)?.value == DeliverStatus.ALREADY_DELIVERED
            }
            val outcome = when (val r = first) {
                is RelayResult.NotSignedIn -> TvConnectOutcome.NotSignedIn
                is RelayResult.Failed -> TvConnectOutcome.DeliveryFailed
                is RelayResult.Ok -> when (r.value) {
                    DeliverStatus.DELIVERED -> TvConnectOutcome.Delivered
                    DeliverStatus.ALREADY_DELIVERED -> if (landedBefore) TvConnectOutcome.Delivered else TvConnectOutcome.PairingGone
                    DeliverStatus.NOT_FOUND -> TvConnectOutcome.PairingGone
                    DeliverStatus.INVALID_ENVELOPE -> TvConnectOutcome.DeliveryFailed
                }
            }
            delivered = outcome == TvConnectOutcome.Delivered
            return outcome
        } finally {
            // Not delivered (or cancelled mid-way): the TV's grant must not outlive this call. Runs even on cancel.
            if (!delivered) withContext(NonCancellable) { try { authorizer.giveBack(granted) } catch (_: CancellationException) {} catch (_: Exception) {} }
        }
    }
}

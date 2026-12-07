package com.nuvio.app.features.assistant.phone

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.PairingKeyPair
import com.nuvio.app.features.assistant.api.PairingKeySource
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.api.TvConnectOutcome
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.internal.Base64Url
import com.nuvio.app.features.assistant.internal.phone.CodeError
import com.nuvio.app.features.assistant.internal.phone.SignerFailure
import com.nuvio.app.features.assistant.internal.phone.TvSignerController
import com.nuvio.app.features.assistant.internal.phone.TvSignerState
import com.nuvio.app.features.assistant.pairing.FakePairingCrypto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant

/**
 * The phone's "Connect a TV" screens. Sealing, the one delivery and giving the grant back live in
 * `TvAuthorizationSigner` (its own test); here: the list, the code, the QR key check and outcome → screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TvSignerControllerTest {
    private val crypto = FakePairingCrypto()
    private val tvKey: PairingKeyPair = crypto.importKeyPair(ByteArray(32) { (it + 1).toByte() })
    private val otherKey: PairingKeyPair = crypto.importKeyPair(ByteArray(32) { (it + 50).toByte() })
    private val tvPublic = Base64Url.encode(tvKey.publicKey)

    private val now = 1_000_000L
    private fun pairing(id: String = ID, code: String = "4F7K", expiresAt: Long = now + 240_000L, key: String = tvPublic) =
        OpenPairing(id = id, tvLabel = "Living-room TV", tvPublicKey = key, code = code, expiresAt = Instant.fromEpochMilliseconds(expiresAt))

    private class FakeRelay(var open: RelayResult<List<OpenPairing>>) : PairingRelayPort {
        var listCalls = 0
        override suspend fun listOpen(): RelayResult<List<OpenPairing>> { listCalls++; return open }
        override suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus> =
            error("the controller never delivers itself: the signer does")
    }

    private class FakeSigner(var answer: TvConnectOutcome) : SignerAuthorizationPort {
        val calls = mutableListOf<Triple<String, String, PairingKeySource>>()
        override suspend fun connectTv(pairingId: String, tvPublicKey: String, source: PairingKeySource): TvConnectOutcome {
            calls += Triple(pairingId, tvPublicKey, source)
            return answer
        }
    }

    private fun TestScope.controller(relay: FakeRelay, signer: FakeSigner, clock: () -> Long = { now }) =
        TvSignerController(relay, signer, backgroundScope, clock)

    @Test
    fun `the list shows this accounts open pairings and leaves out expired ones`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing(), pairing(id = ID2, code = "ABCD", expiresAt = now - 1))))
        val c = controller(relay, FakeSigner(TvConnectOutcome.Delivered))
        c.start()
        advanceUntilIdle()
        val s = assertIs<TvSignerState.Choose>(c.state.value)
        assertEquals(listOf(ID), s.pairings.map { it.id }, "an expired pairing is not offered")
    }

    @Test
    fun `a failed list read is a failure with Retry never an empty list`() = runTest {
        val relay = FakeRelay(RelayResult.Failed)
        val c = controller(relay, FakeSigner(TvConnectOutcome.Delivered))
        c.start()
        advanceUntilIdle()
        assertEquals(TvSignerState.ListFailed(notSignedIn = false, timedOut = false), c.state.value)
        relay.open = RelayResult.Ok(listOf(pairing()))
        c.retry()
        advanceUntilIdle()
        assertIs<TvSignerState.Choose>(c.state.value, "Retry reads the list again")
        assertEquals(2, relay.listCalls)
    }

    @Test
    fun `not signed in to Tuvora says so instead of an empty list`() = runTest {
        val c = controller(FakeRelay(RelayResult.NotSignedIn), FakeSigner(TvConnectOutcome.Delivered))
        c.start()
        advanceUntilIdle()
        assertEquals(TvSignerState.ListFailed(notSignedIn = true, timedOut = false), c.state.value)
    }

    @Test
    fun `a typed code is folded and matched against the open pairings`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeSigner(TvConnectOutcome.Delivered))
        c.start()
        advanceUntilIdle()
        c.typeCode("12")
        c.submitCode()
        assertEquals(CodeError.NOT_A_CODE, (c.state.value as TvSignerState.Choose).codeError)
        c.typeCode("ZZZZ")
        c.submitCode()
        assertEquals(CodeError.NO_SUCH_TV, (c.state.value as TvSignerState.Choose).codeError)
        c.typeCode("4f-7k")
        c.submitCode()
        val confirm = assertIs<TvSignerState.Confirm>(c.state.value)
        assertEquals(ID, confirm.pairing.id)
        assertEquals(false, confirm.viaQr, "the code path trusts the server's key and must say no more")
    }

    @Test
    fun `continue on the code path asks the signer once with the servers key and says it was sent`() = runTest {
        val signer = FakeSigner(TvConnectOutcome.Delivered)
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), signer)
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Sent("Living-room TV"), c.state.value)
        assertEquals(listOf(Triple(ID, tvPublic, PairingKeySource.Server as PairingKeySource)), signer.calls)
    }

    @Test
    fun `a QR whose key differs from the servers is refused and nothing is signed or sent`() = runTest {
        val signer = FakeSigner(TvConnectOutcome.Delivered)
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), signer)
        c.openLink("https://tuvora.co/pair?p=$ID&k=${Base64Url.encode(otherKey.publicKey)}")
        advanceUntilIdle()
        assertEquals(TvSignerState.KeyMismatch, c.state.value)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(0, signer.calls.size)
    }

    @Test
    fun `a QR whose key matches is confirmed as checked and the signer is told it came from the QR`() = runTest {
        val signer = FakeSigner(TvConnectOutcome.Delivered)
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), signer)
        c.openLink("https://tuvora.co/pair?p=$ID&k=$tvPublic")
        advanceUntilIdle()
        assertEquals(true, assertIs<TvSignerState.Confirm>(c.state.value).viaQr)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(PairingKeySource.Qr(tvPublic), signer.calls.single().third)
    }

    @Test
    fun `a link that is not ours is refused`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val c = controller(relay, FakeSigner(TvConnectOutcome.Delivered))
        c.openLink("https://example.com/pair?p=$ID&k=$tvPublic")
        advanceUntilIdle()
        assertEquals(TvSignerState.KeyMismatch, c.state.value)
        assertEquals(0, relay.listCalls)
    }

    @Test
    fun `a refused sign-in is Cancelled and Retry asks again`() = runTest {
        val signer = FakeSigner(TvConnectOutcome.AuthorizationFailed(ConnectionError.SignIn.Denied("access_denied")))
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), signer)
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(SignerFailure.CANCELLED, assertIs<TvSignerState.Failed>(c.state.value).reason)
        signer.answer = TvConnectOutcome.Delivered
        c.retry()
        advanceUntilIdle()
        assertIs<TvSignerState.Sent>(c.state.value)
        assertEquals(2, signer.calls.size)
    }

    @Test
    fun `a pairing that is gone means the code ran out`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeSigner(TvConnectOutcome.PairingGone))
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Expired, c.state.value)
    }

    @Test
    fun `a code already out of time is not sent at all`() = runTest {
        var clock = now
        val signer = FakeSigner(TvConnectOutcome.Delivered)
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing(expiresAt = now + 60_000L)))), signer) { clock }
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        clock = now + 61_000L
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Expired, c.state.value)
        assertEquals(0, signer.calls.size)
    }

    @Test
    fun `a failed delivery says so and keeps the TV for Retry`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeSigner(TvConnectOutcome.DeliveryFailed))
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        val failed = assertIs<TvSignerState.Failed>(c.state.value)
        assertEquals(SignerFailure.SEND_FAILED, failed.reason)
        assertEquals(ID, failed.pairing.id)
    }

    @Test
    fun `cancel before sending goes back to the list`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeSigner(TvConnectOutcome.Delivered))
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.cancel()
        advanceUntilIdle()
        assertIs<TvSignerState.Choose>(c.state.value)
    }

    private companion object {
        const val ID = "00112233-4455-6677-8899-aabbccddeeff"
        const val ID2 = "00112233-4455-6677-8899-aabbccddee00"
    }
}

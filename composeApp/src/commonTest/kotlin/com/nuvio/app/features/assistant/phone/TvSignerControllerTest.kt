package com.nuvio.app.features.assistant.phone

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.PairingKeyPair
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayFailure
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.api.SignerAuthorization
import com.nuvio.app.features.assistant.api.SignerAuthorizationPort
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.internal.Base64Url
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TvSignerControllerTest {
    private val crypto = FakePairingCrypto()
    private val tvKey: PairingKeyPair = crypto.importKeyPair(ByteArray(32) { (it + 1).toByte() })
    private val otherKey: PairingKeyPair = crypto.importKeyPair(ByteArray(32) { (it + 50).toByte() })
    private val tvPublic = Base64Url.encode(tvKey.publicKey)

    private val now = 1_000_000L
    private fun pairing(id: String = ID, code: String = "4F7K", expiresAt: Long = now + 240_000L, key: String = tvPublic) =
        OpenPairing(id = id, tvLabel = "Living-room TV", tvPublicKey = key, code = code, expiresAtMs = expiresAt)

    private val record = ChatGptHandoverRecord(
        clientId = "app_test",
        accessToken = "access-for-the-tv",
        refreshToken = "refresh-for-the-tv",
        expiresAtEpochSeconds = 2_000_000L,
    )

    private class FakeRelay(var open: RelayResult<List<OpenPairing>>) : PairingRelayPort {
        var deliverAnswer: RelayResult<DeliverStatus> = RelayResult.Ok(DeliverStatus.DELIVERED)
        val delivered = mutableListOf<Pair<String, String>>()
        var listCalls = 0
        override suspend fun listOpen(): RelayResult<List<OpenPairing>> { listCalls++; return open }
        override suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus> {
            delivered += pairingId to envelope
            return deliverAnswer
        }
    }

    private class FakeAuth(var answer: SignerAuthorization) : SignerAuthorizationPort {
        var calls = 0
        var onAuthorize: () -> Unit = {}
        override suspend fun authorizeForTv(): SignerAuthorization { calls++; onAuthorize(); return answer }
    }

    private fun TestScope.controller(relay: FakeRelay, auth: FakeAuth, clock: () -> Long = { now }) =
        TvSignerController(relay, auth, crypto, backgroundScope, clock)

    @Test
    fun `the list shows this accounts open pairings and leaves out expired ones`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing(), pairing(id = ID2, code = "ABCD", expiresAt = now - 1))))
        val c = controller(relay, FakeAuth(SignerAuthorization.Cancelled))
        c.start()
        advanceUntilIdle()
        val s = assertIs<TvSignerState.Choose>(c.state.value)
        assertEquals(listOf(ID), s.pairings.map { it.id }, "an expired pairing is not offered")
    }

    @Test
    fun `a failed list read is a failure with Retry never an empty list`() = runTest {
        val relay = FakeRelay(RelayResult.Failed(RelayFailure.NETWORK))
        val c = controller(relay, FakeAuth(SignerAuthorization.Cancelled))
        c.start()
        advanceUntilIdle()
        assertEquals(TvSignerState.ListFailed(RelayFailure.NETWORK, timedOut = false), c.state.value)
        relay.open = RelayResult.Ok(listOf(pairing()))
        c.retry()
        advanceUntilIdle()
        assertIs<TvSignerState.Choose>(c.state.value, "Retry reads the list again")
        assertEquals(2, relay.listCalls)
    }

    @Test
    fun `a typed code is folded and matched against the open pairings`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeAuth(SignerAuthorization.Cancelled))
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
    fun `continue signs in for the TV then seals delivers once and says it was sent`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val auth = FakeAuth(SignerAuthorization.Authorized(record))
        val c = controller(relay, auth)
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Sent("Living-room TV"), c.state.value)
        assertEquals(1, auth.calls, "one new authorization made for the TV")
        assertEquals(1, relay.delivered.size, "delivered exactly once")
        val (id, envelope) = relay.delivered.single()
        assertEquals(ID, id)
        assertTrue("access-for-the-tv" !in envelope, "the relay never sees a token in plain text")
        val opened = assertIs<EnvelopeResult.Ok<String>>(PairingEnvelope.open(crypto, tvKey, ID, envelope))
        assertTrue("\"access_token\":\"access-for-the-tv\"" in opened.value, "the TV opens the new authorization's record")
    }

    @Test
    fun `a QR whose key differs from the servers is refused and nothing is signed or sent`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val auth = FakeAuth(SignerAuthorization.Authorized(record))
        val c = controller(relay, auth)
        c.openLink("https://tuvora.co/pair?p=$ID&k=${Base64Url.encode(otherKey.publicKey)}")
        advanceUntilIdle()
        assertEquals(TvSignerState.KeyMismatch, c.state.value)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(0, auth.calls)
        assertEquals(0, relay.delivered.size)
    }

    @Test
    fun `a QR whose key matches goes to the confirm step marked as checked`() = runTest {
        val c = controller(FakeRelay(RelayResult.Ok(listOf(pairing()))), FakeAuth(SignerAuthorization.Cancelled))
        c.openLink("https://tuvora.co/pair?p=$ID&k=$tvPublic")
        advanceUntilIdle()
        val confirm = assertIs<TvSignerState.Confirm>(c.state.value)
        assertEquals(true, confirm.viaQr)
    }

    @Test
    fun `a link that is not ours is refused`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val c = controller(relay, FakeAuth(SignerAuthorization.Cancelled))
        c.openLink("https://example.com/pair?p=$ID&k=$tvPublic")
        advanceUntilIdle()
        assertEquals(TvSignerState.KeyMismatch, c.state.value)
        assertEquals(0, relay.listCalls)
    }

    @Test
    fun `a cancelled sign-in sends nothing and Retry signs in again`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val auth = FakeAuth(SignerAuthorization.Cancelled)
        val c = controller(relay, auth)
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(SignerFailure.CANCELLED, assertIs<TvSignerState.Failed>(c.state.value).reason)
        assertEquals(0, relay.delivered.size)
        auth.answer = SignerAuthorization.Authorized(record)
        c.retry()
        advanceUntilIdle()
        assertIs<TvSignerState.Sent>(c.state.value)
        assertEquals(2, auth.calls)
    }

    @Test
    fun `a code that ran out during the sign-in is not sent`() = runTest {
        var clock = now
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing(expiresAt = now + 60_000L))))
        val auth = FakeAuth(SignerAuthorization.Authorized(record)).apply { onAuthorize = { clock = now + 61_000L } }
        val c = controller(relay, auth) { clock }
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Expired, c.state.value)
        assertEquals(0, relay.delivered.size)
    }

    @Test
    fun `the relay answering not found means the code ran out`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing()))).apply { deliverAnswer = RelayResult.Ok(DeliverStatus.NOT_FOUND) }
        val c = controller(relay, FakeAuth(SignerAuthorization.Authorized(record)))
        c.start()
        advanceUntilIdle()
        c.pick(ID)
        c.continueWithChatGpt()
        advanceUntilIdle()
        assertEquals(TvSignerState.Expired, c.state.value)
    }

    @Test
    fun `a failed delivery says so and keeps the TV for Retry`() = runTest {
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing()))).apply { deliverAnswer = RelayResult.Failed(RelayFailure.NETWORK) }
        val c = controller(relay, FakeAuth(SignerAuthorization.Authorized(record)))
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
        val relay = FakeRelay(RelayResult.Ok(listOf(pairing())))
        val c = controller(relay, FakeAuth(SignerAuthorization.Cancelled))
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

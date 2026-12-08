package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingCredentialJson
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope
import com.nuvio.app.features.assistant.pairing.FakePairingCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The TV side of one pairing (PAIRING_CONTRACT §1, §5): cadence, every ending, cancel-on-leave and telemetry. */
@OptIn(ExperimentalCoroutinesApi::class)
class TvPairingSessionTest {
    private val pairingId = "00112233-4455-6677-8899-aabbccddeeff"
    private val crypto = FakePairingCrypto()

    /** The phone's own crypto, a key ahead so the signer's key differs from the TV's. */
    private val signerCrypto = FakePairingCrypto().also { it.generateKeyPair() }

    private val record = ChatGptHandoverRecord(
        clientId = "oaiapp_test",
        accessToken = "access-1",
        refreshToken = "refresh-1",
        idToken = "id-1",
        expiresAtEpochSeconds = 2_000_000_000,
        scopes = listOf("openid"),
        email = "viewer@example.test",
    )

    /** A scripted relay: each `take` answers the next script entry; the last one repeats. */
    private inner class Relay(
        private val created: TvPairingCreated = TvPairingCreated.Created(pairingId, "4F7K"),
        vararg script: String?,
    ) : TvPairingRelay {
        private val answers = script.toMutableList()
        var tvPublicKey: String? = null
        var tvLabel: String? = null
        var takes = 0
        val cancelled = mutableListOf<String>()
        var throwOnTake = false

        override suspend fun create(tvLabel: String, tvPublicKey: String): TvPairingCreated {
            this.tvLabel = tvLabel
            this.tvPublicKey = tvPublicKey
            return created
        }

        override suspend fun take(pairingId: String): TvPairingTake {
            takes++
            if (throwOnTake) error("offline")
            val status = if (answers.size > 1) answers.removeAt(0) else answers.firstOrNull()
            return when (status) {
                "delivered" -> TvPairingTake("delivered", sealFor(tvPublicKey!!))
                "delivered-empty" -> TvPairingTake("delivered", null)
                "delivered-tampered" -> TvPairingTake("delivered", sealFor(tvPublicKey!!).dropLast(4) + "AAAA")
                else -> TvPairingTake(status, null)
            }
        }

        override suspend fun cancel(pairingId: String) {
            cancelled += pairingId
        }
    }

    /** The phone's side: seal the record for the TV's public key, as the signer would. */
    private fun sealFor(tvPublicKey: String): String {
        val sealed = PairingEnvelope.seal(signerCrypto, tvPublicKey, pairingId, PairingCredentialJson.encode(record))
        assertIs<EnvelopeResult.Ok<String>>(sealed)
        return sealed.value
    }

    private class Recorder {
        val frames = mutableListOf<TvPairingUi>()
        val reports = mutableListOf<Pair<TvPairingOutcome, Long>>()
        val sleeps = mutableListOf<Long>()
        val received = mutableListOf<ChatGptHandoverRecord>()
        var mono = 0L
    }

    private fun session(
        relay: TvPairingRelay,
        r: Recorder,
        receiver: TvPairingReceiver = TvPairingReceiver { r.received += it; TvPairingReceived.Connected(it.email) },
        label: String = "Living room",
    ) = TvPairingSession(
        relay = relay,
        crypto = crypto,
        receiver = receiver,
        tvLabel = label,
        monoMs = { r.mono },
        wallMs = { 1_000_000L + r.mono },
        report = { o, s -> r.reports += o to s },
        sleep = { r.sleeps += it; r.mono += it },
    )

    @Test
    fun aDeliveredRecordIsOpenedCheckedAndConnected() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "waiting", "waiting", "delivered")
        val end = session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingEnd.Connected("viewer@example.test"), end, "the receiver's verdict ends the session")
        assertEquals(listOf(record.refreshToken), r.received.map { it.refreshToken }, "the opened record reaches the receiver once")
        assertEquals(
            listOf(TvPairingStep.PREPARING, TvPairingStep.WAITING, TvPairingStep.CONNECTING, TvPairingStep.FINISHED),
            r.frames.map { it.step },
            "the screen's steps",
        )
        assertEquals(listOf(TvPairingOutcome.DELIVERED to 9L), r.reports, "one report with the seconds waited")
        assertEquals(emptyList(), relay.cancelled, "take already removed a delivered row: no cancel")
    }

    @Test
    fun theWaitingFrameCarriesTheCodeLinkNameAndDeadline() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "delivered")
        session(relay, r).pair { r.frames += it }
        val waiting = r.frames.first { it.step == TvPairingStep.WAITING }

        assertEquals("4F7K", waiting.code, "the 4-character code")
        assertEquals("Living room", waiting.tvName, "the TV name")
        assertEquals("https://tuvora.co/pair?p=$pairingId&k=${relay.tvPublicKey}", waiting.link, "the §4 QR link with the TV's public key")
        assertEquals(1_000_000L + 5 * 60_000L, waiting.expiresAtMs, "5:00 from creation, wall clock")
        assertEquals("Living room", relay.tvLabel, "the label sent to create")
    }

    @Test
    fun theCadenceIsThreeSecondsForAMinuteThenFiveUntilTheCodeRunsOut() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "waiting")
        val end = session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingEnd.Stopped, end, "expiry is screen-local")
        assertEquals(List(20) { 3_000L }, r.sleeps.take(20), "3 s for the first minute")
        assertTrue(r.sleeps.drop(20).all { it == 5_000L }, "then 5 s")
        assertEquals(5 * 60_000L, r.sleeps.sum(), "never past the code's life")
        assertEquals(TvPairingStep.EXPIRED, r.frames.last().step, "the expired frame")
        assertEquals(listOf(TvPairingOutcome.EXPIRED to 300L), r.reports, "reported once as expired")
        assertEquals(listOf(pairingId), relay.cancelled, "the relay row is removed")
    }

    @Test
    fun theServerSayingExpiredEndsTheWaitAtOnce() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "waiting", "expired")
        session(relay, r).pair { r.frames += it }

        assertEquals(2, relay.takes, "no take after expired")
        assertEquals(TvPairingStep.EXPIRED, r.frames.last().step, "the expired frame")
    }

    @Test
    fun threeFailedTakesInARowLoseTouchAndNeverLookLikeWaiting() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), null)
        val end = session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingEnd.Stopped, end, "lost touch is screen-local")
        assertEquals(3, relay.takes, "stops after the third failure")
        assertEquals(TvPairingStep.LOST_TOUCH, r.frames.last().step, "the lost-touch frame with Retry")
        assertEquals(listOf(TvPairingOutcome.FAILED to 9L), r.reports, "reported as failed")
        assertEquals(listOf(pairingId), relay.cancelled, "the relay row is removed")
    }

    @Test
    fun aThrowingTakeCountsAsAFailedCall() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "waiting").apply { throwOnTake = true }
        session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingStep.LOST_TOUCH, r.frames.last().step, "thrown errors are failures")
    }

    @Test
    fun aWaitingAnswerResetsTheFailureCount() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), null, null, "waiting", null, null, "delivered")
        val end = session(relay, r).pair { r.frames += it }

        assertIs<TvPairingEnd.Connected>(end, "two failures, a good answer, two more failures: still waiting")
    }

    @Test
    fun aDeliveredAnswerWithoutAnEnvelopeIsAFailedCall() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "delivered-empty")
        session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingStep.LOST_TOUCH, r.frames.last().step, "three broken deliveries lose touch")
    }

    @Test
    fun aTamperedEnvelopeIsRefusedBeforeTheReceiverSeesIt() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "delivered-tampered")
        val end = session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingEnd.Refused(ConnectionError.SignIn.SignatureInvalid("envelope")), end, "refused")
        assertEquals(emptyList(), r.received, "nothing reached the receiver")
        assertEquals(TvPairingOutcome.FAILED, r.reports.single().first, "reported as failed")
    }

    @Test
    fun theReceiversRefusalEndsTheSessionAsRefused() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "delivered")
        val end = session(relay, r, receiver = { TvPairingReceived.Refused(ConnectionError.SignIn.AudienceMismatch) }).pair { r.frames += it }

        assertEquals(TvPairingEnd.Refused(ConnectionError.SignIn.AudienceMismatch), end, "refused")
        assertEquals(TvPairingOutcome.FAILED, r.reports.single().first, "a refused record is a failed pairing")
    }

    @Test
    fun aRefusedCreateShowsWhyAndNeverPolls() = runTest {
        val r = Recorder()
        val relay = Relay(TvPairingCreated.Refused(TvPairingCreateRefusal.TOO_MANY), "waiting")
        val end = session(relay, r).pair { r.frames += it }

        assertEquals(TvPairingEnd.Stopped, end, "screen-local")
        assertEquals(0, relay.takes, "no take without a pairing")
        assertEquals(TvPairingUi(TvPairingStep.CREATE_FAILED, tvName = "Living room", createRefusal = TvPairingCreateRefusal.TOO_MANY), r.frames.last(), "the reason")
        assertEquals(listOf(TvPairingOutcome.FAILED to 0L), r.reports, "reported as failed")
        assertEquals(emptyList(), relay.cancelled, "nothing to cancel")
    }

    @Test
    fun leavingTheScreenCancelsTheRelayRowAndReportsCancelled() = runTest {
        val reports = mutableListOf<TvPairingOutcome>()
        val relay = Relay(TvPairingCreated.Created(pairingId, "4F7K"), "waiting")
        val started = CompletableDeferred<Unit>()
        val s = TvPairingSession(
            relay = relay,
            crypto = crypto,
            receiver = { TvPairingReceived.Connected(null) },
            tvLabel = "Den",
            monoMs = { testScheduler.currentTime },
            wallMs = { testScheduler.currentTime },
            report = { o, _ -> reports += o },
        )
        val job = launch { s.pair { if (it.step == TvPairingStep.WAITING) started.complete(Unit) } }
        started.await()
        advanceTimeBy(10_000)
        job.cancelAndJoin()

        assertEquals(listOf(pairingId), relay.cancelled, "the relay row goes at once")
        assertEquals(listOf(TvPairingOutcome.CANCELLED), reports, "reported as cancelled")
    }

    @Test
    fun theLabelIsTrimmedCappedAndNeverEmpty() {
        assertEquals("Apple TV", TvPairingLabel.clean("   "), "blank falls back")
        assertEquals(60, TvPairingLabel.clean("x".repeat(80)).length, "capped at 60")
        assertEquals("Den", TvPairingLabel.clean("  Den  "), "trimmed")
    }

    @Test
    fun onlyAnUnusableSessionFailsTheTestRequest() {
        assertTrue(TvPairingTestRequestPolicy.refuses(ConnectionError.NotEligible), "free plan")
        assertTrue(TvPairingTestRequestPolicy.refuses(ConnectionError.SignInExpired(null)), "expired")
        assertTrue(!TvPairingTestRequestPolicy.refuses(ConnectionError.Network), "a blip keeps the connection")
        assertTrue(!TvPairingTestRequestPolicy.refuses(ConnectionError.UsageLimitReached), "a limit keeps the connection")
    }
}

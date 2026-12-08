package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.connection.api.AssistantStreamEvent
import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ChatGptModel
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.ConnectionResult
import com.nuvio.app.features.assistant.connection.api.ConnectionStatus
import com.nuvio.app.features.assistant.connection.api.HandoverOutcome
import com.nuvio.app.features.assistant.connection.api.HandoverTransport
import com.nuvio.app.features.assistant.connection.api.ResponsesRequest
import com.nuvio.app.features.assistant.connection.api.SignInOutcome
import com.nuvio.app.features.assistant.connection.api.SignOutOutcome
import com.nuvio.app.features.assistant.connection.internal.HandoverAcceptance
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The pairing stands in for the browser sign-in; the receiver checks, stores and tests a delivered record. */
class TvPairingSignInTest {
    private class Connection(var models: ConnectionResult<List<ChatGptModel>> = ConnectionResult.Ok(emptyList())) : ChatGptConnection {
        val accepted = mutableListOf<ChatGptHandoverRecord>()
        var signedOut = 0
        var acceptResult: ConnectionResult<Unit> = ConnectionResult.Ok(Unit)

        override suspend fun status(): ConnectionStatus = ConnectionStatus.SignedOut
        override suspend fun signIn(): SignInOutcome = error("a TV never opens the browser sign-in")
        override suspend fun signOut(): SignOutOutcome { signedOut++; return SignOutOutcome(revoked = true) }
        override suspend fun listModels(): ConnectionResult<List<ChatGptModel>> = models
        override fun respond(request: ResponsesRequest): Flow<AssistantStreamEvent> = emptyFlow()
        override suspend fun handOver(transport: HandoverTransport): HandoverOutcome = HandoverOutcome.NotSignedIn
        override suspend fun acceptHandover(record: ChatGptHandoverRecord): ConnectionResult<Unit> {
            accepted += record
            return acceptResult
        }
    }

    private val record = ChatGptHandoverRecord(clientId = "oaiapp_test", accessToken = "a", refreshToken = "r", expiresAtEpochSeconds = 1)

    @Test
    fun signInWaitsForThePairingAndReturnsItsConnection() = runTest {
        val signIn = TvPairingSignIn(Connection())
        val outcome = async { signIn.signIn() }
        runCurrent()
        assertTrue(signIn.waiting, "the controller waits on the Connect screen")
        signIn.finish(TvPairingEnd.Connected("viewer@example.test"))
        assertEquals(SignInOutcome.SignedIn("viewer@example.test", newRegistration = false), outcome.await(), "connected")
        assertFalse(signIn.waiting, "no longer waiting")
    }

    @Test
    fun aScreenLocalEndingKeepsTheControllerWaitingAndARefusalFailsIt() = runTest {
        val signIn = TvPairingSignIn(Connection())
        val outcome = async { signIn.signIn() }
        runCurrent()
        signIn.finish(TvPairingEnd.Stopped)
        assertTrue(signIn.waiting, "expired or lost touch stays on the pairing screen")
        signIn.finish(TvPairingEnd.Refused(ConnectionError.SignIn.AudienceMismatch))
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.AudienceMismatch), outcome.await(), "the shared connect-failure card")
    }

    @Test
    fun finishingWithNobodyWaitingDoesNothing() {
        val signIn = TvPairingSignIn(Connection())
        signIn.finish(TvPairingEnd.Connected(null))
        assertFalse(signIn.waiting, "nothing pending")
    }

    @Test
    fun theReceiverStoresAndTestsARecordThatPassesTheCheck() = runTest {
        val c = Connection()
        val got = TvHandoverReceiver({ HandoverAcceptance.Verdict.Accepted("viewer@example.test") }, c).receive(record)
        assertEquals(TvPairingReceived.Connected("viewer@example.test"), got, "connected with the verified email")
        assertEquals(listOf(record), c.accepted, "stored once")
    }

    @Test
    fun aRecordThatFailsTheCheckIsNeverStored() = runTest {
        val c = Connection()
        val got = TvHandoverReceiver({ HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.IssuerMismatch) }, c).receive(record)
        assertEquals(TvPairingReceived.Refused(ConnectionError.SignIn.IssuerMismatch), got, "refused")
        assertEquals(emptyList(), c.accepted, "nothing stored")
    }

    @Test
    fun aStorageFailureRefuses() = runTest {
        val c = Connection().apply { acceptResult = ConnectionResult.Err(ConnectionError.SecureStorageUnavailable) }
        val got = TvHandoverReceiver({ HandoverAcceptance.Verdict.Accepted(null) }, c).receive(record)
        assertEquals(TvPairingReceived.Refused(ConnectionError.SecureStorageUnavailable), got, "no keychain: refused")
    }

    @Test
    fun aTestAnswerThatSaysTheSessionCannotWorkSignsItOutAgain() = runTest {
        val c = Connection(ConnectionResult.Err(ConnectionError.NotEligible))
        val got = TvHandoverReceiver({ HandoverAcceptance.Verdict.Accepted(null) }, c).receive(record)
        assertEquals(TvPairingReceived.Refused(ConnectionError.NotEligible), got, "the free plan is refused")
        assertEquals(1, c.signedOut, "the stored session is revoked and deleted")
    }

    @Test
    fun aBlipOnTheTestRequestKeepsTheConnection() = runTest {
        val c = Connection(ConnectionResult.Err(ConnectionError.Network))
        val got = TvHandoverReceiver({ HandoverAcceptance.Verdict.Accepted(null) }, c).receive(record)
        assertEquals(TvPairingReceived.Connected(null), got, "kept")
        assertEquals(0, c.signedOut, "not signed out")
    }

    @Test
    fun askShowsForAnAdultProfileOnTuvorasBackendWhetherOrNotSignedIn() {
        assertTrue(TvAskEntryPolicy.visible(kidsProfile = false, hostedBackend = true), "shown, with the account gate when signed out")
        assertFalse(TvAskEntryPolicy.visible(kidsProfile = true, hostedBackend = true), "kids")
        assertFalse(TvAskEntryPolicy.visible(kidsProfile = false, hostedBackend = false), "self-hosted")
    }

    @Test
    fun aTvWithNoTuvoraAccountOpensOnTheGate() {
        assertTrue(TvAskGatePolicy.needsAccount(signedInToTuvora = false), "gate")
        assertFalse(TvAskGatePolicy.needsAccount(signedInToTuvora = true), "no gate")
    }

    @Test
    fun backTakesOneStepAPress() {
        assertEquals(TvAskBack.CLOSE_QR, TvAskBackPolicy.onBack(qrOpen = true, screen = TvAskScreen.CONFIRM_DISCONNECT), "the QR first")
        assertEquals(TvAskBack.CLOSE_CONFIRM, TvAskBackPolicy.onBack(false, TvAskScreen.CONFIRM_DELETE_CHATS), "a confirm")
        assertEquals(TvAskBack.BACK_TO_CHAT, TvAskBackPolicy.onBack(false, TvAskScreen.SETTINGS), "settings")
        assertEquals(TvAskBack.BACK_TO_CHAT, TvAskBackPolicy.onBack(false, TvAskScreen.RECENT_CHATS), "recent chats")
        assertEquals(TvAskBack.LEAVE_PAIRING, TvAskBackPolicy.onBack(false, TvAskScreen.PAIRING), "pairing cancels")
        assertEquals(TvAskBack.CLOSE_PANEL, TvAskBackPolicy.onBack(false, TvAskScreen.CHAT), "the chat closes the panel")
    }
}

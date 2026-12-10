package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.ConnectionResult
import com.nuvio.app.features.assistant.connection.api.SignInOutcome
import com.nuvio.app.features.assistant.connection.internal.HandoverAcceptance
import kotlinx.coroutines.CompletableDeferred

/**
 * Apple TV's ChatGPT connection: the shared one, except that "sign in" IS the pairing (a TV never opens a browser
 * or types a password; K3 "on TVs the QR hand-off"). The shared `AssistantChatController.connect()` calls
 * [signIn], which waits for the Connect screen's pairing session to end in [finish]; the controller then shows the
 * plan notice or its connect-failure card exactly as on Desktop. Leaving the screen calls the controller's
 * `cancelConnect()`, which cancels this wait. Everything else is the shared connection unchanged.
 */
class TvPairingSignIn(private val inner: ChatGptConnection) : ChatGptConnection by inner {
    private var pending: CompletableDeferred<SignInOutcome>? = null

    /** True while the controller waits for a pairing (the Connect screen is up). */
    val waiting: Boolean get() = pending?.isActive == true

    override suspend fun signIn(): SignInOutcome {
        val wait = CompletableDeferred<SignInOutcome>()
        pending = wait
        try {
            return wait.await()
        } finally {
            if (pending === wait) pending = null
        }
    }

    /** The pairing ended. Screen-local endings (expired, lost touch, no code) leave the controller waiting. */
    fun finish(end: TvPairingEnd) {
        val wait = pending ?: return
        when (end) {
            is TvPairingEnd.Connected -> wait.complete(SignInOutcome.SignedIn(end.email, newRegistration = false))
            is TvPairingEnd.Refused -> wait.complete(SignInOutcome.Failed(end.error))
            TvPairingEnd.Stopped -> Unit
        }
    }
}

/**
 * §1 step 5 on this TV: check the record as a normal sign-in would ([HandoverAcceptance]), store it under this
 * install's own host id (`acceptHandover`: the Keychain on Apple TV), then one test request. A test answer that says
 * the session cannot work signs it straight out again (revoking the refresh token) and refuses.
 */
internal class TvHandoverReceiver(
    private val check: suspend (ChatGptHandoverRecord) -> HandoverAcceptance.Verdict,
    private val connection: ChatGptConnection,
) : TvPairingReceiver {
    override suspend fun receive(record: ChatGptHandoverRecord): TvPairingReceived {
        val email = when (val verdict = check(record)) {
            is HandoverAcceptance.Verdict.Refused -> return TvPairingReceived.Refused(verdict.error)
            is HandoverAcceptance.Verdict.Accepted -> verdict.email
        }
        val stored = connection.acceptHandover(record)
        if (stored is ConnectionResult.Err) return TvPairingReceived.Refused(stored.error)
        val test = connection.listModels()
        if (test is ConnectionResult.Err && TvPairingTestRequestPolicy.refuses(test.error)) {
            connection.signOut()
            return TvPairingReceived.Refused(test.error)
        }
        return TvPairingReceived.Connected(email ?: record.email)
    }
}

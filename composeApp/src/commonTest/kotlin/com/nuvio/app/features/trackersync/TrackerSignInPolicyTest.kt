package com.nuvio.app.features.trackersync

import com.nuvio.app.core.contracts.TrackerKind
import com.nuvio.app.core.contracts.TrackerSignIn
import com.nuvio.app.features.trackersync.api.PhoneLoginFailure
import com.nuvio.app.features.trackersync.internal.PhonePollStep
import com.nuvio.app.features.trackersync.internal.PutFollowUp
import com.nuvio.app.features.trackersync.internal.PutMode
import com.nuvio.app.features.trackersync.internal.PutOutcome
import com.nuvio.app.features.trackersync.internal.StoredSignIn
import com.nuvio.app.features.trackersync.internal.TrackerPhoneLoginPolicy
import com.nuvio.app.features.trackersync.internal.TrackerSignInPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackerSignInPolicyTest {
    private val now = 1_800_000_000L
    private fun signIn(access: String, refresh: String? = "r-$access", issued: Long? = now - 10, expiresIn: Long? = 86_400) =
        TrackerSignIn(access, refresh, issued, expiresIn)
    private fun stored(access: String, refresh: String? = "r-$access", issued: Long? = now - 10, expiresIn: Long? = 86_400) =
        StoredSignIn(TrackerKind.TRAKT, signIn(access, refresh, issued, expiresIn), revision = 3)

    @Test
    fun `known off makes no upload and no sign-out call`() {
        assertFalse(TrackerSignInPolicy.shouldUpload(false))
        assertFalse(TrackerSignInPolicy.shouldClearOnSignOut(false))
    }

    @Test
    fun `unknown and on both upload because the server answers off softly`() {
        assertTrue(TrackerSignInPolicy.shouldUpload(null))
        assertTrue(TrackerSignInPolicy.shouldUpload(true))
    }

    @Test
    fun `each server outcome maps to one follow-up`() {
        assertEquals(PutFollowUp.NONE, TrackerSignInPolicy.afterPut(PutOutcome.Stored(4)))
        assertEquals(PutFollowUp.REMEMBER_OFF, TrackerSignInPolicy.afterPut(PutOutcome.Off))
        assertEquals(PutFollowUp.ADOPT_SERVER, TrackerSignInPolicy.afterPut(PutOutcome.Stale))
        assertEquals(PutFollowUp.KEEP_LOCAL, TrackerSignInPolicy.afterPut(PutOutcome.Absent))
        assertEquals(PutFollowUp.KEEP_LOCAL, TrackerSignInPolicy.afterPut(PutOutcome.Exists))
        assertEquals(PutFollowUp.KEEP_LOCAL, TrackerSignInPolicy.afterPut(PutOutcome.Failed), "a failure is not retried in a loop")
    }

    @Test
    fun `server is asked only on an account with a missing tracker and a setting not known off`() {
        assertTrue(TrackerSignInPolicy.shouldCheckServer(true, setOf(TrackerKind.SIMKL), null))
        assertFalse(TrackerSignInPolicy.shouldCheckServer(true, emptySet(), null), "every tracker signed in: no call")
        assertFalse(TrackerSignInPolicy.shouldCheckServer(true, setOf(TrackerKind.TRAKT), false), "known off: no call")
        assertFalse(TrackerSignInPolicy.shouldCheckServer(false, setOf(TrackerKind.TRAKT), true), "no account: no call")
    }

    @Test
    fun `restore only into an empty slot`() {
        assertTrue(TrackerSignInPolicy.shouldRestore(null, stored("a"), emptySet(), now))
        assertFalse(TrackerSignInPolicy.shouldRestore(signIn("mine"), stored("a"), emptySet(), now), "local sign-in stays")
        assertFalse(TrackerSignInPolicy.shouldRestore(null, null, emptySet(), now))
    }

    @Test
    fun `a token the tracker rejected on this device is never restored again`() {
        // Regression shape: adopt -> 401 -> drop -> adopt the same dead token would loop forever.
        assertFalse(TrackerSignInPolicy.shouldRestore(null, stored("dead"), setOf("dead"), now))
        assertFalse(TrackerSignInPolicy.shouldAdoptAfterStale(signIn("x"), stored("dead"), setOf("dead"), now))
    }

    @Test
    fun `an expired token without a refresh token is not restored`() {
        val expired = stored("s", refresh = null, issued = now - 1_000, expiresIn = 500)
        assertFalse(TrackerSignInPolicy.shouldRestore(null, expired, emptySet(), now))
        val refreshable = stored("t", refresh = "r", issued = now - 1_000, expiresIn = 500)
        assertTrue(TrackerSignInPolicy.shouldRestore(null, refreshable, emptySet(), now), "refreshable is usable")
        val noExpiry = stored("u", refresh = null, issued = null, expiresIn = null)
        assertTrue(TrackerSignInPolicy.shouldRestore(null, noExpiry, emptySet(), now), "Simkl tokens do not expire")
    }

    @Test
    fun `after losing a refresh race the newer server copy replaces the local one`() {
        assertTrue(TrackerSignInPolicy.shouldAdoptAfterStale(signIn("loser"), stored("winner"), emptySet(), now))
        assertFalse(TrackerSignInPolicy.shouldAdoptAfterStale(signIn("same"), stored("same"), emptySet(), now), "same token: nothing to do")
    }

    @Test
    fun `local events map to server modes`() {
        assertEquals(PutMode.SIGN_IN, TrackerSignInPolicy.modeFor(TrackerSignInPolicy.LocalEvent.SIGNED_IN))
        assertEquals(PutMode.REFRESH, TrackerSignInPolicy.modeFor(TrackerSignInPolicy.LocalEvent.REFRESHED))
        assertEquals(PutMode.SEED, TrackerSignInPolicy.modeFor(TrackerSignInPolicy.LocalEvent.ALREADY_SIGNED_IN))
    }

    @Test
    fun `phone wait ends at the earlier of the local cap and the server expiry`() {
        assertEquals(1_000L + TrackerPhoneLoginPolicy.MAX_WAIT_MS, TrackerPhoneLoginPolicy.deadline(1_000L, null))
        assertEquals(60_000L, TrackerPhoneLoginPolicy.deadline(1_000L, serverExpiresAtEpochSec = 60))
    }

    @Test
    fun `phone poll reaches a terminal outcome`() {
        val deadline = 100_000L
        assertEquals(PhonePollStep.SignIn, TrackerPhoneLoginPolicy.onPoll("ready", 10, deadline, 0, 3_000))
        assertEquals(PhonePollStep.Fail(PhoneLoginFailure.EXPIRED), TrackerPhoneLoginPolicy.onPoll("expired", 10, deadline, 0, 3_000))
        assertEquals(PhonePollStep.Fail(PhoneLoginFailure.EXPIRED), TrackerPhoneLoginPolicy.onPoll("pending", deadline, deadline, 0, 3_000))
        assertEquals(PhonePollStep.Continue(3_000), TrackerPhoneLoginPolicy.onPoll("pending", 10, deadline, 0, 3_000))
        assertEquals(PhonePollStep.Continue(500), TrackerPhoneLoginPolicy.onPoll("pending", deadline - 500, deadline, 0, 3_000), "never sleeps past the deadline")
    }

    @Test
    fun `repeated network failures end the wait with a network error`() {
        val deadline = 100_000L
        assertEquals(PhonePollStep.Continue(3_000), TrackerPhoneLoginPolicy.onPoll(null, 10, deadline, 2, 3_000))
        assertEquals(
            PhonePollStep.Fail(PhoneLoginFailure.NETWORK),
            TrackerPhoneLoginPolicy.onPoll(null, 10, deadline, TrackerPhoneLoginPolicy.MAX_CONSECUTIVE_FAILURES, 3_000),
        )
    }

    @Test
    fun `phone poll interval is clamped`() {
        assertEquals(2_000L, TrackerPhoneLoginPolicy.intervalMs(0))
        assertEquals(3_000L, TrackerPhoneLoginPolicy.intervalMs(null))
        assertEquals(10_000L, TrackerPhoneLoginPolicy.intervalMs(600))
    }

    @Test
    fun `start failures map from the postgres code`() {
        assertEquals(PhoneLoginFailure.TOO_MANY, TrackerPhoneLoginPolicy.startFailure("54000"))
        assertEquals(PhoneLoginFailure.NOT_SIGNED_IN, TrackerPhoneLoginPolicy.startFailure("28000"))
        assertEquals(PhoneLoginFailure.NETWORK, TrackerPhoneLoginPolicy.startFailure(null))
    }

    @Test
    fun `approve page and its short form carry no token`() {
        assertEquals("https://tuvora.co/link/tracker", TrackerPhoneLoginPolicy.approvePage("https://tuvora.co/"))
        assertEquals("tuvora.co/link/tracker", TrackerPhoneLoginPolicy.shortUrl("https://tuvora.co/link/tracker?code=AB12CD34&t=trakt"))
    }

    @Test
    fun `nonce is 32 lowercase hex characters`() {
        val nonce = TrackerPhoneLoginPolicy.nonce(ByteArray(16) { (it * 17).toByte() })
        assertEquals(32, nonce.length)
        assertTrue(nonce.all { it in "0123456789abcdef" })
        assertEquals("00112233445566778899aabbccddeeff", nonce)
    }
}

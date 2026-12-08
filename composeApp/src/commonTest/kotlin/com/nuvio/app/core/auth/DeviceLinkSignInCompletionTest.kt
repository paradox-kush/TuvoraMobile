package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

// Regression for 2026-12-07 (Apple TV, prod): the code was approved at tuvora.co/link, the TV showed
// "Login approved. Finishing sign in…" and stayed there forever; after a relaunch it was still not signed
// in. The device was on a local "continue without account" identity (Settings > Account > Sign in, DR-44):
// AuthRepository ignores every Supabase session while that marker is set, and the device-link path never
// cleared it, so the imported session never became the app's account. Nothing bounded the wait either.
class DeviceLinkSignInCompletionTest {

    // The work runs where the repository runs it: a supervisor scope of its own (on the test clock), so a
    // failing exchange is the Deferred's to report, as in production, not runTest's backgroundScope's.
    private fun TestScope.workScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    @Test
    fun `an approved code adopts the account over a local anonymous identity`() = runTest {
        var anonymousId: String? = "local-anon"
        val published = mutableListOf<AuthState>()

        val adopted = adoptAccountSession(
            clearAnonymousId = { anonymousId = null },
            signedInUser = { SignedInAccount(userId = "user-1", email = "a@example.com") },
            validate = { true },
            publish = { published += it },
        )

        assertTrue(adopted, "an adopted account is reported, so the device link can finish")

        assertNull(anonymousId, "the local identity must not outlive an account sign-in")
        assertEquals(
            listOf<AuthState>(AuthState.Authenticated(userId = "user-1", email = "a@example.com", isAnonymous = false)),
            published,
        )
    }

    @Test
    fun `no session yet only drops the local identity`() = runTest {
        var anonymousId: String? = "local-anon"
        val published = mutableListOf<AuthState>()

        val adopted = adoptAccountSession(
            clearAnonymousId = { anonymousId = null },
            signedInUser = { null },
            validate = { true },
            publish = { published += it },
        )

        assertFalse(adopted, "no session is not an adopted account: the device link must fail, not wait")
        assertNull(anonymousId)
        assertTrue(published.isEmpty())
    }

    @Test
    fun `a session the server rejects is not published`() = runTest {
        val published = mutableListOf<AuthState>()

        val adopted = adoptAccountSession(
            clearAnonymousId = {},
            signedInUser = { SignedInAccount(userId = "user-1", email = null) },
            validate = { false },
            publish = { published += it },
        )

        assertFalse(adopted, "a rejected session is reported as not adopted")
        assertTrue(published.isEmpty())
    }

    @Test
    fun `an exchange that never returns ends as a completion failure at the deadline`() = runTest {
        val outcome = async {
            completeDeviceLinkWithin(deadline = 30.seconds, workScope = workScope()) { awaitCancellation() }
        }

        delay(29.seconds)
        assertFalse(outcome.isCompleted, "still within the deadline")
        delay(2.seconds)
        assertTrue(outcome.isCompleted, "the wait must end at the deadline")
        assertEquals(DeviceLinkAuthFailure.Complete, outcome.await())
    }

    @Test
    fun `the deadline holds even when the work ignores cancellation`() = runTest {
        val release = CompletableDeferred<Unit>()
        val outcome = async {
            completeDeviceLinkWithin(deadline = 30.seconds, workScope = workScope()) {
                withContext(NonCancellable) { release.await() }
            }
        }

        delay(31.seconds)
        assertTrue(outcome.isCompleted)
        assertEquals(DeviceLinkAuthFailure.Complete, outcome.await())
        release.complete(Unit)
    }

    @Test
    fun `a completed exchange is a success`() = runTest {
        val outcome = completeDeviceLinkWithin(deadline = 30.seconds, workScope = workScope()) { delay(3.seconds) }
        assertNull(outcome)
    }

    @Test
    fun `a failing exchange is a completion failure and is reported`() = runTest {
        val reported = mutableListOf<Throwable>()
        val outcome = completeDeviceLinkWithin(
            deadline = 30.seconds,
            workScope = workScope(),
            onFailure = { reported += it },
        ) { error("exchange 500") }

        assertEquals(DeviceLinkAuthFailure.Complete, outcome)
        assertEquals(1, reported.size)
    }

    @Test
    fun `work cancelled underneath the caller is a failure and not a silent stop`() = runTest {
        val outcome = completeDeviceLinkWithin(deadline = 30.seconds, workScope = workScope()) {
            throw CancellationException("engine tore the call down")
        }
        assertEquals(DeviceLinkAuthFailure.Complete, outcome)
    }

    @Test
    fun `a stuck code whose work has ended does not block a fresh start`() {
        val finishing = DeviceLinkAuthState.Waiting(code = "ABC-123", verificationUrl = "u", isCompleting = true)
        assertFalse(deviceLinkKeepsRunningSession(finishing, sessionJobActive = false))
        assertFalse(deviceLinkKeepsRunningSession(DeviceLinkAuthState.Starting, sessionJobActive = false))
    }

    @Test
    fun `a code that is still running is kept`() {
        val waiting = DeviceLinkAuthState.Waiting(code = "ABC-123", verificationUrl = "u")
        assertTrue(deviceLinkKeepsRunningSession(waiting, sessionJobActive = true))
        assertTrue(deviceLinkKeepsRunningSession(DeviceLinkAuthState.Starting, sessionJobActive = true))
        assertFalse(deviceLinkKeepsRunningSession(DeviceLinkAuthState.Idle, sessionJobActive = true))
        assertFalse(
            deviceLinkKeepsRunningSession(DeviceLinkAuthState.Failed(DeviceLinkAuthFailure.Complete), sessionJobActive = true),
        )
    }
}

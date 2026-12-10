package com.nuvio.app.features.profiles.kids

// Own folder so tvosCore can run these (kids marker + management PIN gate) without the rest of the
// profiles tests: see tvosCore/build.gradle.kts commonTest.
import com.nuvio.app.features.profiles.*

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileEditGateTest {
    private val guardian = NuvioProfile(profileIndex = 1, name = "Parent", pinEnabled = true)
    private val secondGuardian = NuvioProfile(profileIndex = 3, name = "Other", pinEnabled = true)
    private val kid = NuvioProfile(profileIndex = 2, name = "Kid", isKids = true)
    private val adultNoPin = NuvioProfile(profileIndex = 1, name = "Parent")

    private fun TestScope.gate(
        canCheckPins: Boolean = true,
        onVerified: (Int, String) -> Unit = { _, _ -> },
        check: suspend (Int, String) -> PinCheckOutcome,
    ) = ProfileEditGate(
        scope = backgroundScope,
        check = check,
        canCheckPins = { canCheckPins },
        onVerified = onVerified,
        deadlineMillis = 1_000,
    )

    private fun answered(unlocked: Boolean, retryAfter: Int = 0) =
        PinCheckOutcome.Answered(PinVerifyResult(unlocked = unlocked, retryAfterSeconds = retryAfter))

    @Test
    fun `no guardian runs the action at once`() = runTest {
        var opened = false
        val gate = gate { _, _ -> error("must not check") }
        gate.request(listOf(adultNoPin, kid), sessionProfile = null) { opened = true }
        assertTrue(opened, "no guardian means no gate")
        assertEquals(ProfileEditGateState.Locked, gate.state.value, "nothing was unlocked")
    }

    @Test
    fun `one guardian goes straight to its pin`() = runTest {
        val gate = gate { _, _ -> answered(true) }
        gate.request(listOf(guardian, kid), sessionProfile = null) {}
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "single guardian prompt")
    }

    @Test
    fun `several guardians are offered first`() = runTest {
        val gate = gate { _, _ -> answered(true) }
        gate.request(listOf(guardian, kid, secondGuardian), sessionProfile = null) {}
        assertEquals(
            ProfileEditGateState.ChoosingGuardian(listOf(guardian, secondGuardian)),
            gate.state.value,
            "choose which adult unlocks",
        )
        gate.chooseGuardian(secondGuardian)
        assertEquals(ProfileEditGateState.EnteringPin(secondGuardian), gate.state.value, "then that adult's PIN")
    }

    @Test
    fun `correct pin unlocks and runs the action`() = runTest {
        var checkedIndex = -1
        var opened = false
        val gate = gate { index, _ -> checkedIndex = index; answered(true) }
        gate.request(listOf(guardian, kid), sessionProfile = null) { opened = true }
        val result = gate.submitPin("1234")
        assertTrue(result.unlocked, "dialog sees success")
        assertEquals(1, checkedIndex, "the guardian's PIN was checked")
        assertTrue(opened, "pending action ran")
        assertEquals(ProfileEditGateState.Unlocked, gate.state.value, "management unlocked")
    }

    @Test
    fun `unlocked runs later requests without asking until locked`() = runTest {
        var count = 0
        val gate = gate { _, _ -> answered(true) }
        gate.request(listOf(guardian), sessionProfile = null) { count++ }
        gate.submitPin("1234")
        gate.request(listOf(guardian), sessionProfile = null) { count++ }
        assertEquals(2, count, "second request runs while unlocked")
        gate.lock()
        gate.request(listOf(guardian), sessionProfile = null) { count++ }
        assertEquals(2, count, "after leaving management it asks again")
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "prompted again")
    }

    @Test
    fun `wrong pin stays on the prompt`() = runTest {
        var opened = false
        val gate = gate { _, _ -> answered(false) }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        val result = gate.submitPin("0000")
        assertFalse(result.unlocked, "dialog shows incorrect PIN")
        assertFalse(opened, "action did not run")
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "still asking")
    }

    @Test
    fun `server lockout is passed to the prompt`() = runTest {
        val gate = gate { _, _ -> answered(false, retryAfter = 30) }
        gate.request(listOf(guardian), sessionProfile = null) {}
        val result = gate.submitPin("0000")
        assertEquals(30, result.retryAfterSeconds, "dialog shows the existing lockout message")
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "still locked")
    }

    @Test
    fun `check error fails closed`() = runTest {
        var opened = false
        val gate = gate { _, _ -> PinCheckOutcome.Error }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        val result = gate.submitPin("1234")
        assertFalse(result.unlocked, "an error is never unlocked")
        assertFalse(opened, "action did not run")
        assertEquals(ProfileEditGateState.Failed(guardian), gate.state.value, "shows Couldn't check the PIN")
    }

    @Test
    fun `thrown check fails closed`() = runTest {
        val gate = gate { _, _ -> throw IllegalStateException("network") }
        gate.request(listOf(guardian), sessionProfile = null) {}
        gate.submitPin("1234")
        assertEquals(ProfileEditGateState.Failed(guardian), gate.state.value, "a throw is an error not an unlock")
    }

    @Test
    fun `check past its deadline fails closed`() = runTest {
        val gate = gate { _, _ -> awaitCancellation() }
        gate.request(listOf(guardian), sessionProfile = null) {}
        gate.submitPin("1234")
        assertEquals(ProfileEditGateState.Failed(guardian), gate.state.value, "a hung check ends at the deadline")
    }

    @Test
    fun `retry after an error can unlock`() = runTest {
        var calls = 0
        var opened = false
        val gate = gate { _, _ -> if (calls++ == 0) PinCheckOutcome.Error else answered(true) }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        gate.submitPin("1234")
        gate.retry()
        runCurrent()
        assertEquals(ProfileEditGateState.Unlocked, gate.state.value, "retry reached the server and unlocked")
        assertTrue(opened, "pending action ran after retry")
    }

    @Test
    fun `cancel drops the pending action`() = runTest {
        var opened = false
        val gate = gate { _, _ -> answered(true) }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        gate.cancel()
        assertEquals(ProfileEditGateState.Locked, gate.state.value, "prompt dismissed")
        assertFalse(opened, "nothing opened")
    }

    // Review fix 2: a check from a dismissed prompt must not unlock a later one.
    @Test
    fun `stale retry cannot unlock a later prompt`() = runTest {
        val slowAnswer = CompletableDeferred<PinCheckOutcome>()
        var calls = 0
        var firstOpened = false
        var secondOpened = false
        val gate = gate { _, _ ->
            if (calls++ == 0) PinCheckOutcome.Error else withContext(NonCancellable) { slowAnswer.await() }
        }
        gate.request(listOf(guardian), sessionProfile = null) { firstOpened = true }
        gate.submitPin("1234")
        gate.retry()
        runCurrent()
        gate.lock()
        gate.request(listOf(guardian), sessionProfile = null) { secondOpened = true }
        slowAnswer.complete(answered(true))
        runCurrent()
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "new prompt still asking")
        assertFalse(firstOpened, "old action dropped")
        assertFalse(secondOpened, "new action not run by the old check")
    }

    @Test
    fun `check from a dismissed dialog is discarded and not cached`() = runTest {
        val slowAnswer = CompletableDeferred<PinCheckOutcome>()
        var cached = false
        var opened = false
        val gate = gate(onVerified = { _, _ -> cached = true }) { _, _ ->
            withContext(NonCancellable) { slowAnswer.await() }
        }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        // The dialog's own coroutine keeps waiting; the user dismisses and opens a new prompt.
        val submit = launch { gate.submitPin("1234") }
        runCurrent()
        gate.cancel()
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        slowAnswer.complete(answered(true))
        submit.join()
        assertFalse(cached, "a stale success must not cache the PIN")
        assertFalse(opened, "nor run an action")
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "the new prompt is untouched")
    }

    @Test
    fun `a current success caches the pin once`() = runTest {
        val cached = mutableListOf<Pair<Int, String>>()
        val gate = gate(onVerified = { index, pin -> cached += index to pin }) { _, _ -> answered(true) }
        gate.request(listOf(guardian), sessionProfile = null) {}
        gate.submitPin("1234")
        assertEquals(listOf(1 to "1234"), cached, "cached for the guardian that unlocked")
    }

    // Review fix 3: signed out with cached guardians.
    @Test
    fun `signed out with a cached guardian asks to sign in without a check`() = runTest {
        var checked = false
        var opened = false
        val gate = gate(canCheckPins = false) { _, _ -> checked = true; answered(true) }
        gate.request(listOf(guardian, kid), sessionProfile = null) { opened = true }
        assertEquals(ProfileEditGateState.SignInRequired, gate.state.value, "Sign in to manage profiles")
        assertFalse(checked, "no network call")
        assertFalse(opened, "stays closed")
        gate.cancel()
        assertEquals(ProfileEditGateState.Locked, gate.state.value, "OK dismisses")
    }

    @Test
    fun `requires sign in answer stays closed without retry`() = runTest {
        var opened = false
        val gate = gate { _, _ -> PinCheckOutcome.RequiresSignIn }
        gate.request(listOf(guardian), sessionProfile = null) { opened = true }
        gate.submitPin("1234")
        assertEquals(ProfileEditGateState.SignInRequired, gate.state.value, "not Failed so no Retry")
        gate.retry()
        assertEquals(ProfileEditGateState.SignInRequired, gate.state.value, "retry does nothing here")
        assertFalse(opened, "stays closed")
    }

    // Review fix 1: the in-app route passes the real session.
    private val parentNoPin = NuvioProfile(profileIndex = 1, name = "Parent")

    private fun saveKidAsAdult(editorActive: NuvioProfile?, profiles: List<NuvioProfile>) =
        ProfileSavePayloads.forUpdate(
            existing = profiles,
            edited = kid.toPushPayload().copy(isKids = false),
            editorActiveProfile = editorActive,
        ).single { it.profileIndex == kid.profileIndex }.isKids

    @Test
    fun `kid session without a guardian keeps the flag on save`() = runTest {
        val profiles = listOf(parentNoPin, kid)
        var opened = false
        val gate = gate { _, _ -> error("no guardian so no check") }
        gate.request(profiles, sessionProfile = kid) { opened = true }
        assertTrue(opened, "no guardian means no gate")
        val editorActive = ProfileEditGatePolicy.editorActiveProfile(kid, gate.isUnlocked)
        assertEquals(kid, editorActive, "the kid's session is the editor context")
        assertTrue(saveKidAsAdult(editorActive, profiles), "a kid session cannot clear its flag")
    }

    @Test
    fun `kid session with a guardian unlock applies the requested flag`() = runTest {
        val profiles = listOf(guardian, kid)
        var opened = false
        val gate = gate { _, _ -> answered(true) }
        gate.request(profiles, sessionProfile = kid) { opened = true }
        assertEquals(ProfileEditGateState.EnteringPin(guardian), gate.state.value, "kid session is asked")
        gate.submitPin("1234")
        assertTrue(opened, "unlocked")
        val editorActive = ProfileEditGatePolicy.editorActiveProfile(kid, gate.isUnlocked)
        assertEquals(null, editorActive, "a guardian unlock lifts the kids lock")
        assertFalse(saveKidAsAdult(editorActive, profiles), "the parent's change is saved")
    }

    @Test
    fun `adult guardian session is not asked for a pin`() = runTest {
        var checked = false
        var opened = false
        val gate = gate { _, _ -> checked = true; answered(true) }
        gate.request(listOf(guardian, kid), sessionProfile = guardian) { opened = true }
        assertTrue(opened, "management opens at once")
        assertFalse(checked, "no PIN asked")
    }
}

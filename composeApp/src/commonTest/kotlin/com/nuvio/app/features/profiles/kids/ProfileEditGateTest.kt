package com.nuvio.app.features.profiles.kids

// Own folder so tvosCore can run these (kids marker + management PIN gate) without the rest of the
// profiles tests: see tvosCore/build.gradle.kts commonTest.
import com.nuvio.app.features.profiles.*

import kotlinx.coroutines.awaitCancellation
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

    private fun TestScope.gate(check: suspend (Int, String) -> PinCheckOutcome) =
        ProfileEditGate(scope = backgroundScope, check = check, deadlineMillis = 1_000)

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
}

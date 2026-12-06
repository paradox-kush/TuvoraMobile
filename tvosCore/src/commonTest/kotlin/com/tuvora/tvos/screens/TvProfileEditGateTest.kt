package com.tuvora.tvos.screens

import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.PinCheckOutcome
import com.nuvio.app.features.profiles.PinVerifyResult
import com.nuvio.app.features.profiles.ProfileEditGateState
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Apple TV's door to the shared management PIN gate, and the PIN overlay's manage mode. */
class TvProfileEditGateTest {
    private val guardian = NuvioProfile(profileIndex = 1, name = "Parent", pinEnabled = true)
    private val other = NuvioProfile(profileIndex = 3, name = "Other", pinEnabled = true)
    private val kid = NuvioProfile(profileIndex = 2, name = "Kid", isKids = true)
    private val adultNoPin = NuvioProfile(profileIndex = 1, name = "Parent")

    private fun TestScope.host(signedIn: Boolean, check: suspend (Int, String) -> PinCheckOutcome = { _, _ -> PinCheckOutcome.Error }) =
        TvProfileEditGateHost(scope = backgroundScope, check = check, isSignedIn = { signedIn })

    @Test
    fun `signed out opens management without a gate`() = runTest {
        var opened = false
        val host = host(signedIn = false) { _, _ -> error("must not check") }
        host.request(listOf(guardian, kid)) { opened = true }
        assertTrue(opened, "no PIN can be checked while signed out")
        assertNull(host.prompt(host.state.value), "nothing prompted")
    }

    @Test
    fun `signed in with one guardian prompts for its pin`() = runTest {
        var opened = false
        val host = host(signedIn = true)
        host.request(listOf(guardian, kid)) { opened = true }
        assertFalse(opened, "management waits for the PIN")
        assertEquals(TvEditGatePrompt(pinFor = guardian), host.prompt(host.state.value), "PIN overlay for the guardian")
    }

    @Test
    fun `several guardians prompt a chooser`() = runTest {
        val host = host(signedIn = true)
        host.request(listOf(guardian, kid, other)) {}
        assertEquals(TvEditGatePrompt(guardians = listOf(guardian, other)), host.prompt(host.state.value), "choose the adult")
    }

    @Test
    fun `a check error shows the failed prompt and stays locked`() = runTest {
        var opened = false
        val host = host(signedIn = true) { _, _ -> PinCheckOutcome.Error }
        host.request(listOf(guardian)) { opened = true }
        host.submitPin("1234")
        assertEquals(TvEditGatePrompt(pinFor = guardian, failed = true), host.prompt(host.state.value), "Couldn't check the PIN")
        assertFalse(opened, "never unlocks on an error")
    }

    @Test
    fun `a correct pin runs the action and clears the prompt`() = runTest {
        var opened = false
        val host = host(signedIn = true) { _, _ -> PinCheckOutcome.Answered(PinVerifyResult(unlocked = true)) }
        host.request(listOf(guardian)) { opened = true }
        host.submitPin("1234")
        assertTrue(opened, "pending action ran")
        assertEquals(ProfileEditGateState.Unlocked, host.state.value, "unlocked")
        assertNull(host.prompt(host.state.value), "no prompt while unlocked")
        host.lock()
        assertEquals(ProfileEditGateState.Locked, host.state.value, "leaving the picker re-locks")
    }

    @Test
    fun `no pin hint is judged on the account as it would be saved`() {
        assertTrue(
            TvProfileEditGateHost.noPinHintAsSaved(listOf(adultNoPin), editingIndex = null, isKids = true),
            "creating the first kids profile with no guardian",
        )
        assertTrue(
            TvProfileEditGateHost.noPinHintAsSaved(listOf(adultNoPin, kid.copy(isKids = false)), editingIndex = 2, isKids = true),
            "marking an existing profile",
        )
        assertFalse(
            TvProfileEditGateHost.noPinHintAsSaved(listOf(guardian), editingIndex = null, isKids = true),
            "a guardian exists",
        )
        assertFalse(
            TvProfileEditGateHost.noPinHintAsSaved(listOf(adultNoPin, kid), editingIndex = 2, isKids = false),
            "un-marking the only kids profile",
        )
    }

    @Test
    fun `manage mode pin verifies and never opens the guardian profile`() {
        val p = TvProfileManagePolicy
        val action = p.submit(TvPinFlowState(TvPinMode.VerifyForManage), "1234")
        assertEquals(TvPinActionKind.Verify, action.kind, "a 4-digit entry is checked")
        assertEquals(TvPinVerifiedKind.UnlockManagement, p.verified(TvPinMode.VerifyForManage), "not OpenProfile")
        assertEquals("Enter Parent's PIN to manage profiles.", p.heading(TvPinFlowState(TvPinMode.VerifyForManage), "Parent"))
        assertTrue(p.showsForgotHint(TvPinMode.VerifyForManage), "an existing PIN is asked for")
    }
}

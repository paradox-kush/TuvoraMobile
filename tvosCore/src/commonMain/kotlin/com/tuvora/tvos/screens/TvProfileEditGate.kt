package com.tuvora.tvos.screens

import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.PinCheckOutcome
import com.nuvio.app.features.profiles.PinVerifyResult
import com.nuvio.app.features.profiles.ProfileEditGate
import com.nuvio.app.features.profiles.ProfileEditGatePolicy
import com.nuvio.app.features.profiles.ProfileEditGateState
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * What the Apple TV picker draws for the management PIN gate, flattened from [ProfileEditGateState]
 * so SwiftUI needs no sealed-type switch: choose a guardian, enter one's PIN, "Couldn't check the
 * PIN." with Retry / Cancel, or "Sign in to manage profiles." with OK only. Null when nothing is
 * prompted (locked and idle, or unlocked).
 */
data class TvEditGatePrompt(
    val guardians: List<NuvioProfile> = emptyList(),
    val pinFor: NuvioProfile? = null,
    val failed: Boolean = false,
    val retrying: Boolean = false,
    val signInRequired: Boolean = false,
)

/**
 * Apple TV's door to the shared profile-management PIN gate ([ProfileEditGate], the same holder the
 * phone and desktop pickers use). One gate for the picker, its deadline (15 s) and fail-closed check
 * ([ProfileRepository.checkPinForProfileManagement]: no offline-cache fallback) unchanged.
 */
class TvProfileEditGateHost(
    scope: CoroutineScope,
    check: suspend (Int, String) -> PinCheckOutcome,
    canCheckPins: () -> Boolean = { true },
    onVerified: (Int, String) -> Unit = { _, _ -> },
) {
    val gate = ProfileEditGate(scope = scope, check = check, canCheckPins = canCheckPins, onVerified = onVerified)
    val state: StateFlow<ProfileEditGateState> get() = gate.state

    /**
     * Runs [action] once management may open. [sessionProfile] is the active profile when the picker
     * was opened from inside the app (Settings → Manage Profiles / Switch profile), null at the launch
     * picker. Signed out the gate still applies when a cached guardian PIN exists: it answers
     * SignInRequired without a check (no network call) and management stays shut.
     */
    fun request(profiles: List<NuvioProfile>, sessionProfile: NuvioProfile?, action: () -> Unit) {
        gate.request(profiles, sessionProfile = sessionProfile, action = action)
    }

    /** The editor's context: null once a guardian unlocked, else the session (shared policy). */
    fun editorActiveProfile(sessionProfile: NuvioProfile?): NuvioProfile? =
        ProfileEditGatePolicy.editorActiveProfile(sessionProfile, gateUnlocked = gate.isUnlocked)

    fun prompt(state: ProfileEditGateState): TvEditGatePrompt? = when (state) {
        is ProfileEditGateState.ChoosingGuardian -> TvEditGatePrompt(guardians = state.guardians)
        is ProfileEditGateState.EnteringPin -> TvEditGatePrompt(pinFor = state.guardian)
        is ProfileEditGateState.Failed -> TvEditGatePrompt(pinFor = state.guardian, failed = true, retrying = state.isRetrying)
        ProfileEditGateState.SignInRequired -> TvEditGatePrompt(signInRequired = true)
        ProfileEditGateState.Locked, ProfileEditGateState.Unlocked -> null
    }

    fun chooseGuardian(guardian: NuvioProfile) = gate.chooseGuardian(guardian)
    suspend fun submitPin(pin: String): PinVerifyResult = gate.submitPin(pin)
    fun retry() = gate.retry()
    fun cancel() = gate.cancel()
    fun lock() = gate.lock()

    companion object {
        const val FAILED_TITLE = "Couldn't check the PIN."
        const val FAILED_MESSAGE = "Profile editing stays locked until the PIN can be checked."
        const val CHOOSE_TITLE = "Unlock profile management"
        const val CHOOSE_MESSAGE = "Choose an adult profile and enter its PIN."
        const val SIGN_IN_TITLE = "Manage Profiles"
        const val SIGN_IN_MESSAGE = "Sign in to manage profiles."
        const val OK = "OK"
        const val RETRY = "Retry"
        const val CANCEL = "Cancel"

        /**
         * [ProfileEditGatePolicy.noPinHint] judged on the account as the editor's save would leave it
         * (the phone editor's rule), so the hint shows while a first kids profile is being set up.
         * [editingIndex] null = creating a profile.
         */
        fun noPinHintAsSaved(profiles: List<NuvioProfile>, editingIndex: Int?, isKids: Boolean): Boolean {
            val asSaved = profiles.map { if (it.profileIndex == editingIndex) it.copy(isKids = isKids) else it } +
                listOfNotNull(NuvioProfile(isKids = true).takeIf { editingIndex == null && isKids })
            return ProfileEditGatePolicy.noPinHint(asSaved)
        }
    }
}

/** The app-wide instance Swift uses: `TvProfileEditGate.shared.host`. */
object TvProfileEditGate {
    val host: TvProfileEditGateHost = TvProfileEditGateHost(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        check = { index, pin -> ProfileRepository.checkPinForProfileManagement(index, pin) },
        canCheckPins = { ProfileRepository.canCheckPinsOnServer() },
        onVerified = { index, pin -> ProfileRepository.rememberVerifiedPin(index, pin) },
    )
}

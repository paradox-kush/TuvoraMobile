package com.tuvora.tvos.screens

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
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
 * so SwiftUI needs no sealed-type switch: choose a guardian, enter one's PIN, or "Couldn't check the
 * PIN." with Retry / Cancel. Null when nothing is prompted (locked and idle, or unlocked).
 */
data class TvEditGatePrompt(
    val guardians: List<NuvioProfile> = emptyList(),
    val pinFor: NuvioProfile? = null,
    val failed: Boolean = false,
    val retrying: Boolean = false,
)

/**
 * Apple TV's door to the shared profile-management PIN gate ([ProfileEditGate], the same holder the
 * phone and desktop pickers use). One gate for the picker, its deadline (15 s) and fail-closed check
 * ([ProfileRepository.checkPinForProfileManagement]: no offline-cache fallback) unchanged.
 */
class TvProfileEditGateHost(
    scope: CoroutineScope,
    check: suspend (Int, String) -> PinCheckOutcome,
    private val isSignedIn: () -> Boolean,
) {
    val gate = ProfileEditGate(scope = scope, check = check)
    val state: StateFlow<ProfileEditGateState> get() = gate.state

    /**
     * Runs [action] once management may open. The picker is outside any profile session, so the
     * session profile is null. Signed out there is no gate: the PIN can't be checked, and kept
     * profiles may carry a stale pinEnabled that would otherwise lock management shut for good.
     */
    fun request(profiles: List<NuvioProfile>, action: () -> Unit) {
        if (!isSignedIn()) {
            action()
            return
        }
        gate.request(profiles, sessionProfile = null, action = action)
    }

    fun prompt(state: ProfileEditGateState): TvEditGatePrompt? = when (state) {
        is ProfileEditGateState.ChoosingGuardian -> TvEditGatePrompt(guardians = state.guardians)
        is ProfileEditGateState.EnteringPin -> TvEditGatePrompt(pinFor = state.guardian)
        is ProfileEditGateState.Failed -> TvEditGatePrompt(pinFor = state.guardian, failed = true, retrying = state.isRetrying)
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
        isSignedIn = { AuthRepository.state.value is AuthState.Authenticated },
    )
}

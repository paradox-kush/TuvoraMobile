package com.nuvio.app.features.profiles

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What a guardian-PIN check came back with. Only an [Answered] unlocked result ever unlocks. */
sealed interface PinCheckOutcome {
    data class Answered(val result: PinVerifyResult) : PinCheckOutcome
    /** The check could not be made (network, timeout, server error). Retry may succeed. */
    data object Error : PinCheckOutcome
    /** No signed-in session to check against. Retry cannot succeed until the user signs in. */
    data object RequiresSignIn : PinCheckOutcome
}

sealed interface ProfileEditGateState {
    data object Locked : ProfileEditGateState
    data class ChoosingGuardian(val guardians: List<NuvioProfile>) : ProfileEditGateState
    data class EnteringPin(val guardian: NuvioProfile) : ProfileEditGateState
    /** The check errored or ran past its deadline: management stays shut until Retry succeeds. */
    data class Failed(val guardian: NuvioProfile, val isRetrying: Boolean = false) : ProfileEditGateState
    /** Signed out with cached PIN-protected profiles: management stays shut, no Retry. */
    data object SignInRequired : ProfileEditGateState
    data object Unlocked : ProfileEditGateState
}

/**
 * State holder for the profile-management PIN gate ([ProfileEditGatePolicy]). No Compose, no
 * network: the check is injected, so the decision flow tests without either.
 *
 * Fails closed: an error or a check that outlives [deadlineMillis] lands in [ProfileEditGateState.Failed],
 * never [ProfileEditGateState.Unlocked]. The deadline is held here, not by the check, so the gate ends
 * the wait even if the check ignores cancellation. Unlocked lasts until [lock] — called when the user
 * leaves profile management.
 *
 * Every prompt has a generation, bumped by [request] and [lock]. A check that returns after its
 * prompt was dismissed or replaced is discarded: it can neither unlock a later prompt nor run
 * [onVerified] (which caches the PIN).
 *
 * @param canCheckPins false when there is no signed-in session; the gate then answers
 *   [ProfileEditGateState.SignInRequired] without calling [check].
 * @param onVerified called once for a still-current successful check (e.g. to cache the PIN).
 */
class ProfileEditGate(
    private val scope: CoroutineScope,
    private val check: suspend (profileIndex: Int, pin: String) -> PinCheckOutcome,
    private val canCheckPins: () -> Boolean = { true },
    private val onVerified: (profileIndex: Int, pin: String) -> Unit = { _, _ -> },
    private val deadlineMillis: Long = DEFAULT_DEADLINE_MILLIS,
) {
    private val _state = MutableStateFlow<ProfileEditGateState>(ProfileEditGateState.Locked)
    val state: StateFlow<ProfileEditGateState> = _state.asStateFlow()

    val isUnlocked: Boolean get() = _state.value == ProfileEditGateState.Unlocked

    private var pendingAction: (() -> Unit)? = null
    // Kept only while Failed, so Retry can re-run the same check; cleared on unlock/lock.
    private var pinForRetry: String? = null
    private var retryJob: Job? = null
    private var generation = 0

    /** Runs [action] now when no PIN is needed (or already unlocked); otherwise after unlocking. */
    fun request(profiles: List<NuvioProfile>, sessionProfile: NuvioProfile?, action: () -> Unit) {
        when (_state.value) {
            ProfileEditGateState.Unlocked -> {
                action()
                return
            }
            ProfileEditGateState.Locked -> Unit
            else -> return // a prompt is already showing
        }
        if (!ProfileEditGatePolicy.requiresPin(profiles, sessionProfile)) {
            action()
            return
        }
        generation++
        if (!canCheckPins()) {
            pendingAction = null
            _state.value = ProfileEditGateState.SignInRequired
            return
        }
        val guardians = ProfileEditGatePolicy.pinGuardians(profiles)
        pendingAction = action
        _state.value = if (guardians.size == 1) {
            ProfileEditGateState.EnteringPin(guardians.single())
        } else {
            ProfileEditGateState.ChoosingGuardian(guardians)
        }
    }

    fun chooseGuardian(guardian: NuvioProfile) {
        if (_state.value is ProfileEditGateState.ChoosingGuardian) {
            _state.value = ProfileEditGateState.EnteringPin(guardian)
        }
    }

    /**
     * Checks [pin] for the guardian being prompted. The result is what the PIN dialog shows:
     * wrong PIN and server lockout come back as the server's answer. An error moves the gate to
     * Failed (the dialog closes) and is reported to the dialog as not unlocked.
     */
    suspend fun submitPin(pin: String): PinVerifyResult {
        val guardian = (_state.value as? ProfileEditGateState.EnteringPin)?.guardian
            ?: return PinVerifyResult(unlocked = false)
        return runCheck(guardian, pin)
    }

    fun retry() {
        val failed = _state.value as? ProfileEditGateState.Failed ?: return
        if (failed.isRetrying) return
        val pin = pinForRetry ?: run {
            _state.value = ProfileEditGateState.EnteringPin(failed.guardian)
            return
        }
        _state.value = failed.copy(isRetrying = true)
        retryJob = scope.launch { runCheck(failed.guardian, pin) }
    }

    /** Dismisses any prompt without unlocking. */
    fun cancel() {
        if (_state.value != ProfileEditGateState.Unlocked) lock()
    }

    /** Leaves profile management: the next request asks again. In-flight checks are discarded. */
    fun lock() {
        generation++
        retryJob?.cancel()
        retryJob = null
        pendingAction = null
        pinForRetry = null
        _state.value = ProfileEditGateState.Locked
    }

    private suspend fun runCheck(guardian: NuvioProfile, pin: String): PinVerifyResult {
        val myGeneration = generation
        val outcome = boundedCheck(guardian.profileIndex, pin)
        if (myGeneration != generation) return PinVerifyResult(unlocked = false) // stale: dismissed or replaced
        return when (outcome) {
            is PinCheckOutcome.Answered -> {
                if (outcome.result.unlocked) {
                    pinForRetry = null
                    onVerified(guardian.profileIndex, pin)
                    _state.value = ProfileEditGateState.Unlocked
                    val action = pendingAction
                    pendingAction = null
                    action?.invoke()
                } else if (_state.value is ProfileEditGateState.Failed) {
                    // A retry reached the server and the PIN was wrong / locked out: ask again.
                    pinForRetry = null
                    _state.value = ProfileEditGateState.EnteringPin(guardian)
                }
                outcome.result
            }
            PinCheckOutcome.Error -> {
                pinForRetry = pin
                _state.value = ProfileEditGateState.Failed(guardian)
                PinVerifyResult(unlocked = false)
            }
            PinCheckOutcome.RequiresSignIn -> {
                pinForRetry = null
                pendingAction = null
                _state.value = ProfileEditGateState.SignInRequired
                PinVerifyResult(unlocked = false)
            }
        }
    }

    private suspend fun boundedCheck(profileIndex: Int, pin: String): PinCheckOutcome {
        val pending = scope.async {
            try {
                check(profileIndex, pin)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                PinCheckOutcome.Error
            }
        }
        return try {
            withTimeoutOrNull(deadlineMillis) { pending.await() } ?: PinCheckOutcome.Error
        } finally {
            // Deadline passed, or the caller (dialog / retry) was cancelled: stop the check.
            if (!pending.isCompleted) pending.cancel()
        }
    }

    companion object {
        const val DEFAULT_DEADLINE_MILLIS = 15_000L
    }
}

package com.tuvora.tvos.screens

import com.nuvio.app.features.devices.internal.SignedInDevicesController
import com.nuvio.app.features.devices.internal.SignedInDevicesCopy
import com.nuvio.app.features.devices.internal.SignedInDevicesUiState
import com.nuvio.app.features.devices.internal.SupabaseSignedInDevicesBackend
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

/**
 * Apple TV's door to Settings › Account › Signed-in devices. The list, its load deadline, the confirm and the revoke
 * are the phone's ([SignedInDevicesController], nuvio-backend list_my_sessions / revoke_my_session); this only flattens
 * them into one value SwiftUI draws ([TvSignedInDevicesView]). The current device's row never revokes remotely: it
 * raises [TvSignedInDevicesView.signOutRequested] and Swift opens Account's own "Sign out?" dialog.
 *
 * A revoked session's sign-out on THIS device needs nothing here: the shared SessionRevocationPlugin and AuthRepository
 * (both compiled into tvosCore) end it on the backend's next refusal.
 */
object TvSignedInDevices {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val controller by lazy { SignedInDevicesController(SupabaseSignedInDevicesBackend, scope) }
    private val signOutRequested = MutableStateFlow(false)
    private val onSignOutThisDevice: () -> Unit = { signOutRequested.value = true }

    /** What the group shows. A Loading past its deadline reads as Failed(timed out): one wake at the deadline, no poll. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val view: StateFlow<TvSignedInDevicesView> by lazy {
        controller.state.flatMapLatest { state -> effective(state) }
            .let { combine(it, signOutRequested) { view, signOut -> view.copy(signOutRequested = signOut) } }
            .stateIn(scope, SharingStarted.Eagerly, TvSignedInDevicesPolicy.view(SignedInDevicesUiState(), BoundedLoad.clock()))
    }

    private fun effective(state: SignedInDevicesUiState) = flow {
        emit(TvSignedInDevicesPolicy.view(state, BoundedLoad.clock()))
        val status = state.status
        if (status is LoadStatus.Loading) {
            val wait = status.deadlineAtMs - BoundedLoad.clock()
            if (wait > 0) delay(wait)
            emit(TvSignedInDevicesPolicy.view(state, BoundedLoad.clock()))
        }
    }

    /** The Account page appeared (and Retry). A load in flight is not stacked. */
    fun load() = controller.load()

    /** A row was chosen ([TvSignedInDeviceRow.sessionId]). Another device opens the confirm; this device asks Swift to sign out. */
    fun select(sessionId: String) {
        val device = controller.state.value.devices.firstOrNull { it.sessionId == sessionId } ?: return
        controller.select(device, onSignOutThisDevice)
    }

    fun confirm() = controller.confirmRevoke(onSignOutThisDevice)

    fun cancel() = controller.cancelRevoke()

    /** Swift opened Account's "Sign out?" dialog for [TvSignedInDevicesView.signOutRequested]. */
    fun signOutHandled() {
        signOutRequested.value = false
    }
}

/** [phase] is one of the constants. Strings are final copy (SignedInDevicesCopy). */
data class TvSignedInDevicesView(
    val phase: String,
    val title: String,
    val message: String,
    val rows: List<TvSignedInDeviceRow>,
    val confirm: TvSignedInDeviceConfirm?,
    val signOutRequested: Boolean = false,
) {
    companion object {
        const val LOADING = "loading"
        const val FAILED = "failed"
        const val EMPTY = "empty"
        const val LOADED = "loaded"
    }
}

data class TvSignedInDeviceRow(val sessionId: String, val name: String, val detail: String, val isCurrent: Boolean, val actionLabel: String)

data class TvSignedInDeviceConfirm(
    val title: String,
    val message: String,
    val error: String?,
    val busy: Boolean,
    val confirmLabel: String,
    val cancelLabel: String,
)

/** Pure: the shared state at [nowMs] → what the SwiftUI group draws. */
object TvSignedInDevicesPolicy {
    fun view(state: SignedInDevicesUiState, nowMs: Long): TvSignedInDevicesView {
        val status = BoundedLoad.effectiveAt(state.status, nowMs)
        val confirm = state.pendingRevoke?.let {
            TvSignedInDeviceConfirm(
                title = SignedInDevicesCopy.confirmTitle(it.name),
                message = SignedInDevicesCopy.CONFIRM_BODY,
                error = state.revokeError,
                busy = state.revoking,
                confirmLabel = SignedInDevicesCopy.SIGN_OUT,
                cancelLabel = SignedInDevicesCopy.CANCEL,
            )
        }
        val title = SignedInDevicesCopy.SECTION_TITLE
        return when (status) {
            is LoadStatus.Idle, is LoadStatus.Loading -> TvSignedInDevicesView(TvSignedInDevicesView.LOADING, title, "Loading…", emptyList(), confirm)
            is LoadStatus.Failed -> TvSignedInDevicesView(
                TvSignedInDevicesView.FAILED,
                SignedInDevicesCopy.LOAD_FAILED_TITLE,
                if (status.timedOut) SignedInDevicesCopy.LOAD_TIMED_OUT_BODY else SignedInDevicesCopy.LOAD_FAILED_BODY,
                emptyList(),
                confirm,
            )
            is LoadStatus.Empty -> TvSignedInDevicesView(TvSignedInDevicesView.EMPTY, title, SignedInDevicesCopy.EMPTY, emptyList(), confirm)
            is LoadStatus.Loaded -> TvSignedInDevicesView(
                TvSignedInDevicesView.LOADED,
                title,
                "",
                state.devices.map { TvSignedInDeviceRow(it.sessionId, it.name, it.detail, it.isCurrent, SignedInDevicesCopy.SIGN_OUT) },
                confirm,
            )
        }
    }
}

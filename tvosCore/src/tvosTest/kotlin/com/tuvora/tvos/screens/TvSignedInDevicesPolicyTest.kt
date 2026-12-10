package com.tuvora.tvos.screens

import com.nuvio.app.features.devices.internal.SignedInDevice
import com.nuvio.app.features.devices.internal.SignedInDevicesCopy
import com.nuvio.app.features.devices.internal.SignedInDevicesUiState
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Apple TV's Settings › Account › Signed-in devices group draws for each shared state. */
class TvSignedInDevicesPolicyTest {
    private val now = 1_765_000_000_000L
    private val me = SignedInDevice("me", "Apple TV", "This device", isCurrent = true)
    private val tv = SignedInDevice("tv", "Living room", "Android TV · Active now", isCurrent = false)

    @Test
    fun loadedRowsCarryTheirSignOutAction() {
        val view = TvSignedInDevicesPolicy.view(SignedInDevicesUiState(status = LoadStatus.Loaded, devices = listOf(me, tv)), now)
        assertEquals(TvSignedInDevicesView.LOADED, view.phase, "phase")
        assertEquals(listOf("me", "tv"), view.rows.map { it.sessionId }, "rows in the shared order")
        assertTrue(view.rows.all { it.actionLabel == SignedInDevicesCopy.SIGN_OUT }, "every row signs out")
        assertNull(view.confirm, "no confirm until a row is chosen")
    }

    @Test
    fun aLoadPastItsDeadlineIsFailedTimedOutNotASpinner() {
        val loading = BoundedLoad.begin(LoadSurface.SIGNED_IN_DEVICES, nowMs = now)
        val state = SignedInDevicesUiState(status = loading)
        assertEquals(TvSignedInDevicesView.LOADING, TvSignedInDevicesPolicy.view(state, now).phase, "before the deadline")
        val late = TvSignedInDevicesPolicy.view(state, loading.deadlineAtMs)
        assertEquals(TvSignedInDevicesView.FAILED, late.phase, "at the deadline")
        assertEquals(SignedInDevicesCopy.LOAD_TIMED_OUT_BODY, late.message, "timed-out wording")
    }

    @Test
    fun aFailedLoadIsNeverDrawnAsEmpty() {
        val view = TvSignedInDevicesPolicy.view(SignedInDevicesUiState(status = LoadStatus.Failed(timedOut = false)), now)
        assertEquals(TvSignedInDevicesView.FAILED, view.phase, "phase")
        assertEquals(SignedInDevicesCopy.LOAD_FAILED_TITLE, view.title, "title says what failed")
        assertTrue(view.rows.isEmpty(), "no rows")
    }

    @Test
    fun theConfirmShowsBusyAndTheFailure() {
        val state = SignedInDevicesUiState(
            status = LoadStatus.Loaded, devices = listOf(me, tv),
            pendingRevoke = tv, revoking = false, revokeError = SignedInDevicesCopy.REVOKE_FAILED,
        )
        val confirm = TvSignedInDevicesPolicy.view(state, now).confirm
        assertEquals("Sign out Living room?", confirm?.title, "names the device")
        assertEquals(SignedInDevicesCopy.REVOKE_FAILED, confirm?.error, "failure kept in the open confirm")
        assertEquals(false, confirm?.busy, "not busy")
    }
}

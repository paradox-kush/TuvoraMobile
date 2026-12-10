package com.tuvora.tvos.screens

import com.nuvio.app.core.contracts.TrackerKind
import com.nuvio.app.features.trackersync.api.PhoneLoginFailure
import com.nuvio.app.features.trackersync.api.PhoneLoginState
import com.nuvio.app.features.trackersync.api.TrackerKeepStatus
import com.nuvio.app.features.trackersync.api.TrackerKeepView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Apple TV rows the SwiftUI screen draws from the shared tracker sign-in state. */
class TvTrackerSignInsTest {
    @Test
    fun `no account shows the row off and disabled without retry`() {
        val row = TvTrackerSignIns.row(TrackerKeepView(accountSignedIn = false))
        assertFalse(row.isOn)
        assertFalse(row.enabled)
        assertFalse(row.showRetry)
        assertEquals("Sign in to your Tuvora account to use this.", row.subtitle)
    }

    @Test
    fun `a failed read offers retry and never reads as off`() {
        val row = TvTrackerSignIns.row(TrackerKeepView(accountSignedIn = true, status = TrackerKeepStatus.Failed(false)))
        assertTrue(row.showRetry)
        assertFalse(row.enabled, "the switch cannot be flipped while the setting is unknown")
    }

    @Test
    fun `ready on is on and enabled until a save is in flight`() {
        val ready = TrackerKeepView(accountSignedIn = true, status = TrackerKeepStatus.Ready(true))
        assertTrue(TvTrackerSignIns.row(ready).isOn)
        assertTrue(TvTrackerSignIns.row(ready).enabled)
        assertFalse(TvTrackerSignIns.row(ready.copy(saving = true)).enabled)
    }

    @Test
    fun `phone states flatten to phases with a plain failure message`() {
        assertEquals("starting", TvTrackerSignIns.phoneRow(PhoneLoginState.Starting(TrackerKind.TRAKT)).phase)
        val waiting = TvTrackerSignIns.phoneRow(
            PhoneLoginState.Waiting(TrackerKind.TRAKT, "AB12CD34", "https://tuvora.co/link/tracker?code=AB12CD34&t=trakt", "tuvora.co/link/tracker", 99L),
        )
        assertEquals("waiting", waiting.phase)
        assertEquals("AB12CD34", waiting.code)
        assertNull(waiting.message)
        val failed = TvTrackerSignIns.phoneRow(PhoneLoginState.Failed(TrackerKind.SIMKL, PhoneLoginFailure.EXPIRED))
        assertEquals("failed", failed.phase)
        assertNotNull(failed.message)
    }
}

package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

/** kotlin.test argument order: assertEquals(expected, actual, message). */
class LiveTvBackPolicyTest {
    @Test
    fun `back in fullscreen first asks to exit fullscreen`() {
        assertEquals(LiveTvBackPolicy.Action.ExitFullscreen, LiveTvBackPolicy.onBack(fullscreen = true), "fullscreen")
    }

    @Test
    fun `back when docked leaves the screen`() {
        assertEquals(LiveTvBackPolicy.Action.LeaveScreen, LiveTvBackPolicy.onBack(fullscreen = false), "docked")
    }

    @Test
    fun `a window that stayed wide after the exit request leaves the screen`() {
        assertEquals(LiveTvBackPolicy.Action.LeaveScreen, LiveTvBackPolicy.afterExitSettled(stillFullscreen = true), "iPad landscape ignoring the portrait request")
    }

    @Test
    fun `a window that rotated to portrait stays on the screen`() {
        assertEquals(LiveTvBackPolicy.Action.None, LiveTvBackPolicy.afterExitSettled(stillFullscreen = false), "phone docked after rotating")
    }
}

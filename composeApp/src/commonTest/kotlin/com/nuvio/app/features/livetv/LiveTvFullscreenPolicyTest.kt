package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** kotlin.test argument order: assertEquals(expected, actual, message). */
class LiveTvFullscreenPolicyTest {
    private fun fs(follows: Boolean, large: Boolean, wide: Boolean, manual: Boolean) =
        LiveTvFullscreenPolicy.fullscreen(follows, large, wide, manual)

    @Test
    fun `large screen wide window is not fullscreen until the user asks`() {
        assertFalse(fs(follows = true, large = true, wide = true, manual = false), "iPad landscape starts docked")
    }

    @Test
    fun `large screen wide window after Back is not fullscreen`() {
        assertEquals(LiveTvFullscreenPolicy.BackAction.ExitFullscreen, LiveTvFullscreenPolicy.onBack(fullscreen = true), "first Back exits")
        assertFalse(fs(follows = true, large = true, wide = true, manual = false), "manual flag cleared and the window is still wide")
    }

    @Test
    fun `large screen manual fullscreen stays fullscreen in portrait too`() {
        assertTrue(fs(follows = true, large = true, wide = false, manual = true), "button on a portrait iPad")
    }

    @Test
    fun `second back on a large screen leaves the screen`() {
        assertEquals(LiveTvFullscreenPolicy.BackAction.LeaveScreen, LiveTvFullscreenPolicy.onBack(fullscreen = false), "docked")
    }

    @Test
    fun `phone fullscreen follows the window aspect`() {
        assertTrue(fs(follows = true, large = false, wide = true, manual = false), "phone landscape")
        assertFalse(fs(follows = true, large = false, wide = false, manual = true), "phone portrait ignores the manual flag")
    }

    @Test
    fun `desktop fullscreen is manual regardless of size`() {
        assertFalse(fs(follows = false, large = false, wide = true, manual = false), "wide desktop window docked")
        assertTrue(fs(follows = false, large = true, wide = true, manual = true), "toggled")
    }

    @Test
    fun `large screen threshold is the smallest side`() {
        assertFalse(LiveTvFullscreenPolicy.isLargeScreen(430f), "phone")
        assertFalse(LiveTvFullscreenPolicy.isLargeScreen(599f), "just under")
        assertTrue(LiveTvFullscreenPolicy.isLargeScreen(744f), "iPad portrait width")
    }
}

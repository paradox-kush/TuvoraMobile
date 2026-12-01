package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerChromeVisibilityPolicyTest {
    private fun visible(
        controls: Boolean = false,
        parentalGuide: Boolean = false,
        locked: Boolean = false,
        pip: Boolean = false,
    ) = PlayerChromeVisibilityPolicy.shellVisible(controls, parentalGuide, locked, pip)

    @Test
    fun visibleControlsComposeTheShell() {
        assertTrue(visible(controls = true))
    }

    @Test
    fun nothingToShowHidesTheShell() {
        assertFalse(visible())
    }

    @Test
    fun parentalGuideOutlivesTheControlsAutoHide() {
        assertTrue(visible(parentalGuide = true))
    }

    @Test
    fun lockedControlsHideEverything() {
        assertFalse(visible(controls = true, parentalGuide = true, locked = true))
    }

    @Test
    fun pictureInPictureHidesEverything() {
        assertFalse(visible(controls = true, parentalGuide = true, pip = true))
    }
}

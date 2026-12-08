package com.nuvio.app.features.trailer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Owner report 2026-12-06: the trailer player had no volume or brightness swipes. */
class TrailerGesturePolicyTest {

    @Test
    fun fullscreenTrailerGetsVolumeAndBrightnessSwipes() {
        assertTrue(
            TrailerGesturePolicy.sideGesturesEnabled(fullscreen = true, touchGesturesSetting = true, canControlPlayback = true),
            "a fullscreen trailer swipes volume (right side) and brightness (left side) like the main player",
        )
    }

    @Test
    fun inlineSheetTrailerLeavesVerticalSwipesToTheSheet() {
        // The Android bottom sheet is dragged down to close: a vertical swipe there must not change volume.
        assertFalse(TrailerGesturePolicy.sideGesturesEnabled(fullscreen = false, touchGesturesSetting = true, canControlPlayback = true))
    }

    @Test
    fun theTouchGesturesSettingTurnsThemOffHereToo() {
        assertFalse(TrailerGesturePolicy.sideGesturesEnabled(fullscreen = true, touchGesturesSetting = false, canControlPlayback = true))
    }

    @Test
    fun noSwipesWhileTheTrailerIsLoadingOrFailed() {
        assertFalse(TrailerGesturePolicy.sideGesturesEnabled(fullscreen = true, touchGesturesSetting = true, canControlPlayback = false))
    }
}

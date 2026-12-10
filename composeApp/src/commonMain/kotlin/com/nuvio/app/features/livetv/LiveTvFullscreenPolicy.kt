package com.nuvio.app.features.livetv

/**
 * B184: who decides "fullscreen" on the Live TV player, and what Back does there.
 *
 * On a compact phone fullscreen follows the window aspect: rotating to landscape fills the screen and Back asks the OS
 * to rotate to portrait. A large screen (iPad, Android tablet, foldable unfolded) cannot be relied on to rotate on
 * request (iPadOS windowed multitasking, Android large-screen orientation overrides), so there fullscreen is a manual
 * mode exactly like desktop: the fullscreen button enters it, Back exits it to the docked guide + player, and no
 * orientation request is involved. Previously a landscape iPad was "fullscreen" permanently and Back asked for a
 * rotation the OS ignored, so it looked dead.
 */
internal object LiveTvFullscreenPolicy {

    /** Smallest window side, in dp, from which the screen counts as large. A phone's short side is below this in both orientations. */
    const val LARGE_SCREEN_MIN_SIDE_DP = 600f

    enum class BackAction { ExitFullscreen, LeaveScreen }

    fun isLargeScreen(smallestSideDp: Float): Boolean = smallestSideDp >= LARGE_SCREEN_MIN_SIDE_DP

    /** True when fullscreen is a user toggle rather than a consequence of the window's shape. */
    fun isManual(followsAspect: Boolean, isLargeScreen: Boolean): Boolean = !followsAspect || isLargeScreen

    fun fullscreen(followsAspect: Boolean, isLargeScreen: Boolean, wideWindow: Boolean, manualFullscreen: Boolean): Boolean =
        if (isManual(followsAspect, isLargeScreen)) manualFullscreen else wideWindow

    fun onBack(fullscreen: Boolean): BackAction = if (fullscreen) BackAction.ExitFullscreen else BackAction.LeaveScreen
}

package com.nuvio.app.features.player

/**
 * Whether the player's controls shell (top/bottom scrims, the one-shot parental guide and — when
 * [controlsVisible] — the controls themselves) is composed at all.
 *
 * The parental guide lives inside the shell, so the shell must stay up for as long as it is
 * playing. Otherwise the controls' auto-hide (3.5 s) tears it out of composition mid-animation,
 * its completion callback never fires, and it replays from the top every time the user taps to
 * reveal the controls (B105). Locked controls and picture-in-picture hide everything.
 */
internal object PlayerChromeVisibilityPolicy {
    fun shellVisible(
        controlsVisible: Boolean,
        showParentalGuide: Boolean,
        controlsLocked: Boolean,
        inPictureInPicture: Boolean,
    ): Boolean = (controlsVisible || showParentalGuide) && !controlsLocked && !inPictureInPicture
}

package com.nuvio.app.features.livetv

/**
 * B184: what Back does on the Live TV player when "fullscreen" is whatever shape the window happens to be.
 *
 * On a phone, Back in fullscreen asks the OS to rotate to portrait, which un-widens the window and docks the player.
 * On an iPad, or any window the OS will not rotate (iPadOS windowed multitasking, Android large-screen
 * orientation-request overrides), the request is silently ignored: the window stays wide, `fullscreen` stays true and
 * Back looks dead. So the exit request gets a settle window; if the window is still wide after it, Back leaves the
 * screen instead of doing nothing.
 */
internal object LiveTvBackPolicy {

    /** Long enough for a phone's rotation animation and relayout; short enough that a refused request feels like one tap. */
    const val EXIT_SETTLE_MS = 1000L

    enum class Action { ExitFullscreen, LeaveScreen, None }

    /** The Back press itself. */
    fun onBack(fullscreen: Boolean): Action = if (fullscreen) Action.ExitFullscreen else Action.LeaveScreen

    /** Checked [EXIT_SETTLE_MS] after an exit-fullscreen request that rides on the window rotating. */
    fun afterExitSettled(stillFullscreen: Boolean): Action = if (stillFullscreen) Action.LeaveScreen else Action.None
}

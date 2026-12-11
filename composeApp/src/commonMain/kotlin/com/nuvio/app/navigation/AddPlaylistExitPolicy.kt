package com.nuvio.app.navigation

/** Where the Add playlist flow was opened from (B290, style guide 7.5 / DR-43: Back returns to the opener). */
enum class AddPlaylistOrigin { HUB, SETTINGS }

/**
 * B290: Back, Escape or Menu out of an Add playlist flow opened on the IPTV tab must land on the IPTV tab,
 * not in Settings. Pure so every platform's navigation shares one decision.
 *
 * The flow root is the first screen the opener showed (the form, or the playlist list when that is what was
 * opened). At the root with a HUB origin the exit leaves Settings for the IPTV tab; everywhere else it is one
 * ordinary step back (a second step inside the flow goes back one step first).
 */
object AddPlaylistExitPolicy {
    enum class Exit { RETURN_TO_HUB, POP_ONE }

    fun onExit(origin: AddPlaylistOrigin, atFlowRoot: Boolean): Exit =
        if (origin == AddPlaylistOrigin.HUB && atFlowRoot) Exit.RETURN_TO_HUB else Exit.POP_ONE

    /**
     * Whether a HUB origin is still meaningful while [currentPage] is shown. The origin belongs to the flow it
     * opened: once the person is on any other Settings page (or the flow's pages were popped past its root) it is
     * dropped, so a later visit to the same page from Settings behaves as before.
     */
    fun stillInFlow(rootPage: String?, currentPage: String): Boolean = when (rootPage) {
        null -> false
        "IptvAddPlaylist" -> currentPage == "IptvAddPlaylist" || currentPage == "IptvSetupPreview"
        else -> currentPage == rootPage || currentPage.startsWith("Iptv")
    }
}

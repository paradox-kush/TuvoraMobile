package com.nuvio.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Settings page a cross-tab shortcut wants opened (for example "Add playlist" from the
 * IPTV tab). iOS renders Settings in its own Compose instance — a full-screen cover, because the
 * native tab bar has no Settings slot — so the request cannot ride along in the requesting
 * instance's local state and has to live somewhere both instances can see.
 *
 * B290: a request also records where the flow was opened from ([AddPlaylistOrigin]) and which page is the flow's
 * root. The page name is consumed as soon as Settings opens it; the origin outlives that and is read by the
 * Settings back handling ([exitFor]) until the flow ends ([clearOrigin]).
 */
object SettingsPageRequest {
    private val _pageName = MutableStateFlow<String?>(null)
    val pageName: StateFlow<String?> = _pageName.asStateFlow()

    private var flowOrigin: AddPlaylistOrigin = AddPlaylistOrigin.SETTINGS
    private var flowRootPage: String? = null
    private var flowEntered = false

    fun request(name: String, origin: AddPlaylistOrigin = AddPlaylistOrigin.SETTINGS) {
        flowOrigin = origin
        flowRootPage = if (origin == AddPlaylistOrigin.HUB) name else null
        flowEntered = false
        _pageName.value = name
    }

    fun consume() {
        _pageName.value = null
    }

    /** What leaving [currentPage] by Back/Escape should do (B290). */
    fun exitFor(currentPage: String): AddPlaylistExitPolicy.Exit =
        AddPlaylistExitPolicy.onExit(flowOrigin, atFlowRoot = currentPage == flowRootPage)

    /**
     * Drops the origin once [currentPage] is outside the flow that recorded it. Pages shown BEFORE the flow's own
     * page first appears (Settings mounts on its root, then opens the requested page) are ignored.
     */
    fun onPageShown(currentPage: String) {
        if (flowRootPage == null) return
        if (AddPlaylistExitPolicy.stillInFlow(flowRootPage, currentPage)) flowEntered = true
        else if (flowEntered) clearOrigin()
    }

    fun clearOrigin() {
        flowOrigin = AddPlaylistOrigin.SETTINGS
        flowRootPage = null
        flowEntered = false
    }
}

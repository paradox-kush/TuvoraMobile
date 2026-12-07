package com.nuvio.app.core.contracts

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow

/**
 * UI slot for Ask, the in-app assistant (research/assistant-ux/PATTERN.md §4.1, DR-47, DR-51), on phone and tablet.
 * The shared shell draws the sheet and its entry points through this, without importing the assistant feature.
 * No-op default: with nothing registered there is no "Ask" anywhere (unit tests, previews, a build without it).
 * Compose-only (Apple TV draws its own in SwiftUI; Desktop has its own panel host).
 */
interface AskSurfaceHost {
    /** "Ask" is offered right now: false on a kids profile, on a self-hosted backend, or before a profile is chosen. */
    val available: StateFlow<Boolean>

    /**
     * Ask's entry points are drawn (the bar item, DR-55): [available] and the device's "Assistant" switch is on
     * (PATTERN §7: "Off hides Ask everywhere on this device"). Settings › Integrations › Assistant follows
     * [available] instead, so the switch can always be turned back on.
     */
    val inNavigation: StateFlow<Boolean>

    /** Opens the sheet on the chat (the current one inside 10 minutes, else a new one, PATTERN §2.3). Does nothing while not [inNavigation]. */
    fun open()

    /** Opens the sheet on its settings page (Settings › Integrations › Assistant). Works while hidden, not while unavailable. */
    fun openSettings()

    /** Opens "Connect a TV"; [pairingLink] is a scanned `https://tuvora.co/pair?…` link, or null for the list. */
    fun openConnectTv(pairingLink: String? = null)

    /**
     * The sheet (phone) or the 480 dp end panel (tablet, 768 dp and wider), drawn at the root of the app content
     * above the nav host, filling it. Draws nothing while closed. A poster in an answer calls [onOpenTitle] with the
     * app's own content type and id after the sheet closes, so the shell opens its details page (Ask never navigates
     * itself).
     */
    @Composable
    fun Render(onOpenTitle: (type: String, id: String, name: String) -> Unit, modifier: Modifier)
}

object AskSurfaceAccess {
    private var host: AskSurfaceHost? = null
    fun register(h: AskSurfaceHost) { host = h }
    fun current(): AskSurfaceHost? = host
    fun resetForTest() { host = null }
}

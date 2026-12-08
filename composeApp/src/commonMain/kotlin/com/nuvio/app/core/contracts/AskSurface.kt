package com.nuvio.app.core.contracts

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NavSurface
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

    /** ChatGPT is connected on this device (read by Search's row for its sub-line). False until the stored session is read. */
    val connected: StateFlow<Boolean>

    /** What this profile has been told about Ask (DR-56 §4). Search reads it for the example chips. */
    val education: StateFlow<AskEducationState>

    /**
     * Opens the sheet on the chat (the current one inside 10 minutes, else a new one, PATTERN §2.3). Does nothing
     * while not [inNavigation]. [draft] goes in the composer and is NEVER sent (DR-56: a request spends the viewer's
     * ChatGPT plan, so it needs their Send); it survives connecting ChatGPT and the Tuvora sign-in gate, and is
     * dropped if connecting is cancelled. [entry] and [queryKind] are telemetry enumerations, never text.
     */
    fun open(draft: String? = null, entry: AskEntry = AskEntry.Other, queryKind: QueryKind = QueryKind.None)

    /** Applies one education event (a Search visit ended, the examples were closed). Ask opening applies its own. */
    fun educationEvent(event: AskEducationEvent)

    /** Sends one `ask_education` telemetry event (enumerations only). [visit]: 1 to 3, examples only. */
    fun reportEducation(surface: EducationSurface, action: EducationAction, visit: Int? = null)

    /**
     * The shell tells Ask where the bar tip may show (DR-56 E1): [surface] is the bar being drawn and [onHomeRoot]
     * whether Home's root is in front with nothing scrolled. Asks `AskEducationPolicy` once per change: the first time
     * it says yes the tip goes live (and is marked shown, once ever). A live tip ends here when [onHomeRoot] turns false.
     */
    fun barTipContext(surface: NavSurface, onHomeRoot: Boolean)

    /** The tip over the bar is on screen (Compose bars draw it through [BarTip]; the iOS 26 bar's SwiftUI overlay reads this). */
    val barTipLive: StateFlow<Boolean>

    /** The person ended the tip: its close button, or a tap on it ([opened]: the tap that opens Search). */
    fun dismissBarTip(opened: Boolean)

    /** Opens the sheet on its settings page (Settings › Integrations › Assistant). Works while hidden, not while unavailable. */
    fun openSettings()

    /** Opens "Connect a TV"; [pairingLink] is a scanned `https://tuvora.co/pair?…` link, or null for the list. */
    fun openConnectTv(pairingLink: String? = null)

    /**
     * The sheet (phone) or the 480 dp end panel (tablet, 768 dp and wider), drawn at the root of the app content
     * above the nav host, filling it. Draws nothing while closed. A poster in an answer calls [onOpenTitle] with the
     * app's own content type and id after the sheet closes, so the shell opens its details page (Ask never navigates
     * itself). "Sign in to Tuvora" (the F17 gate, or the mid-chat card) closes the sheet and calls [onOpenSignIn];
     * the shell opens Settings › Account.
     */
    @Composable
    fun Render(
        onOpenTitle: (type: String, id: String, name: String) -> Unit,
        onOpenSignIn: () -> Unit,
        modifier: Modifier,
    )

    /** The tip over the Compose bars (E1). Draws nothing unless [barTipLive]. [onOpenSearch]: the tap on it. */
    @Composable
    fun BarTip(onOpenSearch: () -> Unit, modifier: Modifier)
}

object AskSurfaceAccess {
    private var host: AskSurfaceHost? = null
    fun register(h: AskSurfaceHost) { host = h }
    fun current(): AskSurfaceHost? = host
    fun resetForTest() { host = null }
}

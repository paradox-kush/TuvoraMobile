package com.nuvio.app.core.contracts

import com.nuvio.app.core.ui.NavSurface

/**
 * What a person has already been told about Ask on this device, per profile (DR-56 §4). Counters only go up. Local,
 * never synced: a new device may show the tip once more, which is cheaper than a schema change.
 */
data class AskEducationState(
    /** The bar tip (E1) has been shown. Once, ever. */
    val tipShown: Boolean = false,
    /** Visits to Search that ended with the example chips (E2) on screen. 0 to [AskEducationPolicy.EXAMPLE_VISITS]. */
    val examplesVisits: Int = 0,
    /** The person pressed the row's close button. */
    val examplesDismissed: Boolean = false,
    /** Ask has been opened on this profile by any entry. */
    val askOpenedEver: Boolean = false,
)

sealed interface AskEducationEvent {
    data object TipShown : AskEducationEvent
    data object SearchVisitEnded : AskEducationEvent
    data object ExamplesDismissed : AskEducationEvent
    data object AskOpened : AskEducationEvent
}

/**
 * Decides who is told about Ask and when: the tip over the phone bar (E1) and the example chips in the Search row (E2).
 * Pure. Neither ever fades on a timer; each stops on a person's action (a tap, the close button, a tab change) or
 * on use of Ask itself. Lives in `core/contracts` because the shell and Search (both non-fork files) must read it and
 * may not name the assistant feature.
 */
object AskEducationPolicy {
    const val EXAMPLE_VISITS = 3

    /**
     * The tip over the bar, pointing at Search: phones only (a tablet has Ask in its pill), Ask offered, on the Home
     * root, never shown before, and Ask never opened on this profile.
     */
    fun showTip(state: AskEducationState, askInNavigation: Boolean, surface: NavSurface, onHomeRoot: Boolean): Boolean =
        askInNavigation && surface != NavSurface.TabletPill && onHomeRoot && !state.tipShown && !state.askOpenedEver

    /** The row opened up with example chips: phones and tablets, Ask offered, for the first three visits to Search. */
    fun showExamples(state: AskEducationState, askInNavigation: Boolean): Boolean =
        askInNavigation && !state.askOpenedEver && !state.examplesDismissed && state.examplesVisits < EXAMPLE_VISITS

    fun reduce(state: AskEducationState, event: AskEducationEvent): AskEducationState = when (event) {
        AskEducationEvent.TipShown -> state.copy(tipShown = true)
        AskEducationEvent.SearchVisitEnded -> state.copy(examplesVisits = (state.examplesVisits + 1).coerceAtMost(EXAMPLE_VISITS))
        AskEducationEvent.ExamplesDismissed -> state.copy(examplesDismissed = true)
        AskEducationEvent.AskOpened -> state.copy(askOpenedEver = true)
    }
}

/** `ask_education.surface` (DR-56 §5). */
enum class EducationSurface(val key: String) { BarTip("bar_tip"), SearchExamples("search_examples") }

/** `ask_education.action` (DR-56 §5). `shown` is sent once per showing. */
enum class EducationAction(val key: String) {
    Shown("shown"),
    Opened("opened"),
    Dismissed("dismissed"),
    EndedTabChange("ended_tab_change"),
    EndedVisits("ended_visits"),
    EndedAskUsed("ended_ask_used"),
}

/**
 * The telemetry payloads of DR-56 §5: enumerations and counts only. NEVER the query, an example's text or a title:
 * there is no parameter that could carry one. Pure, so a test pins the keys.
 */
object AskTelemetry {
    const val ENTRY_EVENT = "assistant_entry"
    const val EDUCATION_EVENT = "ask_education"

    /** [education]: which education surface was on screen in this session before the entry: `none`, `tip` or `examples`. */
    fun entry(entry: AskEntry, queryKind: QueryKind, education: String, platform: String): Map<String, Any> = mapOf(
        "entry" to entry.key,
        "query_kind" to queryKind.key,
        "education" to education,
        "platform" to platform,
    )

    /** [visit]: 1 to 3, examples only. */
    fun education(surface: EducationSurface, action: EducationAction, visit: Int?, platform: String): Map<String, Any> =
        buildMap {
            put("platform", platform)
            put("surface", surface.key)
            put("action", action.key)
            if (visit != null && surface == EducationSurface.SearchExamples) put("visit", visit.coerceIn(1, AskEducationPolicy.EXAMPLE_VISITS))
        }
}

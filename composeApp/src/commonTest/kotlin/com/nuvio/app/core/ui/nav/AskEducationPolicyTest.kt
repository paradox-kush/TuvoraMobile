package com.nuvio.app.core.ui.nav

import com.nuvio.app.core.contracts.AskEducationEvent
import com.nuvio.app.core.contracts.AskEducationPolicy
import com.nuvio.app.core.contracts.AskEducationState
import com.nuvio.app.core.contracts.AskEntry
import com.nuvio.app.core.contracts.AskTelemetry
import com.nuvio.app.core.contracts.EducationAction
import com.nuvio.app.core.contracts.EducationSurface
import com.nuvio.app.core.contracts.QueryKind
import com.nuvio.app.core.ui.NavSurface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DR-56 §4 and §5: who is told about Ask and when, and the enumerations that measure it. */
class AskEducationPolicyTest {
    private val fresh = AskEducationState()
    private val flags = listOf(true, false)
    private val states = listOf(
        fresh,
        fresh.copy(tipShown = true),
        fresh.copy(examplesVisits = 1),
        fresh.copy(examplesVisits = 3),
        fresh.copy(examplesDismissed = true),
        fresh.copy(askOpenedEver = true),
        AskEducationState(true, 3, true, true),
    )
    private val events = listOf(
        AskEducationEvent.TipShown, AskEducationEvent.SearchVisitEnded, AskEducationEvent.ExamplesDismissed, AskEducationEvent.AskOpened,
    )

    @Test
    fun `the tip shows only when offered on a phone bar at Home root and never shown or used`() {
        for (surface in listOf(NavSurface.PhoneNativeBar, NavSurface.PhoneComposeBar)) {
            assertTrue(AskEducationPolicy.showTip(fresh, true, surface, true), "$surface")
            assertFalse(AskEducationPolicy.showTip(fresh, false, surface, true), "$surface not offered")
            assertFalse(AskEducationPolicy.showTip(fresh, true, surface, false), "$surface not on Home root")
            assertFalse(AskEducationPolicy.showTip(fresh.copy(tipShown = true), true, surface, true), "$surface already shown")
            assertFalse(AskEducationPolicy.showTip(fresh.copy(askOpenedEver = true), true, surface, true), "$surface Ask used")
        }
    }

    @Test
    fun `the tip never shows on the tablet pill`() {
        for (state in states) for (offered in flags) for (home in flags) {
            assertFalse(AskEducationPolicy.showTip(state, offered, NavSurface.TabletPill, home), "$state offered=$offered home=$home")
        }
    }

    @Test
    fun `the tip is never shown twice`() {
        val shown = AskEducationPolicy.reduce(fresh, AskEducationEvent.TipShown)
        for (surface in NavSurface.entries) for (offered in flags) for (home in flags) {
            assertFalse(AskEducationPolicy.showTip(shown, offered, surface, home), "$surface offered=$offered home=$home")
        }
    }

    @Test
    fun `Ask opening ends the tip`() {
        val used = AskEducationPolicy.reduce(fresh, AskEducationEvent.AskOpened)
        assertFalse(AskEducationPolicy.showTip(used, true, NavSurface.PhoneNativeBar, true))
    }

    @Test
    fun `the examples show for the first three visits`() {
        var state = fresh
        repeat(AskEducationPolicy.EXAMPLE_VISITS) { visit ->
            assertTrue(AskEducationPolicy.showExamples(state, true), "visit ${visit + 1}")
            state = AskEducationPolicy.reduce(state, AskEducationEvent.SearchVisitEnded)
        }
        assertFalse(AskEducationPolicy.showExamples(state, true), "after the third visit ends")
    }

    @Test
    fun `the examples stop after the close button and after Ask is opened`() {
        assertFalse(AskEducationPolicy.showExamples(AskEducationPolicy.reduce(fresh, AskEducationEvent.ExamplesDismissed), true))
        assertFalse(AskEducationPolicy.showExamples(AskEducationPolicy.reduce(fresh, AskEducationEvent.AskOpened), true))
    }

    @Test
    fun `the examples show on tablets too but never when Ask is not offered`() {
        assertTrue(AskEducationPolicy.showExamples(fresh, true))
        assertFalse(AskEducationPolicy.showExamples(fresh, false))
    }

    @Test
    fun `not offered shows nothing at all`() {
        for (state in states) {
            assertFalse(AskEducationPolicy.showExamples(state, false), "$state")
            for (surface in NavSurface.entries) for (home in flags) assertFalse(AskEducationPolicy.showTip(state, false, surface, home), "$state $surface")
        }
    }

    @Test
    fun `counters never decrease and flags never clear`() {
        for (state in states) for (event in events) {
            val next = AskEducationPolicy.reduce(state, event)
            assertTrue(next.examplesVisits >= state.examplesVisits, "$state $event visits")
            assertTrue(next.examplesVisits <= AskEducationPolicy.EXAMPLE_VISITS, "$state $event capped")
            assertTrue(!state.tipShown || next.tipShown, "$state $event tip")
            assertTrue(!state.examplesDismissed || next.examplesDismissed, "$state $event dismissed")
            assertTrue(!state.askOpenedEver || next.askOpenedEver, "$state $event opened")
        }
    }

    // ------------------------------------------------------------------ telemetry (§5): enumerations only

    @Test
    fun `assistant_entry carries only enumerations`() {
        val props = AskTelemetry.entry(AskEntry.SearchRowQuery, QueryKind.QuestionLike, "examples", "ios")
        assertEquals(setOf("entry", "query_kind", "education", "platform"), props.keys)
        assertEquals("search_row_query", props["entry"])
        assertEquals("question_like", props["query_kind"])
        assertEquals("examples", props["education"])
    }

    @Test
    fun `the entry values are the approved ones`() {
        assertEquals(
            listOf("nav", "search_row_idle", "search_row_query", "search_example", "other"),
            AskEntry.entries.map { it.key },
        )
        assertEquals(listOf("none", "title_like", "question_like"), QueryKind.entries.map { it.key })
    }

    @Test
    fun `ask_education has the approved surfaces and actions and a visit only for examples`() {
        assertEquals(listOf("bar_tip", "search_examples"), EducationSurface.entries.map { it.key })
        assertEquals(
            listOf("shown", "opened", "dismissed", "ended_tab_change", "ended_visits", "ended_ask_used"),
            EducationAction.entries.map { it.key },
        )
        val examples = AskTelemetry.education(EducationSurface.SearchExamples, EducationAction.Shown, 2, "android")
        assertEquals(mapOf("platform" to "android", "surface" to "search_examples", "action" to "shown", "visit" to 2), examples)
        val tip = AskTelemetry.education(EducationSurface.BarTip, EducationAction.Shown, 2, "android")
        assertFalse("visit" in tip, "the tip has no visit")
        assertEquals(3, AskTelemetry.education(EducationSurface.SearchExamples, EducationAction.Shown, 9, "ios")["visit"], "visit is 1 to 3")
    }
}

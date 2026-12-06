package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.ProgrammeSheetActions.Action
import kotlin.test.Test
import kotlin.test.assertEquals

class ProgrammeSheetActionsTest {
    private val now = 1_000_000L

    @Test
    fun `a future programme offers Record and Remind`() {
        assertEquals(listOf(Action.RECORD, Action.REMIND), ProgrammeSheetActions.actions(now + 60_000, now, canRecord = true))
    }

    @Test
    fun `a programme airing now has no Remind`() {
        assertEquals(listOf(Action.RECORD), ProgrammeSheetActions.actions(now - 60_000, now, canRecord = true))
    }

    @Test
    fun `a past programme has no Remind`() {
        assertEquals(emptyList(), ProgrammeSheetActions.actions(now - 3_600_000, now, canRecord = false))
    }

    @Test
    fun `a future programme with no recordings still offers Remind`() {
        assertEquals(listOf(Action.REMIND), ProgrammeSheetActions.actions(now + 60_000, now, canRecord = false))
    }

    @Test
    fun `a future programme with a Record button has Remind beside it`() {
        assertEquals(ProgrammeSheetActions.RemindPlacement.BESIDE_RECORD, ProgrammeSheetActions.remindPlacement(now + 60_000, now, recordButtonShown = true))
    }

    @Test
    fun `a future programme with no Record button still gets Remind on its own`() {
        // Scheduled, already saved, unavailable, preparing or failed: the record offer is not Record.
        assertEquals(ProgrammeSheetActions.RemindPlacement.STANDALONE, ProgrammeSheetActions.remindPlacement(now + 60_000, now, recordButtonShown = false))
    }

    @Test
    fun `a started programme gets no Remind whatever the record offer`() {
        assertEquals(ProgrammeSheetActions.RemindPlacement.NONE, ProgrammeSheetActions.remindPlacement(now - 1, now, recordButtonShown = true))
        assertEquals(ProgrammeSheetActions.RemindPlacement.NONE, ProgrammeSheetActions.remindPlacement(now - 1, now, recordButtonShown = false))
    }
}

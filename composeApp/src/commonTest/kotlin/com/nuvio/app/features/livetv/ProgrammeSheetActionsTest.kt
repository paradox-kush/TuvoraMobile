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
}

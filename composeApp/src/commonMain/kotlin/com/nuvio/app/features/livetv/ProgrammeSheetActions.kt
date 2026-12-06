package com.nuvio.app.features.livetv

import com.nuvio.app.features.notifications.ProgrammeReminderPolicy

/**
 * What the programme sheet offers beside the play buttons (DR-42): Remind me sits next to Record, and only for a
 * programme that has not started (the same rule the guide search uses). Pure, so it tests without Compose.
 */
internal object ProgrammeSheetActions {
    enum class Action { RECORD, REMIND }

    /** [canRecord]: the sheet has a recordings section that currently offers Record. */
    fun actions(startMs: Long, nowMs: Long, canRecord: Boolean): List<Action> = buildList {
        if (canRecord) add(Action.RECORD)
        if (ProgrammeReminderPolicy.canRemind(startMs, nowMs)) add(Action.REMIND)
    }
}

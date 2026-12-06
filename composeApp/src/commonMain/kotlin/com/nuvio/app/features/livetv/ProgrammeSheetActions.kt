package com.nuvio.app.features.livetv

import com.nuvio.app.features.notifications.ProgrammeReminderPolicy

/**
 * What the programme sheet offers beside the play buttons (DR-42): Remind me for any programme that has not started
 * (the same rule the guide search uses), whatever the record offer is. Pure, so it tests without Compose.
 */
internal object ProgrammeSheetActions {
    enum class Action { RECORD, REMIND }

    /** [canRecord]: the sheet has a recordings section that currently offers Record. */
    fun actions(startMs: Long, nowMs: Long, canRecord: Boolean): List<Action> = buildList {
        if (canRecord) add(Action.RECORD)
        if (ProgrammeReminderPolicy.canRemind(startMs, nowMs)) add(Action.REMIND)
    }

    enum class RemindPlacement { NONE, BESIDE_RECORD, STANDALONE }

    /**
     * Where Remind me goes: beside the Record button when the sheet shows one, on its own for every other state of a
     * future programme (already scheduled, already saved, unavailable, still preparing, failed), nowhere once it started.
     */
    fun remindPlacement(startMs: Long, nowMs: Long, recordButtonShown: Boolean): RemindPlacement = when {
        Action.REMIND !in actions(startMs, nowMs, canRecord = false) -> RemindPlacement.NONE
        recordButtonShown -> RemindPlacement.BESIDE_RECORD
        else -> RemindPlacement.STANDALONE
    }
}

package com.nuvio.app.features.notifications

import kotlinx.serialization.Serializable

/**
 * One "Remind me" a viewer set on a guide airing (F5 "Shows in the guide"). Device-local and per profile, never synced:
 * a reminder is a moment on THIS screen, and the same reminder firing on the phone, the TV and the laptop at once is
 * noise, not parity. (Alert preferences sync; the bells and reminders they govern are per device.)
 */
@Serializable
data class ProgrammeReminder(
    val channelContentId: String,
    val channelName: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
) {
    val id: String get() = ProgrammeReminderPolicy.idOf(channelContentId, startMs)
}

/** An OS notification to schedule for [reminder]: at [fireAtMs], [silent] inside quiet hours. */
data class PlannedProgrammeReminder(val reminder: ProgrammeReminder, val fireAtMs: Long, val silent: Boolean)

/**
 * When and what a programme reminder fires. Pure: the caller supplies the clock, the viewer's alert choices and a
 * minute-of-day reader for their zone. Same rules on every platform; TV mirrors it (`ProgrammeReminderPolicy`, JUnit).
 *
 * Rules:
 *  1. **Only the future.** A reminder can be set only for an airing that has not started. It is kept until
 *     [GRACE_AFTER_START_MS] after the start (the in-app card still offers Watch for a moment), then dropped.
 *  2. **Fire [LEAD_MS] before the start.** Set closer than that, it fires at the start; set inside the last
 *     [MIN_LEAD_MS] before the start, the OS gets nothing (the viewer is looking at the guide right now).
 *  3. **"Pause everything" wins.** No OS reminder at all while it is on. Every other alert rule (one a day, the weekly
 *     cap, nothing on a day the app was opened, the learned time) is for alerts Tuvora decides to send; a reminder is
 *     one the viewer asked for, at a time the broadcast sets, so those rules do not delay or drop it.
 *  4. **Quiet hours make it silent, never late.** Moving a reminder to the end of quiet hours would deliver it after
 *     the show; inside quiet hours it is delivered without sound or vibration instead.
 *  5. **"Keep show names private"** words it without the title.
 *  6. **A bounded schedule.** Only the soonest [MAX_SCHEDULED] are handed to the OS (iOS allows 64 pending local
 *     notifications per app, shared with episode alerts); the rest are scheduled as earlier ones pass, at the next
 *     reschedule (app start or any reminder change). At most [MAX_STORED] are kept.
 *
 * The in-app card (TV, Apple TV, Desktop, and phones while open) uses [due] and [nextDueAtMs]: it shows from the
 * lead time until the grace after the start, and the host sleeps until the next one instead of polling.
 */
object ProgrammeReminderPolicy {
    const val LEAD_MS = 5 * 60_000L
    const val MIN_LEAD_MS = 30_000L
    const val GRACE_AFTER_START_MS = 2 * 60_000L
    const val MAX_SCHEDULED = 20
    const val MAX_STORED = 200

    fun idOf(channelContentId: String, startMs: Long): String = "$channelContentId@$startMs"

    fun canRemind(startMs: Long, nowMs: Long): Boolean = startMs > nowMs

    /** Drops reminders past their grace, keeps the soonest [MAX_STORED], ordered by start. */
    fun prune(reminders: List<ProgrammeReminder>, nowMs: Long): List<ProgrammeReminder> =
        reminders
            .filter { it.startMs + GRACE_AFTER_START_MS > nowMs }
            .distinctBy { it.id }
            .sortedBy { it.startMs }
            .take(MAX_STORED)

    /** Adds [reminder] (when it is still in the future) or removes it when already set. */
    fun toggle(reminders: List<ProgrammeReminder>, reminder: ProgrammeReminder, nowMs: Long): List<ProgrammeReminder> {
        val exists = reminders.any { it.id == reminder.id }
        val next = when {
            exists -> reminders.filterNot { it.id == reminder.id }
            canRemind(reminder.startMs, nowMs) -> reminders + reminder
            else -> reminders
        }
        return prune(next, nowMs)
    }

    /** The OS moment for one reminder, or null when there is no sensible one left. */
    fun fireAtMs(startMs: Long, nowMs: Long): Long? {
        val earliest = nowMs + MIN_LEAD_MS
        val lead = startMs - LEAD_MS
        return when {
            lead >= earliest -> lead
            startMs >= earliest -> startMs
            else -> null
        }
    }

    fun plan(
        reminders: List<ProgrammeReminder>,
        nowMs: Long,
        allPaused: Boolean,
        quietHours: QuietHours,
        minuteOfDayAt: (Long) -> Int,
    ): List<PlannedProgrammeReminder> {
        if (allPaused) return emptyList()
        return prune(reminders, nowMs)
            .mapNotNull { r ->
                fireAtMs(r.startMs, nowMs)?.let { at ->
                    PlannedProgrammeReminder(r, at, silent = quietHours.contains(minuteOfDayAt(at)))
                }
            }
            .sortedBy { it.fireAtMs }
            .take(MAX_SCHEDULED)
    }

    /** Reminders whose in-app card is showing at [nowMs], soonest first, minus the ones the viewer closed. */
    fun due(reminders: List<ProgrammeReminder>, nowMs: Long, dismissedIds: Set<String> = emptySet()): List<ProgrammeReminder> =
        reminders
            .filter { nowMs >= it.startMs - LEAD_MS && nowMs < it.startMs + GRACE_AFTER_START_MS && it.id !in dismissedIds }
            .sortedBy { it.startMs }

    /**
     * When the in-app host next has something to change: the next card to appear or the current one to leave.
     * Null when nothing is pending — the host waits for the reminder list to change instead of ticking.
     */
    fun nextDueAtMs(reminders: List<ProgrammeReminder>, nowMs: Long): Long? =
        reminders.flatMap { listOf(it.startMs - LEAD_MS, it.startMs + GRACE_AFTER_START_MS) }
            .filter { it > nowMs }
            .minOrNull()

    /** Whether the airing is still to come (Starting in N min) or has begun (Starting now). */
    fun hasStarted(reminder: ProgrammeReminder, nowMs: Long): Boolean = nowMs >= reminder.startMs

    /** Whole minutes until the start, at least 1 (for "Starts in 3 min"). */
    fun minutesUntil(reminder: ProgrammeReminder, nowMs: Long): Int =
        (((reminder.startMs - nowMs) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
}

@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.notifications

import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/** A live channel watched on day one, as the device recorded it. */
internal data class DayOneChannel(
    val channelContentId: String,
    val channelName: String,
    /** Total time it played on day one, all sessions together. */
    val watchedMs: Long,
)

/** One programme from the local guide, on a channel the viewer watched on day one. */
internal data class GuideAiring(
    val channelContentId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
)

internal data class DayTwoInput(
    val now: Instant,
    val zone: TimeZone,
    /** When this install was first launched. Null means it is not a new install: nothing is ever planned. */
    val firstLaunchAt: Instant?,
    /** The switch in Notifications settings. */
    val enabled: Boolean,
    val allPaused: Boolean,
    val permissionGranted: Boolean,
    /** True once the day-2 notification went out (or its moment passed): it is sent at most once per install. */
    val alreadySent: Boolean,
    /** Live channels watched on the day of the first launch, in any order. */
    val dayOneChannels: List<DayOneChannel>,
    /** Minute after local midnight at which viewing started on day one. Null: nothing was watched. */
    val dayOneStartMinute: Int?,
    /** Guide programmes for the day-one channels; anything outside day two is ignored. */
    val airings: List<GuideAiring>,
    val quietHours: QuietHours,
    /** Local dates the app was opened on. */
    val openedDates: Set<LocalDate>,
    /** Local dates another alert was sent on, or is planned for. Never two notifications on one day. */
    val otherAlertDates: Set<LocalDate>,
)

/** The one notification to schedule: [airing] on [channel], delivered at [fireAt]. */
internal data class PlannedDayTwo(
    val fireAt: Instant,
    val fireDate: LocalDate,
    val channel: DayOneChannel,
    val airing: GuideAiring,
)

/**
 * The day-2 "what's on your channels" notification for a new phone install (DR-57). Pure: the caller supplies the
 * clock, what was watched on day one, the guide for day two and the viewer's choices, and gets back at most one
 * notification to schedule.
 *
 * Why it exists: most new phones that play something never open Tuvora on a second day, and those that do stay about
 * as well as TVs. So the only job is one honest reason to come back on day two.
 *
 * Rules:
 * 1. **New installs only, once.** Needs the first-launch moment; once sent (or its day has passed) never again.
 * 2. **Off means off.** The settings switch, "Pause everything" and a missing OS permission each plan nothing.
 * 3. **Real or nothing.** It names a guide programme with a title, on a channel watched for at least
 *    [MIN_WATCHED_MS] on day one. No such programme: nothing is sent. There is no generic "come back" text.
 * 4. **Day two, around the time they watched.** Only programmes starting on the day after the first launch, from
 *    [WINDOW_BEFORE_MIN] minutes before to [WINDOW_AFTER_MIN] minutes after the minute viewing started on day one.
 * 5. **Fires [LEAD_MS] before the programme starts** (or at once if that moment is already near), and never later
 *    than its start: a heads-up after the start is not a heads-up.
 * 6. **Quiet hours skip, never delay.** A programme whose heads-up would land in quiet hours is passed over; moving
 *    it would arrive after the show.
 * 7. **Never on a day the app was opened**, and never on a day another alert goes out (that one already brings the
 *    viewer back).
 * 8. **Choice:** the most-watched channel that has a fitting programme, then the programme starting closest to the
 *    day-one minute; ties go to the earlier start.
 */
internal object DayTwoNudgePolicy {
    const val LEAD_MS: Long = 15 * 60 * 1000L
    const val MIN_WATCHED_MS: Long = 60 * 1000L
    const val WINDOW_BEFORE_MIN: Int = 60
    const val WINDOW_AFTER_MIN: Int = 180

    fun plan(input: DayTwoInput): PlannedDayTwo? {
        val firstLaunchAt = input.firstLaunchAt ?: return null
        if (input.alreadySent || !input.enabled || input.allPaused || !input.permissionGranted) return null
        val startMinute = input.dayOneStartMinute ?: return null

        val dayTwo = firstLaunchAt.toLocalDateTime(input.zone).date.plus(DatePeriod(days = 1))
        if (dayTwo in input.openedDates || dayTwo in input.otherAlertDates) return null

        val channels = input.dayOneChannels
            .filter { it.watchedMs >= MIN_WATCHED_MS && it.channelContentId.isNotBlank() }
            .groupBy { it.channelContentId }
            .map { (_, same) -> same.first().copy(watchedMs = same.sumOf { it.watchedMs }) }
            .sortedByDescending { it.watchedMs }
        if (channels.isEmpty()) return null

        val nowMs = input.now.toEpochMilliseconds()
        val earliestMs = nowMs + GateDefaults.MinLeadSeconds * 1000

        for (channel in channels) {
            val best = input.airings
                .asSequence()
                .filter { it.channelContentId == channel.channelContentId && it.title.isNotBlank() }
                .mapNotNull { airing -> fitting(airing, dayTwo, startMinute, earliestMs, input) }
                .sortedWith(compareBy<Fit> { it.distanceMin }.thenBy { it.airing.startMs })
                .firstOrNull()
                ?: continue
            return PlannedDayTwo(
                fireAt = Instant.fromEpochMilliseconds(best.fireMs),
                fireDate = dayTwo,
                channel = channel,
                airing = best.airing,
            )
        }
        return null
    }

    private data class Fit(val airing: GuideAiring, val fireMs: Long, val distanceMin: Int)

    private fun fitting(
        airing: GuideAiring,
        dayTwo: LocalDate,
        startMinute: Int,
        earliestMs: Long,
        input: DayTwoInput,
    ): Fit? {
        if (airing.endMs <= airing.startMs) return null
        val start = Instant.fromEpochMilliseconds(airing.startMs).toLocalDateTime(input.zone)
        if (start.date != dayTwo) return null
        val airingMinute = start.hour * 60 + start.minute
        val delta = airingMinute - startMinute
        if (delta < -WINDOW_BEFORE_MIN || delta > WINDOW_AFTER_MIN) return null

        val fireMs = maxOf(airing.startMs - LEAD_MS, earliestMs)
        if (fireMs > airing.startMs) return null
        val fire = Instant.fromEpochMilliseconds(fireMs).toLocalDateTime(input.zone)
        if (fire.date != dayTwo) return null
        if (input.quietHours.contains(fire.hour * 60 + fire.minute)) return null
        return Fit(airing, fireMs, kotlin.math.abs(delta))
    }

    /** True once day two is over (in the viewer's zone): the caller marks the nudge done so it never fires late. */
    fun isExpired(now: Instant, zone: TimeZone, firstLaunchAt: Instant?): Boolean {
        val launched = firstLaunchAt ?: return true
        val dayTwo = launched.toLocalDateTime(zone).date.plus(DatePeriod(days = 1))
        return now.toLocalDateTime(zone).date > dayTwo
    }
}

/**
 * Whether to show the "heads-up tomorrow" card when the viewer leaves the player (DR-57 b). Pure.
 *
 * Asked once per install, only on a new install's first two days, only after a live channel actually played for
 * [DayTwoNudgePolicy.MIN_WATCHED_MS], and only when a "Yes" could do something: not when the OS permission is
 * already granted (the feature is simply on), not when the OS will no longer show the permission dialog, and not
 * while "Pause everything" is on or the switch was turned off.
 */
internal object DayTwoPromptPolicy {
    fun shouldAsk(
        isNewInstall: Boolean,
        firstLaunchDate: LocalDate?,
        today: LocalDate,
        liveWatchedMs: Long,
        alreadyAsked: Boolean,
        permissionGranted: Boolean,
        permissionCanBeRequested: Boolean,
        switchOn: Boolean,
        allPaused: Boolean,
    ): Boolean {
        if (!isNewInstall || alreadyAsked || permissionGranted || !permissionCanBeRequested) return false
        if (!switchOn || allPaused) return false
        val launched = firstLaunchDate ?: return false
        if (today > launched.plus(DatePeriod(days = 1))) return false
        return liveWatchedMs >= DayTwoNudgePolicy.MIN_WATCHED_MS
    }
}

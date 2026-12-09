@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.notifications

import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/** A channel watched on day one, as stored. */
@Serializable
internal data class StoredDayOneChannel(
    val id: String,
    val name: String,
    val watchedMs: Long,
)

/**
 * Everything the day-2 notification (DR-57) keeps on this device. Per install, never synced: it is about this
 * phone's first day. Holds channel ids and names only while the install is new; [DayOneViewingLog.finished] empties
 * it once the day-2 moment is over.
 */
@Serializable
internal data class DayTwoState(
    /** When this install was first launched; 0 for an install that already had user data (never eligible). */
    val firstLaunchAtMs: Long = 0L,
    val channels: List<StoredDayOneChannel> = emptyList(),
    /** Minute after local midnight at which live viewing first started on day one. */
    val startMinute: Int? = null,
    /** The channel playing right now, and since when, so a zap or a stop can count its time. */
    val openId: String? = null,
    val openName: String? = null,
    val openSinceMs: Long = 0L,
    /** The "heads-up tomorrow" card was shown (whatever the answer): it is never shown again. */
    val asked: Boolean = false,
    /** The switch in Settings › Notifications. */
    val enabled: Boolean = true,
    /** Day two is over (sent, skipped or expired): nothing is ever planned again. */
    val done: Boolean = false,
    /** The open on day two was reported (once). */
    val returnReported: Boolean = false,
) {
    val isNewInstall: Boolean get() = firstLaunchAtMs > 0L

    val liveWatchedMs: Long get() = channels.sumOf { it.watchedMs }

    fun dayOneChannels(): List<DayOneChannel> = channels.map { DayOneChannel(it.id, it.name, it.watchedMs) }
}

/**
 * Counts live viewing on day one. Pure: the caller passes the clock and zone. Only time on the day of the first
 * launch counts (a session that runs past midnight stops counting at midnight); nothing is recorded for an install
 * that is not new or once day one is over.
 */
internal object DayOneViewingLog {
    /**
     * The channel whose time counts right now: one is open in a player AND its picture is moving. Opening, resolving,
     * a stall or "Reconnecting" is not watching (device pass 12-09: a dead channel earned the day-2 card).
     */
    fun countedChannel(onScreen: Set<String>, picturePlaying: Boolean): String? =
        if (picturePlaying) onScreen.minOrNull() else null

    /** Records the first launch of an install. [existingInstall] (user data already on disk) makes it never eligible. */
    fun begin(state: DayTwoState?, nowMs: Long, existingInstall: Boolean): DayTwoState = when {
        state != null -> state
        existingInstall -> DayTwoState(firstLaunchAtMs = 0L, done = true)
        else -> DayTwoState(firstLaunchAtMs = nowMs)
    }

    /** A live channel started playing (a tune or a zap): the previous one stops counting, this one starts. */
    fun started(state: DayTwoState, id: String, name: String, nowMs: Long, zone: TimeZone): DayTwoState {
        if (!recording(state, nowMs, zone) || id.isBlank()) return stopped(state, nowMs, zone)
        val closed = stopped(state, nowMs, zone)
        val minute = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).let { it.hour * 60 + it.minute }
        return closed.copy(
            openId = id,
            openName = name,
            openSinceMs = nowMs,
            startMinute = closed.startMinute ?: minute,
        )
    }

    /** Live playback stopped: the open channel's time (up to the end of day one) is added to its total. */
    fun stopped(state: DayTwoState, nowMs: Long, zone: TimeZone): DayTwoState {
        val id = state.openId ?: return state
        val cleared = state.copy(openId = null, openName = null, openSinceMs = 0L)
        val dayOneEnd = dayOneEndMs(state, zone) ?: return cleared
        val until = minOf(nowMs, dayOneEnd)
        val spent = until - state.openSinceMs
        if (spent <= 0L) return cleared
        val name = state.openName.orEmpty()
        val existing = cleared.channels.firstOrNull { it.id == id }
        val channels = if (existing == null) {
            cleared.channels + StoredDayOneChannel(id, name, spent)
        } else {
            cleared.channels.map {
                if (it.id == id) it.copy(watchedMs = it.watchedMs + spent, name = name.ifBlank { it.name }) else it
            }
        }
        return cleared.copy(channels = channels.sortedByDescending { it.watchedMs }.take(MAX_CHANNELS))
    }

    /** Day two is over: mark done and drop the channel history, which has no other use. */
    fun finished(state: DayTwoState): DayTwoState =
        state.copy(done = true, channels = emptyList(), openId = null, openName = null, openSinceMs = 0L)

    fun dayOne(state: DayTwoState, zone: TimeZone): LocalDate? =
        state.firstLaunchAtMs.takeIf { it > 0L }?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).date }

    private fun recording(state: DayTwoState, nowMs: Long, zone: TimeZone): Boolean {
        if (!state.isNewInstall || state.done) return false
        val end = dayOneEndMs(state, zone) ?: return false
        return nowMs < end
    }

    private fun dayOneEndMs(state: DayTwoState, zone: TimeZone): Long? =
        dayOne(state, zone)?.plus(DatePeriod(days = 1))?.atStartOfDayIn(zone)?.toEpochMilliseconds()

    const val MAX_CHANNELS = 10
}

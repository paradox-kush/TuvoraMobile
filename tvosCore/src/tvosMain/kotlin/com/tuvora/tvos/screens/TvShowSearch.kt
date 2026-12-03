package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.GuideShowSearchController
import com.nuvio.app.features.livetv.LiveGuideChannel
import com.nuvio.app.features.livetv.LiveTvData
import com.nuvio.app.features.notifications.ProgrammeReminder
import com.nuvio.app.features.notifications.ProgrammeReminderPolicy
import com.nuvio.app.features.notifications.ProgrammeReminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Apple TV's "Shows in the guide" (F5): one model per open guide. [onQuery] with the search text; [state] is ready for
 * SwiftUI. Apple TV has no recordings, so no airing offers Record. Call [close] when the guide goes away.
 */
class TvShowSearchModel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** The guide's lineup (overlay applied): Swift sets it whenever its channel list changes. */
    private var lineup: List<LiveGuideChannel> = emptyList()
    private val controller = GuideShowSearchController(scope, { q ->
        LiveTvData.searchGuideProgrammes(lineup, q, TvLiveGuide.nowMs(), canRecord = false, canRemind = true)
    })

    /** A new lineup re-runs the current search in place (keeps the shown list while it reads). */
    fun setLineup(channels: List<LiveGuideChannel>) {
        if (channels == lineup) return
        lineup = channels
        if (channels.isNotEmpty()) controller.refresh()
    }

    /** The guide row behind [airing], for Watch / Replay. Null once the channel left the lineup. */
    fun channelOf(airing: TvShowAiring): LiveGuideChannel? = lineup.firstOrNull { it.contentId == airing.contentId }

    /** The programme the replay path takes (the policy already decided Replay is offered). */
    fun programmeOf(airing: TvShowAiring): XtreamProgram =
        XtreamProgram(title = airing.title, description = "", startMs = airing.startMs, endMs = airing.endMs, nowPlaying = false)

    val state: StateFlow<TvShowSearchUi> = controller.state
        .map { TvShowSearchPresentation.toUi(it, TvLiveGuide.nowMs()) }
        .stateIn(scope, SharingStarted.Eagerly, TvShowSearchUi("", "idle", emptyList()))

    fun onQuery(query: String) = controller.onQuery(query)
    fun retry() = controller.retry()
    fun close() = scope.cancel()
}

/**
 * Programme reminders on Apple TV: the same per-device, per-profile list as the phone (never synced). tvOS cannot
 * show a notification, so the reminder is the in-app card: SwiftUI shows [due] over any screen and sleeps until
 * [nextDueAtMs] (no polling loop).
 */
object TvProgrammeReminders {
    val reminders: StateFlow<List<ProgrammeReminder>> get() = ProgrammeReminders.reminders

    fun ensureLoaded() = ProgrammeReminders.ensureLoaded()

    fun isSet(reminderId: String): Boolean = ProgrammeReminders.reminders.value.any { it.id == reminderId }

    /** Sets or clears the reminder; true when it is now set. */
    suspend fun toggle(airing: TvShowAiring): Boolean = ProgrammeReminders.toggle(
        ProgrammeReminder(airing.contentId, airing.channelName, airing.title, airing.startMs, airing.endMs),
    )

    fun due(nowMs: Long, dismissedIds: Set<String>): List<ProgrammeReminder> =
        ProgrammeReminderPolicy.due(ProgrammeReminders.reminders.value, nowMs, dismissedIds)

    /** Milliseconds since epoch of the next card change, or null (wait for [reminders] to change instead). */
    fun nextDueAtMs(nowMs: Long): Long? = ProgrammeReminderPolicy.nextDueAtMs(ProgrammeReminders.reminders.value, nowMs)

    fun cardLine(reminder: ProgrammeReminder, nowMs: Long): String = TvShowSearchPresentation.cardLine(reminder, nowMs)
}

package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy
import com.nuvio.app.features.livetv.GuideShowSearchState
import com.nuvio.app.features.notifications.ProgrammeReminder
import com.nuvio.app.features.notifications.ProgrammeReminderPolicy

/** One airing in Apple TV's "Shows in the guide" list (F5). Flags, not an enum, so SwiftUI reads them directly. */
data class TvShowAiring(
    val contentId: String,
    val channelName: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val isNow: Boolean,
    val isPast: Boolean,
    val canWatch: Boolean,
    val canReplay: Boolean,
    val canRemind: Boolean,
    val reminderId: String,
)

data class TvShowGroup(val key: String, val title: String, val airings: List<TvShowAiring>)

/** [status]: "idle", "loading", "loaded", "empty" or "failed" (a store that could not be read: show Retry). */
data class TvShowSearchUi(val query: String, val status: String, val groups: List<TvShowGroup>)

/** The same search, ranking and actions as the phone and Android TV (GuideProgrammeSearchPolicy), shaped for SwiftUI. */
object TvShowSearchPresentation {
    internal fun toUi(state: GuideShowSearchState, nowMs: Long): TvShowSearchUi = TvShowSearchUi(
        query = state.query,
        status = when (BoundedLoad.effectiveAt(state.status, nowMs)) {
            LoadStatus.Idle -> "idle"
            is LoadStatus.Loading -> "loading"
            LoadStatus.Loaded -> "loaded"
            LoadStatus.Empty -> "empty"
            is LoadStatus.Failed -> "failed"
        },
        groups = state.groups.map { g ->
            TvShowGroup(
                key = g.key,
                title = g.title,
                airings = g.airings.map { a ->
                    TvShowAiring(
                        contentId = a.channel.contentId,
                        channelName = a.channel.name,
                        title = a.title,
                        startMs = a.startMs,
                        endMs = a.endMs,
                        isNow = a.timing == GuideProgrammeSearchPolicy.Timing.NOW,
                        isPast = a.timing == GuideProgrammeSearchPolicy.Timing.PAST,
                        canWatch = GuideProgrammeSearchPolicy.Action.WATCH in a.actions,
                        canReplay = GuideProgrammeSearchPolicy.Action.REPLAY in a.actions,
                        canRemind = GuideProgrammeSearchPolicy.Action.REMIND in a.actions,
                        reminderId = ProgrammeReminderPolicy.idOf(a.channel.contentId, a.startMs),
                    )
                },
            )
        },
    )

    /** "Starts in 3 min" / "Starting now" for the in-app reminder card. */
    fun cardLine(reminder: ProgrammeReminder, nowMs: Long): String =
        if (ProgrammeReminderPolicy.hasStarted(reminder, nowMs)) "Starting now"
        else "Starts in ${ProgrammeReminderPolicy.minutesUntil(reminder, nowMs)} min"
}

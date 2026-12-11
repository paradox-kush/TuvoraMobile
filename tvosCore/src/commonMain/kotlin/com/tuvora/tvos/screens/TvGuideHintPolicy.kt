package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.LiveGuideChannel

/** What the guide's hint line says while a programme cell holds focus (UX271 / DR-63). */
enum class TvProgrammeHint {
    /** OK replays at once. */
    Replay,
    /** Airing on an archive channel: OK asks "watch live or start over". */
    LiveChoice,
    /** Airing, no archive: OK tunes live. */
    Live,
    /** Not started: OK opens the sheet. */
    Upcoming,
    /** Nothing to do on OK (aired with no recording, or the empty strip): only the arrows and Menu act. */
    Browse,
}

/**
 * The hint names only keys that act on the focused thing. On a programme cell the Siri Remote's hold-Select and
 * Menu-for-options do nothing (a long press opens a menu on channel and group rows only), so a programme never gets
 * the channel hint. Mirrors the Android TV `GuideRemoteHintPolicy.programmeHint`.
 */
object TvGuideHintPolicy {
    fun programmeHint(intent: TvCellIntent, startMs: Long, endMs: Long, nowMs: Long): TvProgrammeHint = when (intent) {
        TvCellIntent.Replay -> TvProgrammeHint.Replay
        TvCellIntent.PlayLive -> TvProgrammeHint.Live
        TvCellIntent.OpenSheet ->
            if (nowMs >= startMs && nowMs < endMs) TvProgrammeHint.LiveChoice else TvProgrammeHint.Upcoming
        TvCellIntent.None -> TvProgrammeHint.Browse
    }

    /** The hint for [programme] on [channel], from the same OK rule the cell uses ([TvGuideTimeline.action]). */
    fun programmeHint(
        programme: XtreamProgram,
        channel: LiveGuideChannel,
        nowMs: Long,
        catchUpSupported: Boolean,
    ): TvProgrammeHint {
        val action = TvGuideTimeline.action(programme, channel.hasArchive, channel.catchUpDays, nowMs, catchUpSupported)
        return programmeHint(TvGuideTimeline.intent(action), programme.startMs, programme.endMs, nowMs)
    }
}

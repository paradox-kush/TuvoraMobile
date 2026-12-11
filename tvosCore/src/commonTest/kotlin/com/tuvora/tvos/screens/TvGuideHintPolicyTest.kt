package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.LiveGuideChannel
import kotlin.test.Test
import kotlin.test.assertEquals

class TvGuideHintPolicyTest {
    private val min = 60_000L
    private val now = 1_790_640_600_000L

    private fun prog(start: Long, end: Long, archive: Boolean? = null) =
        XtreamProgram("P", "", start, end, nowPlaying = false, hasArchive = archive)

    private fun channel(archive: Boolean, days: Int = 0) =
        LiveGuideChannel(contentId = "c", name = "Ch", logo = null, streamId = 1, categoryId = null, hasArchive = archive, catchUpDays = days)

    @Test
    fun `each OK intent maps to its own hint`() {
        assertEquals(TvProgrammeHint.Replay, TvGuideHintPolicy.programmeHint(TvCellIntent.Replay, now - 60 * min, now - 30 * min, now))
        assertEquals(TvProgrammeHint.Live, TvGuideHintPolicy.programmeHint(TvCellIntent.PlayLive, now - min, now + min, now))
        assertEquals(TvProgrammeHint.LiveChoice, TvGuideHintPolicy.programmeHint(TvCellIntent.OpenSheet, now - min, now + min, now))
        assertEquals(TvProgrammeHint.Upcoming, TvGuideHintPolicy.programmeHint(TvCellIntent.OpenSheet, now + min, now + 30 * min, now))
        assertEquals(TvProgrammeHint.Browse, TvGuideHintPolicy.programmeHint(TvCellIntent.None, now - 60 * min, now - 30 * min, now))
    }

    @Test
    fun `a past programme on an archive channel hints replay`() {
        val hint = TvGuideHintPolicy.programmeHint(prog(now - 90 * min, now - 60 * min), channel(archive = true, days = 3), now, catchUpSupported = true)
        assertEquals(TvProgrammeHint.Replay, hint)
    }

    @Test
    fun `a past programme with no recording only hints browsing`() {
        val hint = TvGuideHintPolicy.programmeHint(prog(now - 90 * min, now - 60 * min), channel(archive = false), now, catchUpSupported = true)
        assertEquals(TvProgrammeHint.Browse, hint)
    }

    @Test
    fun `a playlist that cannot build replays never hints replay`() {
        val hint = TvGuideHintPolicy.programmeHint(prog(now - 90 * min, now - 60 * min), channel(archive = true, days = 3), now, catchUpSupported = false)
        assertEquals(TvProgrammeHint.Browse, hint)
    }
}

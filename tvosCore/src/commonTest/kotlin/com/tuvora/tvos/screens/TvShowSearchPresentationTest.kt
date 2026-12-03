package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy
import com.nuvio.app.features.livetv.GuideShowSearchState
import com.nuvio.app.features.notifications.ProgrammeReminder
import kotlin.test.*

class TvShowSearchPresentationTest {
    private val now = 1_800_000_000_000L
    private val ch = GuideProgrammeSearchPolicy.Channel("live:1", "BBC One", null, hasArchive = true, catchUpDays = 7)

    @Test fun airingsCarryTheirButtonsAsFlags() {
        val later = GuideProgrammeSearchPolicy.Airing(ch, "News", now + 3_600_000, now + 7_200_000, GuideProgrammeSearchPolicy.Timing.LATER,
            listOf(GuideProgrammeSearchPolicy.Action.REMIND))
        val past = GuideProgrammeSearchPolicy.Airing(ch, "News", now - 7_200_000, now - 3_600_000, GuideProgrammeSearchPolicy.Timing.PAST,
            listOf(GuideProgrammeSearchPolicy.Action.REPLAY))
        val ui = TvShowSearchPresentation.toUi(
            GuideShowSearchState("news", LoadStatus.Loaded, listOf(GuideProgrammeSearchPolicy.Group("news", "News", listOf(later, past)))), now,
        )
        assertEquals("loaded", ui.status)
        val (a, b) = ui.groups.single().airings
        assertTrue(a.canRemind); assertFalse(a.canReplay); assertFalse(a.isPast)
        assertTrue(b.canReplay); assertTrue(b.isPast); assertFalse(b.canRemind)
        assertEquals("live:1@${now + 3_600_000}", a.reminderId)
    }

    @Test fun aFailedSearchIsFailedNotEmpty() {
        assertEquals("failed", TvShowSearchPresentation.toUi(GuideShowSearchState("news", LoadStatus.Failed(timedOut = false)), now).status)
        assertEquals("empty", TvShowSearchPresentation.toUi(GuideShowSearchState("news", LoadStatus.Empty), now).status)
    }

    @Test fun theCardSaysHowSoon() {
        val r = ProgrammeReminder("live:1", "BBC One", "News", now + 180_000, now + 3_600_000)
        assertEquals("Starts in 3 min", TvShowSearchPresentation.cardLine(r, now))
        assertEquals("Starting now", TvShowSearchPresentation.cardLine(r, now + 200_000))
    }
}

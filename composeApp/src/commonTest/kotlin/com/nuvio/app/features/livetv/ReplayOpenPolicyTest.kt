package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.CatchUpDialectWalk
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.M3uReplayWalk
import com.nuvio.app.features.iptv.stalker.StalkerArchiveAnswer
import com.nuvio.app.features.iptv.stalker.StalkerArchiveLink.LinkError
import com.nuvio.app.features.iptv.stalker.StalkerReplayFailure
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * UX277 / DR-65: a replay that is opening says so ("Opening replay..."), and the wait always ends: Failed with Retry,
 * never nothing. The decision is [ReplayOpenPolicy]; the screens only render it.
 */
class ReplayOpenPolicyTest {
    private val t0 = 1_800_000_000_000L
    private val deadlineMs = BoundedLoad.stallMs(LoadSurface.LIVE_RESOLVE)

    private class XMemory : CatchUpDialectWalk.WinnerMemory {
        override fun recall(accountId: String): CatchUpDialectWalk.StoredWinner? = null
        override fun remember(accountId: String, winner: CatchUpDialectWalk.StoredWinner) = Unit
    }

    private class MMemory : M3uReplayWalk.FormMemory {
        override fun recallM3uForm(accountId: String): String? = null
        override fun rememberM3uForm(accountId: String, form: String) = Unit
    }

    private suspend fun stalkerOpen(link: suspend () -> StalkerArchiveAnswer?) = startReplay(
        isM3uPlaylist = false, sourceType = "stalker",
        contentId = "c:1", programmeTitle = "News", startMs = t0, endMs = t0 + 60_000L, nowMs = t0,
        m3uWalk = M3uReplayWalk(MMemory()), dialectWalk = CatchUpDialectWalk(XMemory()),
        m3uRequest = { error("a Stalker replay never builds a playlist request") },
        xtreamRequest = { error("a Stalker replay never builds an Xtream request") },
        isStalker = true, stalkerLink = link,
    )

    @Test
    fun `an open begins Loading under the live-resolve deadline`() {
        val status = ReplayOpenPolicy.begin(t0)
        assertEquals(BoundedLoad.begin(LoadSurface.LIVE_RESOLVE, t0), status, "begun through BoundedLoad on LIVE_RESOLVE")
        assertTrue(status is LoadStatus.Loading)
        assertEquals(t0 + deadlineMs, status.deadlineAtMs, "the status carries its own 20 s deadline")
    }

    @Test
    fun `an open that never returns reads Failed at the deadline`() {
        val status = ReplayOpenPolicy.begin(t0)
        assertEquals(status, BoundedLoad.effectiveAt(status, t0 + deadlineMs - 1), "still opening just before the deadline")
        assertEquals(LoadStatus.Failed(timedOut = true), BoundedLoad.effectiveAt(status, t0 + deadlineMs), "Failed with Retry at the deadline")
    }

    @Test
    fun `a refusal then a Retry goes Loading then Failed then Loading then Opened`() = runTest {
        val first = ReplayOpenPolicy.begin(t0)
        assertTrue(first is LoadStatus.Loading)
        val refused = stalkerOpen { StalkerArchiveAnswer(null, LinkError.SESSION_LIMIT) }
        assertEquals(ReplayStart.Refused(StalkerReplayFailure.SESSION_LIMIT), refused)
        assertEquals(LoadStatus.Failed(timedOut = false), ReplayOpenPolicy.endedBy(refused), "a refusal is Failed (Retry), never empty")

        val retry = ReplayOpenPolicy.begin(t0 + 5_000L)
        assertTrue(retry is LoadStatus.Loading, "Retry moves back to Loading at once")
        val opened = stalkerOpen { StalkerArchiveAnswer("http://portal/archive.ts", LinkError.NONE) }
        assertEquals(LoadStatus.Loaded, ReplayOpenPolicy.endedBy(opened))
    }

    @Test
    fun `a mint that never returns ends as Failed with Retry`() = runTest {
        val result = stalkerOpen { awaitCancellation() }
        assertEquals(ReplayStart.Refused(StalkerReplayFailure.NO_ANSWER), result, "the shared 20 s bound ends the wait")
        assertEquals(LoadStatus.Failed(timedOut = false), ReplayOpenPolicy.endedBy(result))
    }

    @Test
    fun `no recording is terminal and a double press leaves nothing to show`() {
        assertEquals(LoadStatus.Empty, ReplayOpenPolicy.endedBy(ReplayStart.NoRecording), "no Retry for a recording that does not exist")
        assertEquals(LoadStatus.Idle, ReplayOpenPolicy.endedBy(ReplayStart.InFlight))
        assertEquals(LoadStatus.Failed(timedOut = true), ReplayOpenPolicy.endedBy(ReplayStart.Failed(timedOut = true)))
    }

    @Test
    fun `a first press stays quiet for one second but a Retry shows at once`() {
        val status = ReplayOpenPolicy.begin(t0)
        assertFalse(ReplayOpenPolicy.showsOpening(status, fromRetry = false, nowMs = t0 + 999L))
        assertTrue(ReplayOpenPolicy.showsOpening(status, fromRetry = false, nowMs = t0 + 1_000L))
        assertTrue(ReplayOpenPolicy.showsOpening(status, fromRetry = true, nowMs = t0))
    }

    @Test
    fun `the opening line never shows past the deadline or once the open ended`() {
        val status = ReplayOpenPolicy.begin(t0)
        assertFalse(ReplayOpenPolicy.showsOpening(status, fromRetry = true, nowMs = t0 + deadlineMs), "past the deadline it is Failed")
        assertFalse(ReplayOpenPolicy.showsOpening(LoadStatus.Loaded, fromRetry = true, nowMs = t0))
        assertFalse(ReplayOpenPolicy.showsOpening(LoadStatus.Failed(timedOut = false), fromRetry = true, nowMs = t0))
    }

    @Test
    fun `a failure reads as what failed then why`() {
        val line = ReplayOpenPolicy.failureLine("The provider didn't answer in time.", "News at Ten") { title, reason -> "Couldn't open '$title'. $reason" }
        assertEquals("Couldn't open 'News at Ten'. The provider didn't answer in time.", line)
        assertEquals(
            "Couldn't open 'Other'. The provider didn't answer in time.",
            ReplayOpenPolicy.failureLine("The provider didn't answer in time.", "Other") { title, reason -> "Couldn't open '$title'. $reason" },
            "two adjacent programmes with the same cause differ only in the title",
        )
        assertNull(ReplayOpenPolicy.failureLine(null, "News") { t, r -> "$t $r" }, "no reason keeps the generic pill")
        assertEquals("Why", ReplayOpenPolicy.failureLine("Why", "") { t, r -> "$t $r" }, "no title falls back to the reason alone")
    }

    @Test
    fun `a no-recording refusal offers no Retry and every other failure keeps it`() {
        // DR-65 (proposed) / UX281: asking again cannot make a recording appear; TV already shows none.
        assertFalse(ReplayOpenPolicy.offersRetry(StalkerReplayFailure.NOTHING_TO_PLAY))
        StalkerReplayFailure.entries.filter { it != StalkerReplayFailure.NOTHING_TO_PLAY }.forEach {
            assertTrue(ReplayOpenPolicy.offersRetry(it), "$it keeps Retry")
        }
        assertTrue(ReplayOpenPolicy.offersRetry(null), "a live or unexplained failure keeps Retry")
    }
}

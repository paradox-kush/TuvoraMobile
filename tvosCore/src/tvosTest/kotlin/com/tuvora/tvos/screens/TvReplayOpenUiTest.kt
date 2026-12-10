package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.livetv.GuideHistoryStripPolicy
import com.nuvio.app.features.livetv.ReplayOpenPolicy
import com.nuvio.app.features.livetv.readStoredGuide
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** UX277 / UX275 on Apple TV: the pending replay state and a failed history read come from the shared policies. */
class TvReplayOpenUiTest {
    private val t0 = 1_800_000_000_000L

    @Test
    fun `no replay is opening until one starts and a cancel returns to idle`() {
        TvCatchUp.cancelOpens()
        assertEquals(TvReplayOpenUi.IDLE, TvCatchUp.openUi.value)
    }

    @Test
    fun `Retry shows the pending state at once and a first press waits a second`() {
        val status = ReplayOpenPolicy.begin(t0)
        assertEquals(true, ReplayOpenPolicy.showsOpening(status, fromRetry = true, nowMs = t0))
        assertEquals(false, ReplayOpenPolicy.showsOpening(status, fromRetry = false, nowMs = t0 + 500L))
        assertEquals(true, ReplayOpenPolicy.showsOpening(status, fromRetry = false, nowMs = t0 + ReplayOpenPolicy.REVEAL_AFTER_MS))
    }

    @Test
    fun `a failed history read reaches the timeline row as Failed not as empty`() = runBlocking {
        val read = readStoredGuide { throw IllegalStateException("database locked") }
        val strip = GuideHistoryStripPolicy.strip(
            travelling = true, hasProgrammes = false, fetch = LoadStatus.Idle,
            read = GuideHistoryStripPolicy.readStatus(read), nowMs = t0,
        )
        assertEquals(GuideHistoryStripPolicy.Strip.FAILED, strip)
    }
}

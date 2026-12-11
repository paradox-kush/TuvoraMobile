package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.GuideHistoryStripPolicy.Strip
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * UX275 / DR-18: a past guide window that failed to load, or is still loading, must not read as "No EPG" or
 * "nothing aired". The strip tells loading, failed and loaded-empty apart.
 */
class GuideHistoryStripPolicyTest {
    private val t0 = 1_800_000_000_000L
    private val history = BoundedLoad.stallMs(LoadSurface.GUIDE_HISTORY)

    private fun strip(
        travelling: Boolean = true,
        hasProgrammes: Boolean = false,
        fetch: LoadStatus? = null,
        read: LoadStatus? = null,
        nowMs: Long = t0,
    ) = GuideHistoryStripPolicy.strip(travelling, hasProgrammes, fetch, read, nowMs)

    @Test
    fun `a throwing history read yields Failed and never an empty list`() = runTest {
        val read = readStoredGuide { throw IllegalStateException("database locked") }
        assertEquals(StoredGuideRead.Failed, read)
        val status = GuideHistoryStripPolicy.readStatus(read)
        assertEquals(LoadStatus.Failed(timedOut = false), status)
        assertEquals(Strip.FAILED, strip(read = status), "a failed read is drawn as Failed with Retry, not No EPG")
    }

    @Test
    fun `an empty history read yields Loaded-empty and says nothing is listed`() = runTest {
        val read = readStoredGuide { emptyList<XtreamProgram>() }
        val status = GuideHistoryStripPolicy.readStatus(read)
        assertEquals(LoadStatus.Empty, status)
        assertEquals(Strip.EMPTY, strip(read = status))
        assertEquals(Strip.EMPTY, strip(fetch = LoadStatus.Idle, read = status), "nothing needed fetching: the read decides")
        assertEquals(Strip.EMPTY, strip(fetch = LoadStatus.Loaded, read = status))
    }

    @Test
    fun `a failed fetch with nothing stored is Failed but stored rows still show`() {
        assertEquals(Strip.FAILED, strip(fetch = LoadStatus.Failed(timedOut = false), read = LoadStatus.Empty))
        assertEquals(Strip.PROGRAMMES, strip(hasProgrammes = true, fetch = LoadStatus.Failed(timedOut = false), read = LoadStatus.Loaded))
    }

    @Test
    fun `a fetch still in flight is Loading and a fetch past its deadline is Failed`() {
        val fetch = BoundedLoad.begin(LoadSurface.GUIDE_HISTORY, t0)
        assertEquals(Strip.LOADING, strip(fetch = fetch, read = LoadStatus.Empty, nowMs = t0 + history - 1))
        assertEquals(Strip.FAILED, strip(fetch = fetch, read = LoadStatus.Empty, nowMs = t0 + history), "the wait ends at its deadline")
    }

    @Test
    fun `a window not read yet is Loading never empty`() {
        assertEquals(Strip.LOADING, strip(read = null))
        assertEquals(Strip.LOADING, strip(fetch = LoadStatus.Idle, read = LoadStatus.Idle))
    }

    @Test
    fun `No EPG stays for the live window`() {
        assertEquals(Strip.NO_EPG, strip(travelling = false))
        assertEquals(Strip.NO_EPG, strip(travelling = false, read = LoadStatus.Failed(timedOut = false)), "the live window falls back to now-and-next")
    }

    @Test
    fun `only a failed strip offers Retry`() {
        assertTrue(GuideHistoryStripPolicy.retryable(Strip.FAILED))
        for (s in Strip.entries.filter { it != Strip.FAILED }) assertFalse(GuideHistoryStripPolicy.retryable(s), "$s")
    }
}

package com.nuvio.app.features.iptv

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.core.db.DbGateTestLane
import com.nuvio.app.features.epg.EpgMirrorDb
import com.nuvio.app.features.epg.EpgMirrorDbDriver
import com.nuvio.app.features.iptv.content.EpgProgrammeRow
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.content.IptvContentDbDriver
import com.nuvio.app.features.iptv.match.MatchDbDriver
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * B302 regression. The stores' SQL — including the lazy connection open and its schema migrations — ran on the
 * thread of whoever called, very often Main (iOS watchdog 0x8badf00d). Each case calls a store from a "main-like"
 * lane and records which lane the connection was opened on: the driver's open hook runs INSIDE the gate block, so
 * it sees exactly the thread the SQL runs on. Red on the old bare-Mutex stores (the open ran on the caller's lane).
 */
class StoreSqlRunsOffCallerThreadTest {

    private val main = DbGateTestLane()
    private val lane = DbGateTestLane()

    private class OpenProbe {
        var opens = 0
        var onCallerLane = false
        var onGateLane = false
    }

    private lateinit var matchOriginal: CoroutineDispatcher
    private lateinit var contentOriginal: CoroutineDispatcher
    private lateinit var epgOriginal: CoroutineDispatcher
    private var matchDriverOriginal: (() -> androidx.sqlite.SQLiteConnection)? = null
    private var contentDriverOriginal: (() -> androidx.sqlite.SQLiteConnection)? = null

    @BeforeTest
    fun setUp() {
        matchOriginal = XtreamMatchIndex.gate.dispatcher
        contentOriginal = IptvContentDb.gate.dispatcher
        epgOriginal = EpgMirrorDb.gate.dispatcher
        matchDriverOriginal = MatchDbDriver.openForTests
        contentDriverOriginal = IptvContentDbDriver.openForTests
        XtreamMatchIndex.gate.dispatcher = lane
        IptvContentDb.gate.dispatcher = lane
        EpgMirrorDb.gate.dispatcher = lane
    }

    @AfterTest
    fun tearDown() = runBlocking {
        XtreamMatchIndex.resetForTests()
        IptvContentDb.closeForTests()
        MatchDbDriver.openForTests = matchDriverOriginal
        IptvContentDbDriver.openForTests = contentDriverOriginal
        XtreamMatchIndex.gate.dispatcher = matchOriginal
        IptvContentDb.gate.dispatcher = contentOriginal
        EpgMirrorDb.gate.dispatcher = epgOriginal
    }

    private fun probe(): OpenProbe = OpenProbe()

    private fun MatchDbDriver.watch(p: OpenProbe) {
        openForTests = {
            p.opens++
            p.onCallerLane = main.isRunningHere
            p.onGateLane = lane.isRunningHere
            BundledSQLiteDriver().open(":memory:")
        }
    }

    private fun IptvContentDbDriver.watch(p: OpenProbe) {
        openForTests = {
            p.opens++
            p.onCallerLane = main.isRunningHere
            p.onGateLane = lane.isRunningHere
            BundledSQLiteDriver().open(":memory:")
        }
    }

    private fun assertOffCaller(p: OpenProbe, what: String) {
        assertEquals(1, p.opens, "$what: the connection was opened once")
        assertFalse(p.onCallerLane, "$what: the connection open + migrations ran on the caller's (main-like) thread")
        assertTrue(p.onGateLane, "$what: the connection open ran on the store's own lane")
    }

    @Test
    fun `resolveLiveSid opens and reads off the caller's thread`() = runBlocking {
        XtreamMatchIndex.resetForTests()
        val p = probe().also { MatchDbDriver.watch(it) }

        val sid = withContext(main) { XtreamMatchIndex.resolveLiveSid("provider", 1) }

        assertEquals(null, sid, "an empty index resolves nothing")
        assertOffCaller(p, "resolveLiveSid")
    }

    @Test
    fun `pruneEpg runs off the caller's thread`() = runBlocking {
        IptvContentDb.closeForTests()
        val p = probe().also { IptvContentDbDriver.watch(it) }

        withContext(main) { IptvContentDb.pruneEpg("playlist", 1_000L) }

        assertOffCaller(p, "pruneEpg")
    }

    @Test
    fun `refillChannelEpg runs off the caller's thread and still writes`() = runBlocking {
        IptvContentDb.closeForTests()
        val p = probe().also { IptvContentDbDriver.watch(it) }

        withContext(main) {
            IptvContentDb.refillChannelEpg(
                "playlist", "7",
                listOf(EpgProgrammeRow("7", 1_000L, 2_000L, "Show", null)),
                fetchedAtMs = 5L,
            )
        }

        assertOffCaller(p, "refillChannelEpg")
        assertEquals("Show", IptvContentDb.epgWindow("playlist", "7", 0L, 10_000L).single().title)
    }

    @Test
    fun `the EPG mirror store runs off the caller's thread`() = runBlocking {
        EpgMirrorDb.closeForTests()
        val previous = EpgMirrorDbDriver.openForTests
        val opens = intArrayOf(0)
        val onCaller = booleanArrayOf(false)
        val onGate = booleanArrayOf(false)
        EpgMirrorDbDriver.openForTests = {
            opens[0]++
            onCaller[0] = main.isRunningHere
            onGate[0] = lane.isRunningHere
            BundledSQLiteDriver().open(":memory:")
        }
        try {
            withContext(main) { EpgMirrorDb.meta("k") }
            assertEquals(1, opens[0], "the mirror connection opened once")
            assertFalse(onCaller[0], "the mirror's connection open ran on the caller's thread")
            assertTrue(onGate[0], "the mirror's connection open ran on its own lane")
        } finally {
            EpgMirrorDb.closeForTests()
            EpgMirrorDbDriver.openForTests = previous
        }
    }
}

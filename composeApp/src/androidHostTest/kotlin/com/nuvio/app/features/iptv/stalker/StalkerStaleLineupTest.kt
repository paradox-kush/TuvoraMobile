package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.IptvRefreshScheduler
import com.nuvio.app.features.iptv.ManualRefreshResult
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.trakt.TraktPlatformClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 2026-12-02 (phone 1.25.0, a 26k-channel Stalker portal on a slow mobile line): Live TV showed an error on
 * every visit. A day-old stored lineup made each visit re-download the whole lineup BEFORE showing anything;
 * the download outlasted the page's 25 s deadline, and leaving the page cancelled it, so the next visit started
 * over. And one open downloaded the lineup three times: callers queued behind the first refresh judged its
 * fresh stamp against the time they STARTED waiting and saw it as stale.
 *
 * The portal here holds `get_all_channels` open until the test releases it: a slow line, made deterministic.
 */
class StalkerStaleLineupTest {

    private val requests = mutableListOf<String>()
    @Volatile private var lineupGate = CompletableDeferred(Unit)
    /** The provider's channel numbering: a channel's cmd is `/ch/<base + id>`. */
    @Volatile private var channelBase = 0
    /** A portal that signs in but has no channels to give. */
    @Volatile private var lineupEmpty = false
    @Volatile private var genresDown = false

    private val slowPortal: suspend (String, Map<String, String>) -> String = { url, _ ->
        val action = Regex("action=([^&]+)").find(url)?.groupValues?.get(1)
        val type = Regex("type=([^&]+)").find(url)?.groupValues?.get(1)
        synchronized(requests) { requests += "$type/$action" }
        when (action) {
            "handshake" -> """{"js":{"token":"T"}}"""
            "get_profile" -> """{"js":{}}"""
            "get_genres" -> if (genresDown) error("genres down") else """{"js":[{"id":"g1","title":"News"},{"id":"g2","title":"Sports"}]}"""
            "get_all_channels" -> {
                lineupGate.await()
                val data = (1..6).joinToString(",") {
                    """{"id":"$it","name":"Ch $it","tv_genre_id":"${if (it <= 3) "g1" else "g2"}","cmd":"ffmpeg http://localhost/ch/${channelBase + it}"}"""
                }.takeUnless { lineupEmpty }.orEmpty()
                """{"js":{"data":[$data]}}"""
            }
            "create_link" -> {
                val ch = Regex("ch(?:%2F|/)(\\d+)").find(url)?.groupValues?.get(1)
                """{"js":{"cmd":"ffmpeg http://cdn.test/live/$ch"}}"""
            }
            else -> """{"js":[]}"""
        }
    }

    private fun account(id: String) = XtreamAccount(
        id = id, name = "portal", baseUrl = "http://portal.test",
        username = "", password = "", sourceType = "stalker",
        macAddress = "00:1A:79:58:B3:A6",
    )

    private fun lineupDownloads() = synchronized(requests) { requests.count { it == "itv/get_all_channels" } }

    @BeforeTest
    fun setUp() {
        com.nuvio.app.features.iptv.content.IptvContentDbDriver.openForTests =
            { androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(":memory:") }
        StalkerClient.sessionFactory = { StalkerSession(it, slowPortal, { u, h, c -> c(slowPortal(u, h)) }) }
    }

    @AfterTest
    fun tearDown() {
        StalkerClient.sessionFactory = { StalkerSession(it) }
        StalkerClient.clock = { TraktPlatformClock.nowEpochMs() }
        lineupGate.complete(Unit)
    }

    @Test
    fun `a day-old lineup is shown at once while the portal is still downloading`() = runBlocking {
        val acc = account("stale-serve")
        // First visit: nothing stored, the visit waits for the lineup (portal answers at once).
        assertEquals(2, StalkerClient.liveCategories(acc).getOrThrow().size)
        assertEquals(1, lineupDownloads())

        // A day later, on a line that does not finish the download.
        StalkerClient.clock = { TraktPlatformClock.nowEpochMs() + 24 * 3_600_000L }
        lineupGate = CompletableDeferred()
        val categories = withTimeout(2_000) { StalkerClient.liveCategories(acc).getOrThrow() }
        assertEquals(2, categories.size, "the stored lineup is served while the refresh is still downloading")
        val page = withTimeout(2_000) { StalkerClient.liveChannelsPage(acc, "g1", 0, 50) }
        assertEquals(3, page.size, "the stored channels are served too")

        // The refresh runs in the background and lands once, however many readers asked meanwhile.
        lineupGate.complete(Unit)
        StalkerClient.backgroundRefreshFor(acc.id)?.join()
        assertEquals(2, lineupDownloads(), "one background refresh, not one per reader")
    }

    @Test
    fun `callers queued behind a lineup fetch do not download it again`() = runBlocking {
        val acc = account("stale-race")
        lineupGate = CompletableDeferred()
        // Nothing stored yet: three readers (hub categories, a channel page, the warm-up) all wait for the fetch.
        val readers = listOf(
            async { StalkerClient.liveCategories(acc).getOrThrow().size },
            async { StalkerClient.liveChannelsPage(acc, "g1", 0, 50).size },
            async { StalkerClient.liveChannels(acc, null).getOrThrow().size },
        )
        kotlinx.coroutines.delay(300)   // all three are queued on the fetch
        lineupGate.complete(Unit)
        assertEquals(listOf(2, 3, 6), readers.awaitAll())
        assertEquals(1, lineupDownloads(), "the lineup is downloaded once for all three readers")
    }

    /**
     * 2026-12-23 (iPhone, 404 on channel after channel): "Refresh now" on a Stalker playlist answered "reloads each
     * time you open it" and contacted nobody, while an open only re-reads a list past its refresh interval (24 h by
     * default). A provider that renumbered its channels kept failing for up to a day, whatever the viewer pressed.
     */
    @Test
    fun `Refresh now fetches the channel list and the next link uses it`() = runBlocking {
        val acc = account("manual-refresh")
        StalkerClient.liveCategories(acc).getOrThrow()
        assertEquals("http://cdn.test/live/1", StalkerClient.resolveLiveUrl(acc, 1))
        channelBase = 500

        assertEquals(ManualRefreshResult.REFRESHED, IptvRefreshScheduler.refreshNow(acc))
        assertEquals(2, lineupDownloads(), "the press downloads the list")
        assertEquals("http://cdn.test/live/501", StalkerClient.resolveLiveUrl(acc, 1), "the link uses the new number")
        assertEquals(IptvContentDb.ingestMeta(acc.id)?.builtAtMs, IptvRefreshScheduler.lastRefreshAt(acc), "\"Updated N ago\" is the list's own age")
        assertEquals(ManualRefreshResult.COOLDOWN, IptvRefreshScheduler.refreshNow(acc))
        assertEquals(2, lineupDownloads(), "a second press inside the minute contacts nobody")
    }

    @Test
    fun `a refresh the portal does not answer says so and keeps the stored channels`() = runBlocking {
        val acc = account("manual-refresh-failed")
        StalkerClient.liveCategories(acc).getOrThrow()
        lineupEmpty = true

        assertEquals(ManualRefreshResult.FAILED, IptvRefreshScheduler.refreshNow(acc))
        assertEquals(6, StalkerClient.liveChannels(acc, null).getOrThrow().size, "the stored list stays")
    }

    @Test
    fun `a refresh pressed while a browse is already downloading does not download it twice`() = runBlocking {
        val acc = account("manual-refresh-joins")
        StalkerClient.liveCategories(acc).getOrThrow()
        StalkerClient.clock = { TraktPlatformClock.nowEpochMs() + 25 * 3_600_000L }
        lineupGate = CompletableDeferred()
        StalkerClient.liveCategories(acc).getOrThrow()   // due: starts the background refresh
        while (lineupDownloads() < 2) kotlinx.coroutines.delay(10)
        val pressed = async(kotlinx.coroutines.Dispatchers.Default) { IptvRefreshScheduler.refreshNow(acc) }
        kotlinx.coroutines.delay(300)   // the press is queued on the download
        lineupGate.complete(Unit)
        assertEquals(ManualRefreshResult.REFRESHED, pressed.await())
        assertEquals(2, lineupDownloads(), "the press takes the download that was running")
    }

    @Test
    fun `channels that arrive without their categories keep the stored categories`() = runBlocking {
        val acc = account("manual-refresh-genres")
        StalkerClient.liveCategories(acc).getOrThrow()
        genresDown = true
        assertEquals(ManualRefreshResult.REFRESHED, IptvRefreshScheduler.refreshNow(acc))
        assertEquals(2, StalkerClient.liveCategories(acc).getOrThrow().size, "the categories stay")
    }

    @Test
    fun `a failure report can tell a fresh channel list from a refresh that did not land`() = runBlocking {
        val acc = account("lineup-facts")
        StalkerClient.liveCategories(acc).getOrThrow()
        assertEquals(mapOf("lineup_age" to "lt1h", "lineup_fetch" to "landed"), StalkerClient.lineupFacts(acc))
        lineupEmpty = true
        StalkerClient.refreshLineupNow(acc)
        StalkerClient.clock = { TraktPlatformClock.nowEpochMs() + 10 * 3_600_000L }
        assertEquals(mapOf("lineup_age" to "lt24h", "lineup_fetch" to "failed"), StalkerClient.lineupFacts(acc))
    }
}

package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.XtreamAccount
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

    private val slowPortal: suspend (String, Map<String, String>) -> String = { url, _ ->
        val action = Regex("action=([^&]+)").find(url)?.groupValues?.get(1)
        val type = Regex("type=([^&]+)").find(url)?.groupValues?.get(1)
        synchronized(requests) { requests += "$type/$action" }
        when (action) {
            "handshake" -> """{"js":{"token":"T"}}"""
            "get_profile" -> """{"js":{}}"""
            "get_genres" -> """{"js":[{"id":"g1","title":"News"},{"id":"g2","title":"Sports"}]}"""
            "get_all_channels" -> {
                lineupGate.await()
                val data = (1..6).joinToString(",") {
                    """{"id":"$it","name":"Ch $it","tv_genre_id":"${if (it <= 3) "g1" else "g2"}","cmd":"ffmpeg http://localhost/ch/$it"}"""
                }
                """{"js":{"data":[$data]}}"""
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
}

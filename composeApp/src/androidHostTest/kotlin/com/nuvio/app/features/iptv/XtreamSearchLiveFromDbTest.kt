package com.nuvio.app.features.iptv

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.features.iptv.content.IptvContentDbDriver
import com.nuvio.app.features.iptv.match.IndexedItem
import com.nuvio.app.features.iptv.match.MatchDbDriver
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import com.nuvio.app.features.iptv.overlay.OverlayDbDriver
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Live search reads matching rows from SQLite and never builds a playlist's whole lineup in RAM.
 *
 * Regression: search fetched the WHOLE lineup (`liveChannels(acc)`, p90 ~57k channels) into a shared process-lifetime
 * pool of up to 40k channels, which the EPG mapping, the Sports matcher, the docked guide and the hidden-items list
 * also filled. RED on the old code: it asked the panel's `get_live_streams` for the whole lineup.
 */
class XtreamSearchLiveFromDbTest {

    private val account = XtreamAccount(
        id = "http://search.test|u", name = "Search", baseUrl = "http://search.test", username = "u", password = "p",
    )

    private val wholeLineupAsks = AtomicInteger()
    private val provider = object : IptvTransport {
        override suspend fun getText(url: String, dnsProvider: String?): String {
            val action = Regex("action=([^&]+)").find(url)?.groupValues?.get(1)
            return when (action) {
                "get_live_streams" -> {
                    wholeLineupAsks.incrementAndGet()
                    """[{"stream_id":7,"name":"Sky Sports Main Event","category_id":"1"},{"stream_id":8,"name":"BBC One","category_id":"1"}]"""
                }
                "get_live_categories" -> """[{"category_id":"1","category_name":"UK"}]"""
                null -> """{"user_info":{"auth":1,"status":"Active"},"server_info":{}}"""
                else -> "[]"
            }
        }

        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            getText(url, dnsProvider).lines().forEach(onLine)
        }
    }

    private fun item(sid: Int, name: String) = IndexedItem(sid = sid, name = name, year = null, tmdb = null, ext = null, categoryId = "1")

    @BeforeTest
    fun setUp() {
        runBlocking { XtreamTmdbResolver.resetForTests(); XtreamMatchIndex.resetForTests() }
        IptvTransport.current = provider
        IptvContentDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
        MatchDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
        OverlayDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
        PlaylistServerFailover.installForTest(store = InMemoryServerFailoverStateStore(), clock = { 1_000L }, profileId = { 1 })
        XtreamRepository.installAccountsForTest(listOf(account))
        XtreamSearchIndex.resetForProfile()
    }

    @AfterTest
    fun tearDown() {
        runBlocking { XtreamTmdbResolver.resetForTests(); XtreamMatchIndex.resetForTests() }
        IptvTransport.current = IptvTransport.Platform
        PlaylistServerFailover.resetForTest()
        XtreamRepository.installAccountsForTest(emptyList())
        XtreamSearchIndex.resetForProfile()
    }

    @Test
    fun `Xtream live hits come from the live index and the whole lineup is never fetched`() = runBlocking {
        XtreamMatchIndex.rebuild(account.id, MatchKind.LIVE, listOf(item(7, "Sky Sports Main Event"), item(8, "BBC One"), item(9, "#### SPORTS ####")))

        val hits = XtreamSearchIndex.searchPlaylist(account, CONTENT_TYPE_LIVE, "sky sports")

        assertEquals(listOf("Sky Sports Main Event"), hits.map { it.name }, "the matching channel and no divider row")
        assertEquals(XtreamItemRegistry.liveId(account.id, 7), hits.single().id, "the hit is stream 7")
        assertEquals(0, wholeLineupAsks.get(), "search never asks the panel for the whole lineup")
    }

    @Test
    fun `the hub search says not available while the live index is missing and never falls back to the whole lineup`() = runBlocking {
        // The index build itself is the legitimate fetch (it streams into SQLite); hold it off with the build backoff.
        IptvTransport.current = object : IptvTransport {
            override suspend fun getText(url: String, dnsProvider: String?): String {
                if ("get_live_streams" in url) wholeLineupAsks.incrementAndGet()
                throw java.io.IOException("HTTP 503")
            }

            override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
                getText(url, dnsProvider)
            }
        }

        assertFailsWith<IptvSearchNotReadyException>("a playlist without a stored lineup is Failed and not No matches") {
            XtreamSearchIndex.searchPlaylist(account, CONTENT_TYPE_LIVE, "sky")
        }
        assertEquals(0, wholeLineupAsks.get(), "no whole-lineup fetch into RAM")
    }
}

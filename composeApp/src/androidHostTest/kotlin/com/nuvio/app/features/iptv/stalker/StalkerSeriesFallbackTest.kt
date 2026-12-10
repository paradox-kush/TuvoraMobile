package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.XtreamAccount
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * B294: Stalker Series rows and Series search across portal dialects. The row used to ask ONE source (the
 * `series` module if its categories answered) and sit on a hang until the hub's 20 s deadline; search read
 * 28 shared `vod` rows and so found nothing for a series crowded out by movies.
 */
class StalkerSeriesFallbackTest {

    private val requests = mutableListOf<String>()

    /** What `get_ordered_list` answers per (type, page, searching); null = the default page of rows. */
    private var ordered: suspend (type: String, page: Int, search: Boolean) -> String = { _, _, _ -> EMPTY }
    private var seriesCategoriesAnswer = true

    private val portal: suspend (String, Map<String, String>) -> String = { url, _ ->
        val action = Regex("action=([^&]+)").find(url)?.groupValues?.get(1)
        val type = Regex("type=([^&]+)").find(url)?.groupValues?.get(1).orEmpty()
        when (action) {
            "handshake" -> """{"js":{"token":"T"}}"""
            "get_profile" -> """{"js":{}}"""
            "get_categories" ->
                if (type == "series" && !seriesCategoriesAnswer) """{"js":[]}"""
                else """{"js":[{"id":"*","title":"All"},{"id":"7","title":"Drama"}]}"""
            "get_ordered_list" -> {
                val page = Regex("[&?]p=([0-9]+)").find(url)?.groupValues?.get(1)?.toInt() ?: 1
                val search = url.contains("search=")
                requests += "$type/p$page${if (search) "/search" else ""}"
                ordered(type, page, search)
            }
            else -> """{"js":[]}"""
        }
    }

    private fun account(id: String) = XtreamAccount(
        id = id, name = "portal", baseUrl = "http://portal.test",
        username = "", password = "", sourceType = "stalker", macAddress = "00:1A:79:58:B3:A6",
    )

    @BeforeTest
    fun setUp() {
        com.nuvio.app.features.iptv.content.IptvContentDbDriver.openForTests =
            { androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(":memory:") }
        StalkerClient.sessionFactory = { StalkerSession(it, portal, { u, h, c -> c(portal(u, h)) }) }
    }

    @AfterTest
    fun tearDown() {
        StalkerClient.sourceBudgetMs = StalkerSeriesRowPolicy.SOURCE_BUDGET_MS
        StalkerClient.sessionFactory = { StalkerSession(it) }
        StalkerClient.clearMemoryCachesForTest()
    }

    private fun page(total: Int, vararg rows: String) =
        """{"js":{"total_items":$total,"max_page_items":14,"data":[${rows.joinToString(",")}]}}"""

    private fun movie(id: Int) = """{"id":"$id","name":"Movie $id","is_series":"0","cmd":"c"}"""
    private fun series(id: Int, name: String = "Show $id") = """{"id":"$id","name":"$name","is_series":"1","cmd":"c"}"""
    private fun movies(from: Int) = (from until from + 14).map { movie(it) }.toTypedArray()

    @Test
    fun `a series module that fails falls back to the flagged vod rows`() = runBlocking {
        ordered = { type, _, _ -> if (type == "series") throw IllegalStateException("module error") else page(2, movie(1), series(501)) }
        val window = StalkerClient.seriesWindow(account("sf-fail"), "7", 0)
        assertEquals(listOf(501), window.items.map { it.seriesId }, "only the flagged vod row is a series")
        assertEquals(listOf("series/p1", "vod/p1"), requests.filter { it.contains("/p") })
    }

    @Test
    fun `a portal that served series through vod once keeps asking vod`() = runBlocking {
        ordered = { type, _, _ -> if (type == "series") throw IllegalStateException("module error") else page(40, series(501), *movies(10).take(13).toTypedArray()) }
        val acc = account("sf-remember")
        StalkerClient.seriesWindow(acc, "7", 0)
        requests.clear()
        StalkerClient.seriesWindow(acc, "7", 14)
        assertEquals(listOf("vod/p2"), requests, "the next window goes straight to vod")
    }

    @Test
    fun `a series module that hangs is abandoned for the vod rows inside the budget`() = runBlocking {
        StalkerClient.sourceBudgetMs = 200
        ordered = { type, _, _ -> if (type == "series") { delay(30_000); EMPTY } else page(1, series(777)) }
        val window = StalkerClient.seriesWindow(account("sf-hang"), "7", 0)
        assertEquals(listOf(777), window.items.map { it.seriesId })
    }

    @Test
    fun `a hang with nothing behind it fails instead of reading empty`() = runBlocking {
        StalkerClient.sourceBudgetMs = 200
        ordered = { type, _, _ -> if (type == "series") { delay(30_000); EMPTY } else EMPTY }
        val failure = runCatching { StalkerClient.seriesWindow(account("sf-hang-empty"), "7", 0) }.exceptionOrNull()
        assertTrue(failure != null, "the series module hung - that is Failed + Retry, not an empty row")
    }

    @Test
    fun `an empty series category does not spend a vod request`() = runBlocking {
        ordered = { _, _, _ -> EMPTY }
        val window = StalkerClient.seriesWindow(account("sf-empty"), "7", 0)
        assertEquals(0, window.items.size)
        assertEquals(listOf("series/p1"), requests)
    }

    @Test
    fun `a Ministra series search reads past the movies that crowd the first pages`() = runBlocking {
        seriesCategoriesAnswer = false
        ordered = { _, p, _ ->
            when (p) {
                1 -> page(30, *movies(100))
                2 -> page(30, *movies(200))
                else -> page(30, series(901, "Alpha Show"), series(902, "Alpha Two"))
            }
        }
        val hits = StalkerClient.searchSeriesOrThrow(account("sf-search-ministra"), "alpha")
        assertEquals(listOf(901, 902), hits.map { it.seriesId })
        assertEquals(listOf("vod/p1/search", "vod/p2/search", "vod/p3/search"), requests.filter { it.endsWith("/search") })
    }

    @Test
    fun `an XC series search with no hits asks the flagged vod rows too`() = runBlocking {
        ordered = { type, _, search -> if (type == "vod" && search) page(1, series(930, "Beta")) else EMPTY }
        val hits = StalkerClient.searchSeriesOrThrow(account("sf-search-xc"), "beta")
        assertEquals(listOf(930), hits.map { it.seriesId })
    }

    @Test
    fun `a failing series search throws instead of reading as no matches`() = runBlocking {
        ordered = { _, _, _ -> throw IllegalStateException("portal down") }
        val failure = runCatching { StalkerClient.searchSeriesOrThrow(account("sf-search-fail"), "alpha") }.exceptionOrNull()
        assertTrue(failure != null)
    }

    @Test
    fun `a portal whose search finds nothing still finds series browsed on this device`() = runBlocking {
        val acc = account("sf-search-stored")
        ordered = { _, _, search -> if (search) EMPTY else page(1, series(960, "Gamma Chronicles")) }
        StalkerClient.seriesWindow(acc, "7", 0)
        val hits = StalkerClient.searchSeriesOrThrow(acc, "gamma")
        assertEquals(listOf(960), hits.map { it.seriesId })
    }

    private companion object {
        const val EMPTY = """{"js":{"total_items":0,"max_page_items":14,"data":[]}}"""
    }
}

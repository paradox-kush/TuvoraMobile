package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.XtreamAccount
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * B294 (reopened 12-18): on a Stalker visit the background warm streams the whole lineup
 * (`get_all_channels`, ~13 MB for 23k channels) and the bulk guide (`get_epg_info`). Each stream held
 * one of the session's two request slots for its WHOLE download, so with both running the Movies and
 * Series category lists (`get_categories`) queued behind them until the IPTV page's 25 s deadline -
 * "Series never load" and Movies too. A long download must never take the last slot.
 */
class StalkerBulkStreamSlotTest {

    private var session: StalkerSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val release = CompletableDeferred<Unit>()

    @AfterTest
    fun tearDown() {
        release.complete(Unit)
        scope.cancel()
        session?.shutdown()
    }

    private fun action(url: String) = Regex("[?&]action=([^&]*)").find(url)?.groupValues?.get(1)

    private fun start(): StalkerSession {
        val get: suspend (String, Map<String, String>) -> String = { url, _ ->
            when (action(url)) {
                "handshake" -> """{"js":{"token":"T"}}"""
                "get_profile" -> """{"js":{"id":"1","status":0}}"""
                "get_categories" -> """{"js":[{"id":"7","title":"Action"}]}"""
                else -> """{"js":[]}"""
            }
        }
        // A bulk download that is still running: it has sent its first bytes (past the session's 512-byte
        // auth sniff, so they reach the caller) and keeps the connection open.
        val stream: suspend (String, Map<String, String>, (String) -> Unit) -> Unit = { _, _, onChunk ->
            onChunk("""{"js":[""" + " ".repeat(1_024))
            release.await()
            onChunk("""]}""")
        }
        return StalkerSession(
            XtreamAccount(
                id = "b294-slots", name = "My portal", baseUrl = "http://b294-slots.test", username = "", password = "",
                sourceType = "stalker", macAddress = "00:1A:79:58:B3:A7",
            ),
            get,
            stream,
        ).also { session = it }
    }

    @Test
    fun `category lists still load while the lineup and the guide are both downloading`() = runBlocking {
        val s = start()
        val lineupStarted = CompletableDeferred<Unit>()
        val guideStarted = CompletableDeferred<Unit>()
        scope.launch {
            s.requestStream(mapOf("type" to "itv", "action" to "get_all_channels"), onRestart = {}) { lineupStarted.complete(Unit) }
        }
        assertNotNull(withTimeoutOrNull(5_000) { lineupStarted.await() }, "the lineup download should start")
        scope.launch {
            s.requestStream(mapOf("type" to "itv", "action" to "get_epg_info"), onRestart = {}) { guideStarted.complete(Unit) }
        }
        // Old behaviour: the guide takes the second slot. Fixed: it waits for the lineup's (one download at a time).
        withTimeoutOrNull(500) { guideStarted.await() }

        val movies = withTimeoutOrNull(5_000) { s.request(mapOf("type" to "vod", "action" to "get_categories")) }
        assertNotNull(movies, "get_categories must not wait behind two running bulk downloads")
        val series = withTimeoutOrNull(5_000) { s.request(mapOf("type" to "series", "action" to "get_categories")) }
        assertNotNull(series, "a second category list must not wait either")

        // The guide still runs once the lineup finishes - it was queued, not dropped.
        release.complete(Unit)
        assertEquals(Unit, withTimeoutOrNull(5_000) { guideStarted.await() }, "the queued guide download must start after the lineup")
    }
}

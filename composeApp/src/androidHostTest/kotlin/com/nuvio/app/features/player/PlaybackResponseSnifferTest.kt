package com.nuvio.app.features.player

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 12-13: the ExoPlayer stack notes what the server answered (classes only) without an extra request and without
 * taking bytes from the player. Drives [PlayerPlaybackNetworking.streamRequestSetup], the setup the Media3 data
 * source uses.
 */
class PlaybackResponseSnifferTest {
    private val server = MockWebServer()
    private val page = "<html><head><title>Error</title></head><body>Stream not available</body></html>"

    @BeforeTest
    fun setUp() = PlaybackResponseLedger.shared.begin()

    @AfterTest
    fun tearDown() {
        server.shutdown()
        PlaybackResponseLedger.shared.begin()
    }

    private fun get(path: String): String {
        val (factory, headers) = PlayerPlaybackNetworking.streamRequestSetup(
            defaultHeaders = emptyMap(),
            originBoundHeaders = emptyMap(),
            useLongReadTimeout = false,
            retryConnectionFailures = false,
        )
        val request = Request.Builder().url(server.url(path)).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return factory.newCall(request).execute().use { it.body.string() }
    }

    @Test
    fun `an html page sent for a movie is noted and the player still reads all of it`() {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(page))
        server.start()

        val body = get("/movie/u/p/201.mp4")

        assertEquals(page, body, "the peek took nothing from the player")
        assertEquals(1, server.requestCount, "no extra request")
        assertEquals(
            mapOf("content_type_class" to "html", "body_class" to "html"),
            PlaybackResponseLedger.shared.factsAt(System.currentTimeMillis()),
        )
    }

    @Test
    fun `a redirect hop is not the answer`() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/real.mp4").setHeader("Content-Type", "text/html").setBody("<a>moved</a>"))
        server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(okio.Buffer().write(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".encodeToByteArray())))
        server.start()

        get("/movie/u/p/201.mp4")

        assertEquals(
            mapOf("content_type_class" to "video", "body_class" to "mp4"),
            PlaybackResponseLedger.shared.factsAt(System.currentTimeMillis()),
        )
    }
}

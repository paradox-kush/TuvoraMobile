package com.nuvio.app.features.recordings

import com.nuvio.app.features.recordings.api.KnownSizeDecision
import com.nuvio.app.features.recordings.api.RecordingProblem
import com.nuvio.app.features.recordings.api.SaveOutcome
import com.nuvio.app.features.recordings.api.SaveRequest
import com.nuvio.app.features.recordings.internal.AndroidRecordingSaver
import com.nuvio.app.features.recordings.internal.ResumeMeta
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer

class AndroidRecordingSaverTest {
    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private var online = true

    @BeforeTest
    fun setUp() {
        server = MockWebServer().also { it.start() }
        dir = Files.createTempDirectory("rec-saver").toFile()
        online = true
    }

    @AfterTest
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun req(vararg paths: String, resume: Long = 0, programmeMs: Long = 0, headers: Map<String, String> = emptyMap(), estimated: Long = 0, check: (suspend (Long) -> RecordingProblem?)? = null, known: (suspend (Long, Long) -> KnownSizeDecision)? = null) =
        SaveRequest(
            candidates = paths.map { server.url(it).toString() }, headers = headers,
            targetPath = File(dir, "show.ts").path, resumeFromBytes = resume, estimatedBytes = estimated, spaceCheck = check, onKnownTotal = known, programmeMs = programmeMs,
        )

    /** A `.part` left by an earlier try of [path]: its bytes plus the sidecar naming the link and validators it came from. */
    private fun partial(text: String, path: String, etag: String? = null, lastModified: String? = null) {
        val part = File(dir, "show.ts.part")
        part.writeText(text)
        ResumeMeta.write(part, server.url(path).toString(), etag, lastModified)
    }

    private fun saver() = AndroidRecordingSaver(isOnline = { online })
    private fun body(s: String) = MockResponse().setResponseCode(200).setBody(s)

    private val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg0.ts\n#EXT-X-ENDLIST\n"
    private fun hls(contentType: String = "application/vnd.apple.mpegurl") =
        MockResponse().setResponseCode(200).setHeader("Content-Type", contentType).setBody(playlist)

    private fun assertNothingKept() {
        assertTrue(!File(dir, "show.ts").exists(), "no recording file")
        assertTrue(!File(dir, "show.ts.part").exists(), "no partial")
        assertTrue(!File(dir, "show.ts.part.meta").exists(), "no sidecar")
    }

    @Test
    fun `a 404 then an hls playlist is unsupported and nothing is kept`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(hls())
        val got = saver().save(req("/a.ts", "/b.php")) { }
        val failed = got as SaveOutcome.Failed
        assertEquals(RecordingProblem.UNSUPPORTED_FORMAT, failed.problem)
        assertEquals(false, failed.offline)
        assertNothingKept()
    }

    @Test
    fun `a text plain body that starts with extm3u is an hls playlist too`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "text/plain").setBody(playlist))
        val got = saver().save(req("/a.php")) { }
        assertEquals(RecordingProblem.UNSUPPORTED_FORMAT, (got as SaveOutcome.Failed).problem)
        assertNothingKept()
    }

    @Test
    fun `a playlist with no content type at all is sniffed by its first bytes`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).removeHeader("Content-Type").setBody(playlist))
        val got = saver().save(req("/a.php")) { }
        assertEquals(RecordingProblem.UNSUPPORTED_FORMAT, (got as SaveOutcome.Failed).problem)
        assertNothingKept()
    }

    @Test
    fun `a playlist candidate is skipped and a later good file is saved`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(hls())
        server.enqueue(body("0123456789"))
        val got = saver().save(req("/a.ts", "/b.php", "/c.ts")) { }
        assertEquals(SaveOutcome.Done(10), got)
        assertEquals("0123456789", File(dir, "show.ts").readText())
        assertTrue(!File(dir, "show.ts.part").exists())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a playlist is rejected before the size check or any write`() = runBlocking {
        server.enqueue(hls())
        var asked = false
        val got = saver().save(req("/a.php", known = { _, _ -> asked = true; KnownSizeDecision.Continue })) { }
        assertEquals(RecordingProblem.UNSUPPORTED_FORMAT, (got as SaveOutcome.Failed).problem)
        assertTrue(!asked)
        assertNothingKept()
    }

    @Test
    fun `a small non-hls body for a long programme is not a recording`() = runBlocking {
        server.enqueue(body("<html>error page</html>"))
        val got = saver().save(req("/a.ts", programmeMs = 30 * 60_000L)) { }
        val failed = got as SaveOutcome.Failed
        assertEquals(RecordingProblem.NETWORK, failed.problem)
        assertNothingKept()
    }

    @Test
    fun `a small body for a short programme is still saved`() = runBlocking {
        server.enqueue(body("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", programmeMs = 30_000L)) { })
    }

    @Test
    fun `a transient failure next to a playlist keeps the failure retryable`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(hls())
        val got = saver().save(req("/a.ts", "/b.php")) { }
        assertEquals(RecordingProblem.NETWORK, (got as SaveOutcome.Failed).problem)
    }

    @Test
    fun `a plain download is renamed to the target`() = runBlocking {
        server.enqueue(body("0123456789"))
        val got = saver().save(req("/a.ts")) { }
        assertEquals(SaveOutcome.Done(10), got)
        assertEquals("0123456789", File(dir, "show.ts").readText())
        assertTrue(!File(dir, "show.ts.part").exists())
    }

    @Test
    fun `a declared size that will not fit is refused before any byte is written`() = runBlocking {
        server.enqueue(body("0123456789"))
        var seen: Pair<Long, Long>? = null
        val got = saver().save(req("/a.ts", known = { total, onDisk ->
            seen = total to onDisk
            KnownSizeDecision.Refuse(needBytes = total, freeBytes = 4L)
        })) { }
        assertEquals(10L to 0L, seen)
        val failed = got as SaveOutcome.Failed
        assertEquals(RecordingProblem.NO_SPACE, failed.problem)
        assertEquals(10L, failed.needBytes)
        assertEquals(4L, failed.freeBytes)
        assertTrue(!File(dir, "show.ts").exists(), "nothing was kept")
        assertEquals(0L, File(dir, "show.ts.part").length(), "no body byte reached the disk")
    }

    @Test
    fun `a declared size that fits downloads normally and a resume reports the bytes already held`() = runBlocking {
        partial("01234", "/a.ts", etag = "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-9/10").setBody("56789"))
        var seen: Pair<Long, Long>? = null
        val got = saver().save(req("/a.ts", resume = 5, known = { t, d -> seen = t to d; KnownSizeDecision.Continue })) { }
        assertEquals(SaveOutcome.Done(10), got)
        assertEquals(10L to 5L, seen, "total is the whole file, onDisk what the partial holds")
    }

    @Test
    fun `running out of space mid-save keeps the written bytes as a playable file named as the target`() = runBlocking {
        val big = ByteArray(20 * 1024 * 1024) { 7 }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(big)))
        val got = saver().save(req("/a.ts", check = { RecordingProblem.NO_SPACE })) { }
        val done = got as SaveOutcome.Done
        assertEquals(RecordingProblem.NO_SPACE, done.stoppedFor)
        assertTrue(done.bytes >= 16L * 1024 * 1024 && done.bytes < big.size, "stopped part-way: ${done.bytes}")
        assertEquals(done.bytes, File(dir, "show.ts").length())
        assertTrue(!File(dir, "show.ts.part").exists() && !File(dir, "show.ts.part.meta").exists(), "no partial left to clean up")
    }

    @Test
    fun `the channel headers are sent and none are invented`() = runBlocking {
        server.enqueue(body("x"))
        saver().save(req("/a.ts", headers = mapOf("User-Agent" to "ProviderUA/1.0"))) { }
        assertEquals("ProviderUA/1.0", server.takeRequest().getHeader("User-Agent"))
    }

    @Test
    fun `a partial file resumes with a range request when the server answers 206`() = runBlocking {
        partial("01234", "/a.ts", etag = "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-9/10").setBody("56789"))
        val got = saver().save(req("/a.ts", resume = 5)) { }
        assertEquals(SaveOutcome.Done(10), got)
        val sent = server.takeRequest()
        assertEquals("bytes=5-", sent.getHeader("Range"))
        assertEquals("\"v1\"", sent.getHeader("If-Range"), "the resume is conditional on the same bytes")
        assertEquals("0123456789", File(dir, "show.ts").readText())
    }

    @Test
    fun `a server that ignores the range restarts from zero`() = runBlocking {
        File(dir, "show.ts.part").writeText("01234")
        server.enqueue(body("0123456789"))
        val got = saver().save(req("/a.ts", resume = 5)) { }
        assertEquals(SaveOutcome.Done(10), got)
        assertEquals("0123456789", File(dir, "show.ts").readText())
    }

    @Test
    fun `a 416 on resume throws the partial away and starts again`() = runBlocking {
        partial("0123456789ABC", "/a.ts", etag = "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(416))
        server.enqueue(body("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", resume = 13)) { })
    }

    @Test
    fun `candidates are tried in order and a 4xx moves on`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(body("ok"))
        val got = saver().save(req("/a.ts", "/b.ts")) { }
        assertEquals(SaveOutcome.Done(2), got)
        assertEquals("/a.ts", server.takeRequest().path)
        assertEquals("/b.ts", server.takeRequest().path)
    }

    @Test
    fun `every candidate refused is PROVIDER_REFUSED and not offline`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(403))
        val got = saver().save(req("/a.ts", "/b.ts")) { } as SaveOutcome.Failed
        assertEquals(RecordingProblem.PROVIDER_REFUSED, got.problem)
        assertEquals(false, got.offline)
    }

    @Test
    fun `no network is reported offline and stops trying other links`() = runBlocking {
        online = false
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(body("never"))
        val got = saver().save(req("/a.ts", "/b.ts")) { } as SaveOutcome.Failed
        assertEquals(RecordingProblem.NETWORK, got.problem)
        assertEquals(true, got.offline)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a body shorter than its length is a failed save that keeps the partial`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Length", "10").setBody("0123").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val got = saver().save(req("/a.ts")) { } as SaveOutcome.Failed
        assertEquals(false, got.offline)
        assertTrue(File(dir, "show.ts.part").exists())
        assertTrue(!File(dir, "show.ts").exists())
    }

    @Test
    fun `an early clean end with no length and far below the estimate is a retryable stall not a finished save`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setChunkedBody("0123456789", 4))
        val got = saver().save(req("/a.ts", estimated = 2_000_000_000L)) { } as SaveOutcome.Failed
        assertEquals(RecordingProblem.STALLED, got.problem)
        assertTrue(File(dir, "show.ts.part").exists(), "the partial is kept for a resume")
        assertTrue(!File(dir, "show.ts").exists(), "a truncated stream is never presented as the recording")
    }

    @Test
    fun `the space check is asked every 16 MB and can stop the save`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(17 * 1024 * 1024))))
        var asked = 0
        val got = saver().save(req("/a.ts", check = { asked++; RecordingProblem.NO_SPACE })) { } as SaveOutcome.Done
        assertEquals(RecordingProblem.NO_SPACE, got.stoppedFor, "bytes were written, so they are kept (was Failed before the space-policy change)")
        assertEquals(1, asked)
    }

    @Test
    fun `cancelling aborts a read stalled on a body that never finishes`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("Content-Length", "100000")
                .setBody(Buffer().write(ByteArray(100_000))).throttleBody(1, 1, TimeUnit.HOURS),
        )
        val job = async(Dispatchers.Default) { saver().save(req("/a.ts")) { } }
        delay(700)
        val t0 = System.nanoTime()
        withTimeout(3_000) { job.cancelAndJoinQuietly() }
        val tookMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(tookMs < 1_000, "cancel must interrupt the blocked read, took $tookMs ms")
    }

    private suspend fun <T> kotlinx.coroutines.Deferred<T>.cancelAndJoinQuietly() {
        cancel()
        join()
    }

    @Test
    fun `a partial from a different link is not resumed`() = runBlocking {
        partial("01234", "/other.ts", etag = "\"v1\"")
        server.enqueue(body("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", resume = 5)) { })
        val sent = server.takeRequest()
        assertEquals(null, sent.getHeader("Range"), "never ask for a range of bytes that came from another URL")
        assertEquals("0123456789", File(dir, "show.ts").readText())
    }

    @Test
    fun `a partial with no recorded source is not resumed`() = runBlocking {
        File(dir, "show.ts.part").writeText("01234")
        server.enqueue(body("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", resume = 5)) { })
        assertEquals(null, server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `a 206 whose Content-Range starts elsewhere is never appended and restarts from zero`() = runBlocking {
        partial("01234", "/a.ts", etag = "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 3-9/10").setBody("3456789"))
        server.enqueue(body("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", resume = 5)) { })
        assertEquals("0123456789", File(dir, "show.ts").readText())
        server.takeRequest()
        assertEquals(null, server.takeRequest().getHeader("Range"), "the second request starts from zero")
    }

    @Test
    fun `a 200 to a conditional range replaces the partial because the file changed`() = runBlocking {
        partial("OLDOL", "/a.ts", etag = "\"v1\"")
        server.enqueue(MockResponse().setResponseCode(200).setHeader("ETag", "\"v2\"").setBody("0123456789"))
        assertEquals(SaveOutcome.Done(10), saver().save(req("/a.ts", resume = 5)) { })
        assertEquals("0123456789", File(dir, "show.ts").readText())
    }

    @Test
    fun `an interrupted save records its link and validators so the next try can resume`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("Content-Length", "10").setHeader("ETag", "\"v9\"")
                .setBody("0123456789").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val first = saver().save(req("/a.ts")) { } as SaveOutcome.Failed
        assertTrue(first.writtenBytes in 1..9, "a partial was kept")
        val meta = ResumeMeta.read(File(dir, "show.ts.part"))
        assertEquals(server.url("/a.ts").toString(), meta?.url)
        assertEquals("\"v9\"", meta?.etag)
    }

    // --- playlist DNS (RED on the old saver: it had no clientFor, so every recording used the base client) ---

    /** A client whose DNS knows only [known] names (all -> loopback); anything else is "blocked by the ISP". */
    private fun clientResolving(vararg known: String) = OkHttpClient.Builder().dns(object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> =
            if (hostname in known) listOf(java.net.InetAddress.getByName("127.0.0.1")) else throw java.net.UnknownHostException(hostname)
    }).build()

    private fun dnsReq(host: String, key: String?) = SaveRequest(
        candidates = listOf("http://$host:${server.port}/a.ts"), headers = emptyMap(),
        targetPath = File(dir, "show.ts").path, resumeFromBytes = 0, estimatedBytes = 0, channelKey = key,
    )

    private fun dnsSaver(base: OkHttpClient, doh: OkHttpClient) = AndroidRecordingSaver(
        isOnline = { online }, baseClient = base,
        clientFor = { key, b -> if (key == "cloudflare-channel") doh else b },
    )

    @Test
    fun `a recording for a DoH-only playlist is saved through the playlist DNS client`() = runBlocking {
        server.enqueue(body("0123456789"))
        val saver = dnsSaver(base = clientResolving(), doh = clientResolving("panel.test"))
        val got = saver.save(dnsReq("panel.test", "cloudflare-channel")) { }
        assertEquals(SaveOutcome.Done(10), got, "the DoH client resolves the panel host")
    }

    @Test
    fun `a recording for a System DNS playlist keeps the base client`() = runBlocking {
        val saver = dnsSaver(base = clientResolving(), doh = clientResolving("panel.test"))
        val got = saver.save(dnsReq("panel.test", "system-channel")) { }
        assertTrue(got is SaveOutcome.Failed, "system DNS cannot resolve it, as before")
        assertEquals(0, server.requestCount, "nothing reached the server")
    }

    @Test
    fun `a redirect during a DoH recording resolves through the same DoH client`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://cdn.test:${server.port}/b.ts"))
        server.enqueue(body("0123456789"))
        val saver = dnsSaver(base = clientResolving(), doh = clientResolving("panel.test", "cdn.test"))
        val got = saver.save(dnsReq("panel.test", "cloudflare-channel")) { }
        assertEquals(SaveOutcome.Done(10), got, "both hops use the DoH client")
        assertEquals(2, server.requestCount)
    }
}

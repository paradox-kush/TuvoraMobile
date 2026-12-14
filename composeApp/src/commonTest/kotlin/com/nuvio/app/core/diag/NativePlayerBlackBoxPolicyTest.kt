package com.nuvio.app.core.diag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-TV-R golden vectors. The TV twin (`com.nuvio.tv.core.diagnostics.NativePlayerBlackBoxPolicyTest`,
 * JUnit) carries the SAME vectors — change both together. kotlin.test order: assertEquals(expected, actual, message).
 * Secrets: user `alice`, password `s3cr3t`, token `TOKabc123`, host `provider.example.com`, IP `203.0.113.7`,
 * MAC `00:1A:79:12:34:56`.
 */
class NativePlayerBlackBoxPolicyTest {
    private val secrets = listOf(
        "alice", "s3cr3t", "TOKabc123", "provider.example.com", "example.com", "203.0.113.7",
        "00:1A:79:12:34:56", "cdn.provider.tv", "1234567", "98765432",
    )

    private fun assertNoSecret(value: String?) {
        if (value == null) return
        secrets.forEach { assertFalse(value.contains(it), "secret '$it' leaked in: $value") }
    }

    @Test
    fun `an FFmpeg assertion keeps only the library source file and line`() {
        assertEquals(
            "ffmpeg:fatal assert libavcodec/get_bits.h:123",
            NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 10, "Assertion n >= 0 && n < 32 failed at libavcodec/get_bits.h:123\n"),
            "expression dropped",
        )
        assertEquals(
            "ffmpeg:fatal assert libavcodec/hevc_refs.c:97",
            NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 10, "Assertion x failed at /home/builder/src/ffmpeg/libavcodec/hevc_refs.c:97"),
            "a build-machine path prefix is dropped",
        )
        assertEquals(
            "ffmpeg:fatal assert",
            NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 10, "Assertion x failed at src/other/foo.c:9"),
            "a non-library path is not kept",
        )
    }

    @Test
    fun `URLs with credentials and query are removed`() {
        val line = NativePlayerBlackBoxPolicy.sanitize(
            "stream",
            20,
            "Failed to open http://alice:s3cr3t@provider.example.com:8080/live/alice/s3cr3t/123456.ts?token=TOKabc123.",
        )
        assertEquals("stream:error Failed to open <url>", line, "url replaced")
        assertNoSecret(line)
    }

    @Test
    fun `a bare Xtream path an IP and a host are removed`() {
        val path = NativePlayerBlackBoxPolicy.sanitize(
            "ffmpeg/demuxer",
            30,
            "hls: keepalive request failed for '/live/alice/s3cr3t/1234567.ts' with error",
        )
        assertEquals("ffmpeg/demuxer:warn hls: keepalive request failed for <path> with error", path, "path replaced")
        val ip = NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 30, "tcp: Connection to tcp://203.0.113.7:8080 failed: Connection refused")
        assertEquals("ffmpeg:warn tcp: Connection to <url> failed: Connection refused", ip, "ip url replaced")
        val host = NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 30, "Failed to resolve hostname cdn.provider.tv: Unknown error")
        assertEquals("ffmpeg:warn Failed to resolve hostname <host>: Unknown error", host, "host replaced")
        val mixed = NativePlayerBlackBoxPolicy.sanitize(
            "ffmpeg",
            20,
            "password=s3cr3t user alice@example.com device 00:1A:79:12:34:56 id 98765432",
        )
        assertEquals("ffmpeg:error password=<v> user <redacted> device <ip> id <n>", mixed, "values masked")
        listOf(path, ip, host, mixed).forEach(::assertNoSecret)
    }

    @Test
    fun `a library source path in free text is kept`() {
        assertEquals(
            "ffmpeg:error <ip> fail; libavformat/hls.c:812 ok",
            NativePlayerBlackBoxPolicy.sanitize("ffmpeg", 20, "[fe80::1]:443 fail; libavformat/hls.c:812 ok"),
            "lib path kept",
        )
    }

    @Test
    fun `only errors and decode or demux warnings are kept`() {
        assertEquals(
            "vd:error Error while decoding frame (hardware decoding)!",
            NativePlayerBlackBoxPolicy.sanitize("vd", 20, "Error while decoding frame (hardware decoding)!"),
            "decoder error kept",
        )
        assertEquals(
            "ffmpeg/video:warn h264: decode_slice_header error",
            NativePlayerBlackBoxPolicy.sanitize("ffmpeg/video", 30, "h264: decode_slice_header error"),
            "decoder warn kept",
        )
        assertNull(NativePlayerBlackBoxPolicy.sanitize("cplayer", 30, "something"), "warn from another module dropped")
        assertNull(NativePlayerBlackBoxPolicy.sanitize("vd", 40, "Using hardware decoding"), "info dropped")
        assertEquals("other:error x", NativePlayerBlackBoxPolicy.sanitize("WeIrd Prefix!", 20, "x"), "odd prefix closed")
    }

    @Test
    fun `kept text is at most sixty characters`() {
        val line = NativePlayerBlackBoxPolicy.sanitize("vd", 20, "x".repeat(500))
        assertEquals("vd:error " + "x".repeat(NativePlayerBlackBoxPolicy.MAX_TEXT), line, "body capped")
    }

    @Test
    fun `the ring keeps the last eight lines and folds repeats`() {
        val ring = NativePlayerBlackBoxPolicy.Ring()
        (1..10).forEach { ring.add("line $it") }
        ring.add("line 10")
        ring.add("line 10")
        val entries = ring.snapshot()
        assertEquals(8, entries.size, "bounded")
        assertEquals("line 3", entries.first().line, "oldest dropped")
        assertEquals(NativePlayerBlackBoxPolicy.Entry("line 10", 3), entries.last(), "repeat folded")
    }

    @Test
    fun `the blob round-trips`() {
        val entries = listOf(
            NativePlayerBlackBoxPolicy.Entry("vd:error Error while decoding frame!", 2),
            NativePlayerBlackBoxPolicy.Entry("ffmpeg:fatal assert libavcodec/hevc_refs.c:97"),
        )
        val parsed = NativePlayerBlackBoxPolicy.parse(NativePlayerBlackBoxPolicy.serialize(1_700_000_000_000L, entries))
        assertEquals(NativePlayerBlackBoxPolicy.Snapshot(1_700_000_000_000L, entries), parsed, "round trip")
        assertNotNull(parsed)
        assertEquals(
            listOf("vd:error Error while decoding frame! (x2)", "ffmpeg:fatal assert libavcodec/hevc_refs.c:97"),
            NativePlayerBlackBoxPolicy.contextLines(parsed),
            "context lines",
        )
        assertNull(NativePlayerBlackBoxPolicy.parse("not a box"), "garbage")
    }

    @Test
    fun `the box attaches only when written in the two minutes before the crash`() {
        val crash = 1_700_000_120_000L
        assertTrue(NativePlayerBlackBoxPolicy.attachTo(crash, crash - 1_000), "written 1 s before")
        assertTrue(NativePlayerBlackBoxPolicy.attachTo(crash, crash - 120_000), "written 120 s before")
        assertFalse(NativePlayerBlackBoxPolicy.attachTo(crash, crash - 121_000), "written 121 s before")
        assertFalse(NativePlayerBlackBoxPolicy.attachTo(crash, crash + 60_000), "written after the crash (a later run)")
    }

    @Test
    fun `the write limiter allows twenty writes a second`() {
        val limiter = NativePlayerBlackBoxPolicy.WriteLimiter()
        val granted = (0 until 25).count { limiter.tryAcquire(1_000L + it) }
        assertEquals(20, granted, "capped in the window")
        assertTrue(limiter.tryAcquire(2_000L), "next window")
    }

    @Test
    fun `facts are closed codes`() {
        val facts = NativePlayerFacts(
            surface = NativePlayerFacts.surfaceOf(true),
            hwdec = NativePlayerFacts.hwdecOf("mediacodec,mediacodec-copy"),
            videoCodec = NativePlayerFacts.videoCodecOf("HEVC (High Efficiency Video Coding)"),
            container = NativePlayerFacts.containerOfUrl("http://provider.example.com/live/alice/s3cr3t/1.ts?x=1"),
            heightBucket = NativePlayerFacts.heightBucketOf(2160),
            sourceType = NativePlayerFacts.sourceTypeOf("XTREAM"),
        )
        assertEquals(
            mapOf(
                "engine" to "libmpv", "surface" to "live", "hwdec" to "mediacodec", "video_codec" to "hevc",
                "container" to "ts", "height_bucket" to "2160", "source_type" to "xtream",
            ),
            facts.toContext(),
            "context",
        )
        assertEquals("h264", NativePlayerFacts.videoCodecOf("H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10"), "h264 description")
        assertEquals("other", NativePlayerFacts.videoCodecOf("provider.example.com"), "unknown codec")
        assertEquals("iptv", NativePlayerFacts.sourceTypeOfContentId("xtream:abc|alice:live:1"), "iptv id")
        assertEquals("addon", NativePlayerFacts.sourceTypeOfContentId("tt0111161"), "addon id")
        assertEquals("other", NativePlayerFacts.sourceTypeOf("provider.example.com"), "free source text")
    }
}

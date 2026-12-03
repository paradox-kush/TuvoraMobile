package com.nuvio.app.features.livetv

import com.nuvio.app.features.livetv.StreamQualityProbePolicy.Decision
import com.nuvio.app.features.livetv.StreamQualityProbePolicy.Refusal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F61 / S3a. kotlin.test argument order: assertEquals(expected, actual, message). */
class StreamQualityClassifierTest {
    private fun label(w: Int?, h: Int?, fps: Float? = null) = StreamQualityClassifier.classify(w, h, fps)?.label

    @Test
    fun `common broadcast sizes map to the class people name them by`() {
        assertEquals("SD", label(720, 576), "PAL SD")
        assertEquals("SD", label(720, 480), "NTSC SD")
        assertEquals("HD", label(1280, 720), "720p")
        assertEquals("FHD", label(1920, 1080), "1080p")
        assertEquals("4K", label(3840, 2160), "UHD")
    }

    @Test
    fun `anamorphic 1440x1080 sports feeds are FHD by height`() {
        assertEquals("FHD", label(1440, 1080), "HDV-style FHD feed")
        assertEquals("HD", label(960, 720), "anamorphic 720p")
    }

    @Test
    fun `letterboxed scope video is classed by its width`() {
        assertEquals("FHD", label(1920, 804), "2.39:1 1080p")
        assertEquals("4K", label(3840, 1600), "2.4:1 UHD")
    }

    @Test
    fun `portrait video is classed like its landscape twin`() {
        assertEquals("FHD", label(1080, 1920), "portrait 1080p")
    }

    @Test
    fun `fps badge only for 50 and 60 family rates`() {
        assertEquals("FHD 50", label(1920, 1080, 50f), "50 fps")
        assertEquals("FHD 50", label(1920, 1080, 49.95f), "49.95 rounds to 50")
        assertEquals("FHD 60", label(1920, 1080, 59.94f), "59.94 reads as 60")
        assertEquals("FHD", label(1920, 1080, 25f), "25 fps has no fps badge")
        assertEquals("FHD", label(1920, 1080, 29.97f), "29.97 has no fps badge")
        assertEquals("FHD", label(1920, 1080, 1000f), "a demuxer's absurd guess is dropped")
        assertEquals("FHD", label(1920, 1080, Float.NaN), "NaN is unknown")
    }

    @Test
    fun `height alone classes the picture when the engine gives no width`() {
        assertEquals("FHD 50", label(null, 1080, 50f), "Apple TV decode-health read")
        assertEquals("HD", label(null, 720), "720 lines")
        assertEquals("SD", label(null, 576), "576 lines")
        assertEquals("4K", label(null, 2160), "2160 lines")
    }

    @Test
    fun `unknown or nonsense sizes give no badge`() {
        assertNull(label(1920, null), "no height")
        assertNull(label(1920, 0), "zero height")
        assertNull(label(-1, -1), "negative")
        assertNull(label(100_000, 1080), "absurd width")
    }

    @Test
    fun `hls master picks the best variant with its frame rate`() {
        val master = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",FRAME-RATE=25.000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=7800000,CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=50.000
            high/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3500000,RESOLUTION=1280x720,FRAME-RATE=50.000
            mid/index.m3u8
        """.trimIndent()
        assertEquals("FHD 50", StreamQualityClassifier.fromHlsMaster(master)?.label, "top rung")
    }

    @Test
    fun `quoted attribute values with commas do not break parsing`() {
        val attrs = StreamQualityClassifier.parseAttributes("""CODECS="avc1.640028,mp4a.40.2",RESOLUTION=1920x1080,NAME="a, b"""")
        assertEquals("1920x1080", attrs["RESOLUTION"], "resolution after a quoted list")
        assertEquals("a, b", attrs["NAME"], "quoted value kept whole")
    }

    @Test
    fun `media playlists and ladders without a resolution give nothing`() {
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts\n"
        assertNull(StreamQualityClassifier.fromHlsMaster(media), "media playlist")
        assertNull(StreamQualityClassifier.fromHlsMaster("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\na.m3u8\n"), "no RESOLUTION")
        assertNull(StreamQualityClassifier.fromHlsMaster("<html>blocked</html>"), "not a playlist")
    }
}

class StreamQualityCachePolicyTest {
    private val day = 24L * 60 * 60 * 1000
    private val fhd50 = StreamQuality(StreamResolutionClass.FHD, 50)

    private fun stored(q: StreamQuality, at: Long, src: StreamQualitySource = StreamQualitySource.PLAYED) =
        StoredStreamQuality("c", q.resolution.name, q.highFrameRate, at, src.name)

    @Test
    fun `an unchanged observation does not rewrite within a week`() {
        assertFalse(StreamQualityCachePolicy.shouldWrite(stored(fhd50, 0), fhd50, StreamQualitySource.PLAYED, 3 * day), "every zap re-observes")
        assertTrue(StreamQualityCachePolicy.shouldWrite(stored(fhd50, 0), fhd50, StreamQualitySource.PLAYED, 8 * day), "refreshes weekly")
    }

    @Test
    fun `a changed quality or source always writes`() {
        val hd = StreamQuality(StreamResolutionClass.HD)
        assertTrue(StreamQualityCachePolicy.shouldWrite(stored(fhd50, 0), hd, StreamQualitySource.PLAYED, 1), "quality changed")
        assertTrue(StreamQualityCachePolicy.shouldWrite(stored(fhd50, 0, StreamQualitySource.CHECKED), fhd50, StreamQualitySource.PLAYED, 1), "measured replaces declared")
        assertTrue(StreamQualityCachePolicy.shouldWrite(null, hd, StreamQualitySource.PLAYED, 1), "first observation")
    }

    @Test
    fun `entries expire after thirty days and the list is capped`() {
        assertTrue(StreamQualityCachePolicy.isFresh(0, 29 * day), "29 days")
        assertFalse(StreamQualityCachePolicy.isFresh(0, 31 * day), "31 days")
        val many = (0 until StreamQualityCachePolicy.MAX_ENTRIES + 50).map {
            StoredStreamQuality("c$it", "FHD", null, at = 100L + it)
        }
        val kept = StreamQualityCachePolicy.prune(many, nowMs = 10_000)
        assertEquals(StreamQualityCachePolicy.MAX_ENTRIES, kept.size, "capped")
        assertFalse(kept.any { it.id == "c0" }, "oldest dropped first")
    }
}

class StreamQualityMemoryTest {
    private var now = 1_000L
    private var saved: String? = null
    private var writes = 0
    private fun memory(initial: String? = saved) = StreamQualityMemory(
        load = { initial },
        save = { saved = it; writes++ },
        nowMs = { now },
    )

    @Test
    fun `a played quality is published and survives a restart`() {
        val first = memory()
        first.record("ch1", StreamQuality(StreamResolutionClass.FHD, 50), StreamQualitySource.PLAYED)
        assertEquals("FHD 50", first.badges.value["ch1"]?.label, "published")
        assertEquals("FHD 50", memory(saved).qualityOf("ch1")?.label, "reloaded from storage")
    }

    @Test
    fun `re-observing the same quality does not write again`() {
        val m = memory()
        m.record("ch1", StreamQuality(StreamResolutionClass.HD), StreamQualitySource.PLAYED)
        now += 60_000
        m.record("ch1", StreamQuality(StreamResolutionClass.HD), StreamQualitySource.PLAYED)
        assertEquals(1, writes, "one write for two identical tunes")
    }

    @Test
    fun `corrupt storage reads as nothing learned`() {
        assertTrue(memory("{not json").badges.value.isEmpty(), "corrupt blob")
        val unknownClass = """[{"id":"x","res":"8K","at":1000}]"""
        assertNull(memory(unknownClass).qualityOf("x"), "a class from a newer build")
    }

    @Test
    fun `an expired badge is hidden`() {
        val m = memory()
        m.record("ch1", StreamQuality(StreamResolutionClass.UHD_4K), StreamQualitySource.CHECKED)
        now += StreamQualityCachePolicy.TTL_MS + 1
        assertNull(memory(saved).qualityOf("ch1"), "stale 4K is not shown")
    }
}

class StreamQualityTuneLearnerTest {
    private val fhd = StreamQuality(StreamResolutionClass.FHD)
    private val fhd50 = StreamQuality(StreamResolutionClass.FHD, 50)

    @Test
    fun `nothing is read before the first frame settles`() {
        val learner = StreamQualityTuneLearner()
        var reads = 0
        assertNull(learner.onSnapshot("a", started = false, nowMs = 0) { reads++; fhd50 }, "not started")
        assertNull(learner.onSnapshot("a", started = true, nowMs = 1_000) { reads++; fhd50 }, "first frame")
        assertNull(learner.onSnapshot("a", started = true, nowMs = 3_500) { reads++; fhd50 }, "still settling")
        assertEquals(0, reads, "engine never read while settling")
        assertEquals(fhd50, learner.onSnapshot("a", started = true, nowMs = 4_000) { reads++; fhd50 }, "settled")
        assertNull(learner.onSnapshot("a", started = true, nowMs = 9_000) { reads++; fhd50 }, "once per tune")
        assertEquals(1, reads, "one read in total")
    }

    @Test
    fun `a size without a rate waits for the rate while samples remain`() {
        val learner = StreamQualityTuneLearner(settleMs = 0, sampleEveryMs = 1_000, maxSamples = 3)
        assertNull(learner.onSnapshot("a", true, 0) { fhd }, "size only, keep sampling")
        assertNull(learner.onSnapshot("a", true, 500) { fhd50 }, "not due yet")
        assertEquals(fhd50, learner.onSnapshot("a", true, 1_000) { fhd50 }, "rate arrived")
    }

    @Test
    fun `a size that never gets a rate is recorded after the last sample`() {
        val learner = StreamQualityTuneLearner(settleMs = 0, sampleEveryMs = 0, maxSamples = 2)
        assertNull(learner.onSnapshot("a", true, 0) { fhd }, "first sample")
        assertEquals(fhd, learner.onSnapshot("a", true, 1) { fhd }, "gave up waiting for a rate")
    }

    @Test
    fun `zapping resets so the old channel is never filed under the new one`() {
        val learner = StreamQualityTuneLearner(settleMs = 3_000)
        assertNull(learner.onSnapshot("a", true, 0) { fhd50 }, "channel a first frame")
        // Zap to b: the old stream still reports "started" for a moment, then the new one buffers.
        assertNull(learner.onSnapshot("b", true, 2_000) { fhd50 }, "b, stale started")
        assertNull(learner.onSnapshot("b", false, 2_500) { fhd50 }, "b buffering resets the window")
        assertNull(learner.onSnapshot("b", true, 3_000) { fhd }, "b first frame")
        assertNull(learner.onSnapshot("b", true, 5_500) { fhd }, "b still settling")
    }

    @Test
    fun `a throwing engine read is treated as unknown`() {
        val learner = StreamQualityTuneLearner(settleMs = 0, sampleEveryMs = 0, maxSamples = 1)
        assertNull(learner.onSnapshot("a", true, 0) { error("engine gone") }, "no crash and no badge")
    }
}

class StreamQualityProbePolicyTest {
    private fun gate(
        type: String,
        playing: Boolean = false,
        last: Long? = null,
        recent: List<Long> = emptyList(),
        now: Long = 1_000_000,
    ) = StreamQualityProbePolicy.beforeResolve(type, playing, last, recent, now)

    @Test
    fun `stalker and xtream are never probed`() {
        assertEquals(Decision.LearnOnPlay(Refusal.SINGLE_USE_SOURCE), gate("stalker"), "single-use create_link")
        assertEquals(Decision.LearnOnPlay(Refusal.CONNECTION_LIMITED_SOURCE), gate("xtream"), "connection-counted panel")
        assertEquals(Decision.LearnOnPlay(Refusal.UNKNOWN_SOURCE), gate("unknown"), "unknown type")
    }

    @Test
    fun `the playing channel is measured by the player not probed`() {
        assertEquals(Decision.LearnOnPlay(Refusal.PLAYING_NOW), gate("m3u_url", playing = true), "playing now")
    }

    @Test
    fun `m3u channels pass the source gate unless asked too often`() {
        assertNull(gate("m3u_url"), "m3u url")
        assertNull(gate("m3u_file"), "m3u file")
        assertEquals(Decision.LearnOnPlay(Refusal.TOO_SOON), gate("m3u_url", last = 1_000_000 - 60_000), "same channel a minute ago")
        assertNull(gate("m3u_url", last = 1_000_000 - StreamQualityProbePolicy.CHANNEL_COOLDOWN_MS), "cooldown over")
        val three = listOf(999_000L, 998_000L, 997_000L)
        assertEquals(Decision.LearnOnPlay(Refusal.TOO_SOON), gate("m3u_url", recent = three), "three probes this minute")
        assertNull(gate("m3u_url", recent = listOf(900_000L, 899_000L, 898_000L)), "old probes do not count")
    }

    @Test
    fun `only a plain hls playlist url is fetched`() {
        assertEquals(Decision.Probe, StreamQualityProbePolicy.forUrl("https://cdn.example.com/live/sport1/master.m3u8?token=x", false), "hls")
        assertEquals(Decision.LearnOnPlay(Refusal.NOT_A_PLAYLIST), StreamQualityProbePolicy.forUrl("http://cdn.example.com/sport1.ts", false), "raw ts")
        assertEquals(Decision.LearnOnPlay(Refusal.NOT_A_PLAYLIST), StreamQualityProbePolicy.forUrl("rtmp://cdn.example.com/a.m3u8", false), "not http")
        assertEquals(Decision.LearnOnPlay(Refusal.SINGLE_USE_SOURCE), StreamQualityProbePolicy.forUrl("https://cdn.example.com/a.m3u8", true), "single use")
    }

    @Test
    fun `panel-shaped urls inside an m3u are not fetched`() {
        assertEquals(
            Decision.LearnOnPlay(Refusal.CONNECTION_LIMITED_SOURCE),
            StreamQualityProbePolicy.forUrl("http://panel.example:8080/live/user/pass/1234.m3u8", false),
            "xtream live path",
        )
        assertEquals(
            Decision.LearnOnPlay(Refusal.CONNECTION_LIMITED_SOURCE),
            StreamQualityProbePolicy.forUrl("http://panel.example:8080/user/pass/1234.m3u8", false),
            "xtream short path",
        )
    }

    @Test
    fun `the ledger forgets probes outside the window`() {
        val ledger = StreamQualityProbeLedger()
        ledger.note("a", 0)
        ledger.note("b", 30_000)
        assertEquals(listOf(30_000L), ledger.recent(StreamQualityProbePolicy.GLOBAL_WINDOW_MS + 1), "first probe aged out")
        assertEquals(0L, ledger.lastProbeAt("a"), "per-channel time kept for the cooldown")
    }
}

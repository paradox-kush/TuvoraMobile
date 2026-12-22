package com.nuvio.app.core.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LiveStallWatchTest {
    private val watch = LiveStallWatch()
    private var now = 1_000L

    /** Plays [ms] of healthy video in 250 ms samples (the engines' poll cadence). */
    private fun play(ms: Long) {
        val end = now + ms
        while (now < end) {
            now += 250L
            assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = true, playheadAdvanced = true))
        }
    }

    /** [ms] of samples where nothing moves; returns the last verdict. */
    private fun freeze(ms: Long, audioMoves: Boolean = false): LiveStallWatch.Verdict {
        var verdict: LiveStallWatch.Verdict = LiveStallWatch.Verdict.Healthy
        val end = now + ms
        while (now < end) {
            now += 250L
            verdict = watch.onSample(now, true, videoAdvanced = false, playheadAdvanced = audioMoves)
        }
        return verdict
    }

    @Test
    fun `a frozen picture is shown within three seconds - B315 P4-T3b`() {
        play(10_000L)
        assertEquals(LiveStallWatch.Verdict.Healthy, freeze(1_750L), "a sub-2 s hiccup is not shown")
        val shown = freeze(500L)
        assertIs<LiveStallWatch.Verdict.Stalled>(shown)
        assertTrue(shown.stalledForMs <= 3_000L)
    }

    @Test
    fun `the stall clears on the first sample where the picture moves - UX396 UX326`() {
        play(10_000L)
        assertIs<LiveStallWatch.Verdict.Stalled>(freeze(4_000L))
        now += 250L
        assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = true, playheadAdvanced = true))
    }

    @Test
    fun `a dead provider reaches Failed within ninety seconds - B309`() {
        play(30_000L)
        val stallStart = now
        var verdict: LiveStallWatch.Verdict = LiveStallWatch.Verdict.Healthy
        while (verdict != LiveStallWatch.Verdict.Failed && now - stallStart < 200_000L) {
            verdict = freeze(250L)
        }
        assertEquals(LiveStallWatch.Verdict.Failed, verdict)
        val tookMs = now - stallStart
        assertTrue(tookMs in LiveStallWatch.FAIL_AFTER_MS..90_000L, "took $tookMs ms")
    }

    @Test
    fun `a stream that dies five seconds after every reconnect still reaches Failed - B272`() {
        play(30_000L)
        val first = now
        var verdict: LiveStallWatch.Verdict = LiveStallWatch.Verdict.Healthy
        while (verdict != LiveStallWatch.Verdict.Failed && now - first < 300_000L) {
            // ~10 s of reconnect with nothing on screen, then 5 s of picture that dies again.
            verdict = freeze(10_000L)
            if (verdict == LiveStallWatch.Verdict.Failed) break
            play(5_000L)
        }
        assertEquals(LiveStallWatch.Verdict.Failed, verdict)
        assertTrue(now - first <= 90_000L, "took ${now - first} ms (was ~217 s on TV 1.24.0)")
    }

    @Test
    fun `a flaky channel that plays long enough between drops never fails`() {
        play(10_000L)
        repeat(10) {
            assertIs<LiveStallWatch.Verdict.Stalled>(freeze(8_000L))
            play(LiveStallWatch.SUSTAINED_PLAYBACK_MS + 1_000L)
        }
        assertTrue(!watch.hasFailed)
    }

    @Test
    fun `Failed is sticky until a zap or Retry resets the watch`() {
        play(10_000L)
        assertEquals(LiveStallWatch.Verdict.Failed, freeze(LiveStallWatch.FAIL_AFTER_MS + 3_000L))
        now += 250L
        assertEquals(LiveStallWatch.Verdict.Failed, watch.onSample(now, true, videoAdvanced = true, playheadAdvanced = true))
        watch.reset()
        now += 250L
        assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = true, playheadAdvanced = true))
    }

    @Test
    fun `a video-only freeze is shown but never failed while the audio plays`() {
        play(10_000L)
        val verdict = freeze(LiveStallWatch.FAIL_AFTER_MS * 2, audioMoves = true)
        assertIs<LiveStallWatch.Verdict.Stalled>(verdict)
        assertTrue(verdict.pictureOnly)
    }

    @Test
    fun `a still cover image on radio is judged by the audio not the picture`() {
        // The video counter moves once (the cover) and never again; the audio plays on.
        now += 250L
        watch.onSample(now, true, videoAdvanced = true, playheadAdvanced = true)
        repeat(400) {
            now += 250L
            assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = false, playheadAdvanced = true))
        }
    }

    @Test
    fun `a viewer pause is never a stall`() {
        play(10_000L)
        repeat(400) {
            now += 250L
            assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, false, videoAdvanced = false, playheadAdvanced = false))
        }
        now += 250L
        assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = false, playheadAdvanced = false))
    }

    @Test
    fun `the open is not judged here - nothing before the first frame`() {
        repeat(400) {
            now += 250L
            assertEquals(LiveStallWatch.Verdict.Healthy, watch.onSample(now, true, videoAdvanced = false, playheadAdvanced = false))
        }
    }

    @Test
    fun `ticks with no engine samples keep the incident clock running`() {
        play(10_000L)
        assertIs<LiveStallWatch.Verdict.Stalled>(freeze(3_000L))
        // The engine is torn down for a re-mint: only the surface's ticks arrive.
        var verdict: LiveStallWatch.Verdict = LiveStallWatch.Verdict.Healthy
        repeat(70) {
            now += 1_000L
            verdict = watch.onTick(now)
        }
        assertEquals(LiveStallWatch.Verdict.Failed, verdict)
    }

    @Test
    fun `time away from the app is not a stall - 6CGW8YVP`() {
        play(30_000L)
        // Backgrounded: the engine is paused, then Android freezes the process, so no sample arrives for two hours.
        now += 250L
        watch.onSample(now, false, videoAdvanced = false, playheadAdvanced = false)
        now += 2 * 60 * 60_000L
        assertTrue(watch.onSample(now, true, videoAdvanced = false, playheadAdvanced = false) != LiveStallWatch.Verdict.Failed)
        // Back on screen, a provider that never answers still ends in Failed + Retry.
        val backAt = now
        var verdict: LiveStallWatch.Verdict = LiveStallWatch.Verdict.Healthy
        while (verdict != LiveStallWatch.Verdict.Failed && now - backAt < 200_000L) verdict = freeze(250L)
        assertTrue(now - backAt in 50_000L..90_000L, "took ${now - backAt} ms")
    }

    @Test
    fun `leaving while the picture is stalled keeps only the time the viewer watched it`() {
        play(30_000L)
        assertIs<LiveStallWatch.Verdict.Stalled>(freeze(10_000L))
        now += 2 * 60 * 60_000L
        val back = watch.onTick(now)
        assertIs<LiveStallWatch.Verdict.Stalled>(back)
        assertTrue(back.incidentAgeMs <= 16_000L, "incident ${back.incidentAgeMs} ms")
    }

    @Test
    fun `a pause after a hiccup does not spend the reconnect budget - 6CGW8YVP`() {
        for (afterMs in listOf(6_000L, 120_000L)) {
            watch.reset()
            play(30_000L)
            freeze(4_000L)
            play(5_000L) // Playing again, but not yet long enough to close the incident.
            val resumeAt = now + afterMs
            while (now < resumeAt) { // Backgrounded but not frozen: the paused engine keeps reporting.
                now += 500L
                watch.onSample(now, false, videoAdvanced = false, playheadAdvanced = false)
            }
            val back = freeze(55_000L - 4_000L - 5_000L - 5_000L)
            assertIs<LiveStallWatch.Verdict.Stalled>(back, "$afterMs ms")
        }
    }
}

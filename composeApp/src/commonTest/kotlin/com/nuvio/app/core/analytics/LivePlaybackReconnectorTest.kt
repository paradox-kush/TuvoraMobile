package com.nuvio.app.core.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LivePlaybackReconnectorTest {
    private val reporter = LivePlaybackFreezeReporter(capture = { _, _ -> })
    private val reconnector = LivePlaybackReconnector(reporter)
    private var reconnects = 0

    private fun frozen(nowMs: Long) = reconnector.onFrozen(
        nowMs = nowMs,
        kind = LivePlaybackFreezePolicy.Kind.ENDED,
        reconnect = { reconnects++ },
    )

    @Test
    fun `gives up after five reconnects that never rendered and then stays quiet`() {
        // 2026-11-04: the provider closed the stream and every rebuild ended within a second.
        var now = 1_000L
        repeat(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK) {
            now += 60_000L
            assertTrue(frozen(now), "attempt ${it + 1} should reconnect")
        }
        assertEquals(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK, reconnects)
        assertFalse(reconnector.hasGivenUp)

        now += 60_000L
        assertFalse(frozen(now))
        assertTrue(reconnector.hasGivenUp)

        now += 60_000L
        assertFalse(frozen(now), "Failed is terminal: no timer-driven retry")
        assertEquals(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK, reconnects)
    }

    @Test
    fun `a rendered frame between drops resets the streak so a flaky channel never gives up`() {
        var now = 1_000L
        repeat(20) {
            now += 60_000L
            assertTrue(frozen(now))
            reconnector.onPlaybackConfirmed()
        }
        assertFalse(reconnector.hasGivenUp)
        assertEquals(20, reconnects)
    }

    @Test
    fun `playback resuming after give up re-opens the ladder`() {
        var now = 1_000L
        repeat(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK + 1) { now += 60_000L; frozen(now) }
        assertTrue(reconnector.hasGivenUp)
        reconnector.onPlaybackConfirmed()
        assertFalse(reconnector.hasGivenUp)
        now += 60_000L
        assertTrue(frozen(now))
    }

    // --- When the ladder starts over (skill 02 2.1: per stream identity, never per URL) ---

    private fun giveUp(startMs: Long): Long {
        var now = startMs
        repeat(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK + 1) { now += 60_000L; frozen(now) }
        assertTrue(reconnector.hasGivenUp)
        return now
    }

    @Test
    fun `a user Retry after give up starts a fresh ladder`() {
        // The Failed screen's Retry used to leave gaveUp set: a retried stream that stalled again got
        // no reconnect and no new Failed state, so the screen sat on a spinner.
        reconnector.onPlaybackArmed("xtream:a:live:1")
        val now = giveUp(1_000L)
        reconnector.onUserRetry()
        assertFalse(reconnector.hasGivenUp)
        val before = reconnects
        assertTrue(frozen(now + 100L), "the first attempt of a fresh ladder is immediate")
        assertEquals(before + 1, reconnects)
    }

    @Test
    fun `a user Retry still ends in Failed when the provider stays dead`() {
        reconnector.onPlaybackArmed("xtream:a:live:1")
        var now = giveUp(1_000L)
        reconnector.onUserRetry()
        now = giveUp(now)
        assertTrue(reconnector.hasGivenUp, "a Retry gets one more bounded ladder, not an endless one")
    }

    @Test
    fun `a fresh link on the same channel does not reset the ladder`() {
        // The full player re-arms the watcher whenever the URL changes, which a Stalker re-mint does
        // every time. Re-arming the same channel must keep the attempt count, so the backoff holds.
        reconnector.onPlaybackArmed("xtream:a:live:1")
        assertTrue(frozen(10_000L))
        reconnector.onPlaybackArmed("xtream:a:live:1")
        assertFalse(frozen(10_100L), "attempt 2 waits out its backoff after a re-mint")
        assertEquals(1, reconnects)
    }

    @Test
    fun `a different channel arms a fresh ladder`() {
        reconnector.onPlaybackArmed("xtream:a:live:1")
        val now = giveUp(1_000L)
        reconnector.onPlaybackArmed("xtream:a:live:2")
        assertFalse(reconnector.hasGivenUp)
        assertTrue(frozen(now + 100L))
    }

    @Test
    fun `zapping away and back to a channel starts a fresh ladder`() {
        reconnector.onPlaybackArmed("xtream:a:live:1")
        assertTrue(frozen(10_000L))
        reconnector.onChannelChanged()
        reconnector.onChannelChanged()
        reconnector.onPlaybackArmed("xtream:a:live:1")
        assertTrue(frozen(10_100L), "a new tune of the same channel is not the old ladder")
    }

    @Test
    fun `the automatic reconnect never resets the ladder`() {
        reconnector.onPlaybackArmed("xtream:a:live:1")
        val now = giveUp(1_000L)
        assertFalse(frozen(now + 60_000L))
        assertTrue(reconnector.hasGivenUp)
    }

    @Test
    fun `a connection limit never reconnects even when its status arrives after the first drop`() {
        // 2026-11-18 device pass: a refused open (HTTP 458) was re-asked 4 more times, each grabbing a provider slot.
        // The first failure may read status-less (the log line can trail the end), so one reconnect is tolerated;
        // the moment ANY failure names a connection cap the ladder stops at once.
        reconnector.noteFailure("loading failed")
        assertTrue(frozen(1_000L), "a status-less end is still worth one ask")
        reconnector.noteFailure("Your provider allows fewer connections than you are using.\n\nHTTP 458 [loading failed]")
        assertFalse(frozen(100_000L), "458 revealed: no second request")
        assertTrue(reconnector.hasGivenUp, "the surface shows the terminal error + Retry")
        assertEquals(1, reconnects)
        assertEquals(null, reconnector.status.value, "no reconnecting line under the error")
    }

    @Test
    fun `429 456 458 and 509 are never reconnected on a timer`() {
        for (status in listOf(429, 456, 458, 509)) {
            val r = LivePlaybackReconnector(LivePlaybackFreezeReporter(capture = { _, _ -> }))
            var calls = 0
            r.noteFailure("HTTP $status")
            assertFalse(
                r.onFrozen(1_000L, LivePlaybackFreezePolicy.Kind.ENDED, reconnect = { calls++ }),
                "HTTP $status must not reconnect",
            )
            assertEquals(0, calls, "HTTP $status made a request")
            assertTrue(r.hasGivenUp, "HTTP $status is terminal")
        }
    }

    @Test
    fun `a provider 503 still gets the bounded reconnect ladder`() {
        reconnector.noteFailure("HTTP 503 Service Unavailable")
        var now = 1_000L
        repeat(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK) {
            now += 60_000L
            assertTrue(frozen(now), "503 attempt ${it + 1}")
        }
        assertEquals(LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK, reconnects)
    }

    @Test
    fun `an open that fails with a connection limit after a status-less ask stops the open retry`() {
        assertTrue(reconnector.onOpenFailed(null) != null, "no status: one bounded ask")
        assertEquals(null, reconnector.onOpenFailed("HTTP 458"), "458 revealed: fail now")
        assertEquals(null, reconnector.onOpenFailed("HTTP 429"), "429 never retries")
        assertEquals(null, reconnector.onOpenFailed("HTTP 509"), "509 never retries")
    }
}

class LivePlaybackReconnectorStallTest {
    private val reporter = LivePlaybackFreezeReporter(capture = { _, _ -> })
    private val reconnector = LivePlaybackReconnector(reporter)
    private var now = 1_000L
    private var ticks = 0L
    private var position = 0L

    private fun sample(moving: Boolean, wantsToPlay: Boolean = true): Boolean {
        now += 250L
        if (moving) {
            ticks += 1
            position += 250L
        }
        return reconnector.onStallSample(now, wantsToPlay, hasVideoTrack = true, videoTicks = ticks, positionMs = position)
    }

    @Test
    fun `a frozen picture shows the stall within three seconds - B315`() {
        repeat(40) { sample(moving = true) }
        assertEquals(LiveStallIndicator.PLAYING, reconnector.stall.value)
        repeat(9) { sample(moving = false) }
        assertEquals(LiveStallIndicator.STALLED, reconnector.stall.value, "shown at 2.25 s")
    }

    @Test
    fun `a dead provider gives the ladder up within ninety seconds - B309`() {
        repeat(40) { sample(moving = true) }
        var failedAt = -1L
        val stallStart = now
        while (failedAt < 0 && now - stallStart < 200_000L) {
            if (sample(moving = false)) failedAt = now
        }
        assertTrue(failedAt in 0..(stallStart + 90_000L), "failed at ${failedAt - stallStart} ms")
        assertTrue(reconnector.hasGivenUp)
        assertEquals(LiveStallIndicator.UNKNOWN, reconnector.stall.value, "the error owns the screen")
        assertFalse(sample(moving = false), "reported once")
    }

    @Test
    fun `a reconnect's new engine restarting its counters is not progress`() {
        repeat(40) { sample(moving = true) }
        repeat(9) { sample(moving = false) }
        // The rebuilt engine reports from zero: a backwards jump, not a moving picture.
        ticks = 0L
        position = 0L
        sample(moving = false)
        assertEquals(LiveStallIndicator.STALLED, reconnector.stall.value)
    }

    @Test
    fun `the backstop tick reaches Failed while no engine sample arrives`() {
        repeat(40) { sample(moving = true) }
        repeat(9) { sample(moving = false) }
        var failed = false
        repeat(70) {
            now += 1_000L
            if (reconnector.onStallTick(now)) failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun `a zap or Retry starts a fresh stall budget`() {
        repeat(40) { sample(moving = true) }
        repeat(400) { sample(moving = false) }
        assertTrue(reconnector.hasGivenUp)
        reconnector.onUserRetry()
        assertEquals(LiveStallIndicator.UNKNOWN, reconnector.stall.value)
        assertFalse(reconnector.hasGivenUp)
        sample(moving = true)
        sample(moving = true)
        assertEquals(LiveStallIndicator.PLAYING, reconnector.stall.value)
    }
}

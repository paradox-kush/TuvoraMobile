package com.nuvio.app.features.p2p

import com.nuvio.app.features.p2p.TorrentStartWatch.Sample
import com.nuvio.app.features.p2p.TorrentStartWatch.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/**
 * Torrent preload had no end (reported on TV 1.30.4: torrent_preloading with nothing delivered for ~50 s, three
 * attempts, the viewer gave up each time; the same wait exists here: VodStartDeadlinePolicy skips torrents).
 * A start with nobody sharing must end in a failure with Retry; a start whose bytes keep arriving must keep
 * waiting (a stall deadline, not a wall). Twin of NuvioTV TorrentStartWatchTest (kotlin.test argument order).
 */
class TorrentStartWatchTest {

    /** Feeds one sample per second from [fromMs] up to and including [toMs]; returns the first non-WAIT verdict. */
    private fun TorrentStartWatch.feed(fromMs: Long, toMs: Long, sample: (Long) -> Sample): Verdict {
        var t = fromMs
        while (t <= toMs) {
            val verdict = onSample(t, sample(t))
            if (verdict != Verdict.WAIT) return verdict
            t += 1_000L
        }
        return Verdict.WAIT
    }

    @Test
    fun noPeersAndNoBytesEndsAsNoPeers() {
        assertEquals(Verdict.NO_PEERS, TorrentStartWatch().feed(0L, TorrentStartWatch.NO_PEERS_MS) { Sample.NONE })
    }

    @Test
    fun noPeersWaitsInsideTheWindow() {
        assertEquals(Verdict.WAIT, TorrentStartWatch().feed(0L, TorrentStartWatch.NO_PEERS_MS - 1_000L) { Sample.NONE })
    }

    @Test
    fun theReportedFiftySecondEmptyPreloadEnds() {
        assertNotEquals(Verdict.WAIT, TorrentStartWatch().feed(0L, 50_000L) { Sample.NONE })
    }

    @Test
    fun peersButNoBytesEndsAsStalled() {
        val watch = TorrentStartWatch()
        val peersNoBytes = Sample(peers = 3, seeds = 1, loadedBytes = 0L)
        assertEquals(Verdict.WAIT, watch.feed(0L, 60_000L) { peersNoBytes }, "peers but nothing sent yet")
        assertEquals(Verdict.STALLED, watch.feed(61_000L, TorrentStartWatch.STALL_MS) { peersNoBytes })
    }

    @Test
    fun steadyProgressNeverFails() {
        val watch = TorrentStartWatch()
        assertEquals(
            Verdict.WAIT,
            watch.feed(0L, 300_000L) { t -> Sample(peers = 1, seeds = 0, loadedBytes = (t / 1_000L) * 100L * 1024L) },
            "bytes keep arriving: no deadline",
        )
    }

    @Test
    fun progressThenStopEndsAsStalledFromTheLastProgress() {
        val watch = TorrentStartWatch()
        assertEquals(Verdict.WAIT, watch.feed(0L, 30_000L) { t -> Sample(2, 1, (t / 1_000L) * 200_000L) })
        val frozen = Sample(2, 1, 30L * 200_000L)
        assertEquals(Verdict.WAIT, watch.feed(31_000L, 30_000L + TorrentStartWatch.STALL_MS - 1_000L) { frozen })
        assertEquals(Verdict.STALLED, watch.onSample(30_000L + TorrentStartWatch.STALL_MS, frozen))
    }

    @Test
    fun peersLostAfterProgressEndsAsNoPeersAfterTheShortWindow() {
        val watch = TorrentStartWatch()
        assertEquals(Verdict.WAIT, watch.feed(0L, 10_000L) { t -> Sample(1, 1, (t / 1_000L) * 200_000L) })
        val gone = Sample(0, 0, 10L * 200_000L)
        assertEquals(Verdict.WAIT, watch.feed(11_000L, 10_000L + TorrentStartWatch.NO_PEERS_MS - 1_000L) { gone })
        assertEquals(Verdict.NO_PEERS, watch.onSample(10_000L + TorrentStartWatch.NO_PEERS_MS, gone))
    }

    @Test
    fun aPeerArrivingLateGetsTheStallWindow() {
        val watch = TorrentStartWatch()
        assertEquals(Verdict.WAIT, watch.feed(0L, 30_000L) { Sample.NONE })
        assertEquals(Verdict.WAIT, watch.feed(31_000L, TorrentStartWatch.STALL_MS - 1_000L) { Sample(1, 0, 0L) })
        assertEquals(Verdict.STALLED, watch.onSample(TorrentStartWatch.STALL_MS, Sample(1, 0, 0L)))
    }

    @Test
    fun tinyTrickleBelowTheStepIsNotProgress() {
        assertEquals(
            Verdict.STALLED,
            TorrentStartWatch().feed(0L, TorrentStartWatch.STALL_MS) { t -> Sample(1, 0, t / 1_000L * 100L) },
        )
    }

    @Test
    fun timeGoingBackwardsStartsANewWindow() {
        val watch = TorrentStartWatch()
        assertEquals(Verdict.WAIT, watch.feed(0L, 39_000L) { Sample.NONE })
        assertEquals(Verdict.WAIT, watch.feed(0L, 39_000L) { Sample.NONE }, "a new attempt does not inherit the old wait")
    }

    @Test
    fun sampleOfStateReadsPeersAndBytes() {
        assertEquals(Sample(4, 2, 0L), Sample.of(P2pStreamingState.Connecting(peers = 4, seeds = 2)))
        assertEquals(
            Sample(5, 1, 900L),
            Sample.of(
                P2pStreamingState.Streaming(
                    localUrl = "http://127.0.0.1/x", downloadSpeed = 0L, uploadSpeed = 0L, peers = 5, seeds = 1,
                    bufferProgress = 0f, totalProgress = 0f, downloadedBytes = 900L, deliveredBytes = 300L,
                ),
            ),
        )
        assertEquals(Sample.NONE, Sample.of(P2pStreamingState.Idle))
    }

    @Test
    fun outcomesAreNamed() {
        assertEquals(null, TorrentStartWatch.outcomeOf(Verdict.WAIT))
        assertEquals("no_peers", TorrentStartWatch.outcomeOf(Verdict.NO_PEERS))
        assertEquals("stalled", TorrentStartWatch.outcomeOf(Verdict.STALLED))
    }

    @Test
    fun reportCarriesOnlyClosedFields() {
        val props = TorrentStartWatch.reportProperties("no_peers", 40_123L, Sample(0, 0, 0L))
        assertEquals("no_peers", props["outcome"])
        assertEquals(40_123L, props["duration_ms"])
        assertEquals(0, props["peers"])
        assertEquals(false, props["had_bytes"])
        assertEquals(setOf("outcome", "duration_ms", "peers", "seeds", "had_bytes"), props.keys)
        assertFalse(props.values.any { it is String && it.contains("://") }, "never a url")
    }
}

package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompletedPlaybackSavePolicyTest {

    @Test
    fun inProgressSaveBeforeCompletionIsKept() {
        assertFalse(
            CompletedPlaybackSavePolicy.shouldSkip(isCompleted = false, completionRecorded = false),
            "a normal mid-episode save must persist",
        )
    }

    @Test
    fun firstCompletedSaveIsKept() {
        assertFalse(
            CompletedPlaybackSavePolicy.shouldSkip(isCompleted = true, completionRecorded = false),
            "the save that crosses completion must persist",
        )
    }

    @Test
    fun staleNonCompletedSaveAfterCompletionIsSkipped() {
        // Regression: after natural end a stale snapshot (duration 0, not ended) read as in-progress
        // and overwrote the completed entry locally and on remote.
        assertTrue(
            CompletedPlaybackSavePolicy.shouldSkip(isCompleted = false, completionRecorded = true),
            "a stale in-progress save must not revert a completed video",
        )
    }

    @Test
    fun repeatCompletedSaveAfterCompletionIsKept() {
        assertFalse(
            CompletedPlaybackSavePolicy.shouldSkip(isCompleted = true, completionRecorded = true),
            "completed saves stay idempotent so a tick-recorded completion still reaches remote",
        )
    }
    // Credits at 97%: the save gate must judge completion with the same fraction as the repository.
    // Before the fix it used the default 90% bar, recorded a stop at 92% as completed, and then
    // dropped the viewer's seek back to 40% as a "stale" save.
    @Test
    fun seekBackAfterStoppingBeforeTheCreditsIsAdmitted() {
        val duration = 3_600_000L
        val stop = CompletedPlaybackSavePolicy.admit(
            videoId = "ep1",
            recordedForVideoId = null,
            positionMs = duration * 92 / 100,
            durationMs = duration,
            isEnded = false,
            completionFraction = 0.97,
        )
        assertTrue(stop.admitted, "the stop at 92% saves")
        assertEquals(null, stop.recordedForVideoId, "92% is before the credits, so not completed")
        val seekBack = CompletedPlaybackSavePolicy.admit(
            videoId = "ep1",
            recordedForVideoId = stop.recordedForVideoId,
            positionMs = duration * 40 / 100,
            durationMs = duration,
            isEnded = false,
            completionFraction = 0.97,
        )
        assertTrue(seekBack.admitted, "the 40% save after seeking back must be admitted")
    }

    @Test
    fun pastTheCreditsRecordsCompletionAndDropsAStaleSave() {
        val duration = 3_600_000L
        val done = CompletedPlaybackSavePolicy.admit("ep1", null, duration * 98 / 100, duration, false, 0.97)
        assertTrue(done.admitted)
        assertEquals("ep1", done.recordedForVideoId)
        val stale = CompletedPlaybackSavePolicy.admit("ep1", done.recordedForVideoId, 3_000_000L, 0L, false, 0.97)
        assertFalse(stale.admitted, "a stale duration-0 snapshot after completion is dropped")
        val nextEpisode = CompletedPlaybackSavePolicy.admit("ep2", done.recordedForVideoId, 60_000L, duration, false, 0.97)
        assertTrue(nextEpisode.admitted, "another video saves normally")
    }
}

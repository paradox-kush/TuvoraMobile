package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals

class TorrentErrorRecoveryPolicyTest {
    private val policy = TorrentErrorRecoveryPolicy
    private val fresh = TorrentRecoveryState()

    @Test
    fun `first mid-stream error restarts`() {
        assertEquals(TorrentErrorRecoveryPolicy.Decision.RESTART, policy.decide(fresh, hasStartedPlayback = true), "first error")
    }

    @Test
    fun `second error before stable progress fails`() {
        val afterRestart = policy.afterAutomaticRestart(fresh, resumePositionMs = 60_000L)
        assertEquals(TorrentErrorRecoveryPolicy.Decision.FAIL, policy.decide(afterRestart, hasStartedPlayback = true), "second error")
        val barelyMoved = policy.onProgress(afterRestart, positionMs = 64_999L)
        assertEquals(TorrentErrorRecoveryPolicy.Decision.FAIL, policy.decide(barelyMoved, hasStartedPlayback = true), "under 5s of progress")
    }

    @Test
    fun `error then stable progress then error restarts again`() {
        val afterRestart = policy.afterAutomaticRestart(fresh, resumePositionMs = 60_000L)
        val stable = policy.onProgress(afterRestart, positionMs = 65_000L)
        assertEquals(fresh, stable, "counter reset")
        assertEquals(TorrentErrorRecoveryPolicy.Decision.RESTART, policy.decide(stable, hasStartedPlayback = true), "later error")
    }

    @Test
    fun `startup error fails`() {
        assertEquals(TorrentErrorRecoveryPolicy.Decision.FAIL, policy.decide(fresh, hasStartedPlayback = false), "no first frame yet")
    }

    @Test
    fun `user retry resets the counter`() {
        val afterRestart = policy.afterAutomaticRestart(fresh, resumePositionMs = 0L)
        assertEquals(fresh, policy.onUserRetry(), "reset")
        assertEquals(TorrentErrorRecoveryPolicy.Decision.RESTART, policy.decide(policy.onUserRetry(), hasStartedPlayback = true), "after user retry")
        assertEquals(1, afterRestart.restartsSinceStableProgress, "automatic restart counts")
    }

    @Test
    fun `progress without a restart leaves state untouched`() {
        assertEquals(fresh, policy.onProgress(fresh, positionMs = 999_000L), "nothing to reset")
    }
}

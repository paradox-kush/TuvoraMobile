package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A replay that played and then stops moving ends as Failed + Retry within [ReplayStallPolicy.STALL_MS], never a black
 * picture forever (F-3, bounded-load rule). A viewer pause, the screen in the background, or a recording that reached its
 * end are not stalls.
 */
class ReplayStallPolicyTest {
    private val stall = ReplayStallPolicy.STALL_MS

    private fun moving(positionMs: Long) = ReplayStallPolicy.Sample(positionMs = positionMs, wantsToPlay = true, ended = false)

    @Test
    fun `a replay that keeps moving never fails`() {
        val policy = ReplayStallPolicy()
        var now = 0L
        var position = 0L
        repeat(120) {
            assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(now, moving(position)))
            now += 1_000L
            position += 1_000L
        }
    }

    @Test
    fun `a replay whose picture stops moving fails once the stall deadline passes`() {
        val policy = ReplayStallPolicy()
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(0L, moving(8_000L)))
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(stall - 1L, moving(8_000L)))
        assertEquals(ReplayStallPolicy.Decision.FAIL, policy.sample(stall, moving(8_000L)))
    }

    @Test
    fun `a replay whose source is gone fails at the deadline instead of sitting black`() {
        val policy = ReplayStallPolicy()
        policy.sample(0L, moving(8_000L))
        // The torn-down surface reports an empty snapshot (position 0) while the replay is still on screen.
        val gone = ReplayStallPolicy.Sample(positionMs = 0L, wantsToPlay = true, ended = false)
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(1_000L, gone))
        assertEquals(ReplayStallPolicy.Decision.FAIL, policy.sample(1_000L + stall, gone))
    }

    @Test
    fun `a viewer pause or a recording that ended is not a stall`() {
        val policy = ReplayStallPolicy()
        policy.sample(0L, moving(8_000L))
        val paused = ReplayStallPolicy.Sample(positionMs = 8_000L, wantsToPlay = false, ended = false)
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(stall * 3, paused))
        // Resuming starts the clock again rather than failing at once.
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(stall * 3 + 1L, moving(8_000L)))
        val ended = ReplayStallPolicy.Sample(positionMs = 8_000L, wantsToPlay = true, ended = true)
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(stall * 6, ended))
    }

    @Test
    fun `the deadline holds after it fails until reset`() {
        val policy = ReplayStallPolicy()
        policy.sample(0L, moving(1_000L))
        assertEquals(ReplayStallPolicy.Decision.FAIL, policy.sample(stall, moving(1_000L)))
        assertEquals(ReplayStallPolicy.Decision.FAIL, policy.sample(stall + 5_000L, moving(1_000L)))
        policy.reset()
        assertEquals(ReplayStallPolicy.Decision.WAIT, policy.sample(stall + 6_000L, moving(1_000L)))
    }
}

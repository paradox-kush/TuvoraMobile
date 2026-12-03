package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * F-3 (sim pass 2026-12-03): a Replay started while the dead live channel was "Reconnecting… (attempt 3 of 5)"
 * played ~8 s and went black. The reconnect scheduled for the live channel fired after its backoff, re-resolved
 * the live source and released the replay's player. A source switch must supersede every pending reconnect.
 */
class LiveSourceOwnershipTest {

    @Test
    fun `a pending live reconnect never fires on the replay that replaced it`() {
        val owner = LiveSourceOwnership()
        val pending = owner.scheduleLiveReconnect("ch9")
        // Replay of a past programme on the SAME channel: the content id does not change.
        owner.onReplayStarted()
        assertFalse(owner.mayFire(pending, currentContentId = "ch9"), "the dead live source's backoff tore the replay down")
    }

    @Test
    fun `a pending live reconnect stays dead after the replay ends`() {
        val owner = LiveSourceOwnership()
        val pending = owner.scheduleLiveReconnect("ch9")
        owner.onReplayStarted()
        owner.onReplayEnded()
        // Back on live: the screen re-resolves it itself, and the stale backoff must not mint a second time.
        assertFalse(owner.mayFire(pending, currentContentId = "ch9"))
    }

    @Test
    fun `a reconnect scheduled during a replay never fires`() {
        val owner = LiveSourceOwnership()
        owner.onReplayStarted()
        val pending = owner.scheduleLiveReconnect("ch9")
        assertFalse(owner.mayFire(pending, currentContentId = "ch9"))
    }

    @Test
    fun `a zap or the viewer's Retry supersedes a pending reconnect`() {
        val owner = LiveSourceOwnership()
        val beforeZap = owner.scheduleLiveReconnect("ch9")
        owner.onChannelChanged()
        assertFalse(owner.mayFire(beforeZap, currentContentId = "ch9"))

        val beforeRetry = owner.scheduleLiveReconnect("ch9")
        owner.onUserRetry()
        assertFalse(owner.mayFire(beforeRetry, currentContentId = "ch9"))
    }

    @Test
    fun `a reconnect for another channel never fires`() {
        val owner = LiveSourceOwnership()
        val pending = owner.scheduleLiveReconnect("ch9")
        assertFalse(owner.mayFire(pending, currentContentId = "ch6"))
    }

    @Test
    fun `an untouched live reconnect still fires`() {
        val owner = LiveSourceOwnership()
        val pending = owner.scheduleLiveReconnect("ch9")
        assertTrue(owner.mayFire(pending, currentContentId = "ch9"))
    }

    @Test
    fun `only the newest reconnect owns the source`() {
        val owner = LiveSourceOwnership()
        val first = owner.scheduleLiveReconnect("ch9")
        val second = owner.scheduleLiveReconnect("ch9")
        assertFalse(owner.mayFire(first, currentContentId = "ch9"))
        assertTrue(owner.mayFire(second, currentContentId = "ch9"))
    }
}

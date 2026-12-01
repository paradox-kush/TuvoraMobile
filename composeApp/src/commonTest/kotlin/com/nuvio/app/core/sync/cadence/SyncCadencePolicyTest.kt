package com.nuvio.app.core.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Kept in its own folder so tvosCore's commonTest can include it (Apple TV runs the same cadence).
class SyncCadencePolicyTest {

    private val now = 100_000_000L
    private val minute = 60_000L

    private fun input(
        trigger: SyncTrigger,
        activity: ProfilePullFreshness = ProfilePullFreshness(),
        full: ProfilePullFreshness = ProfilePullFreshness(),
        canSync: Boolean = true,
        activeProfileId: Int = 1,
        appVisible: Boolean = true,
        library: Boolean = true,
        watch: Boolean = true,
    ) = SyncCadenceInput(
        trigger = trigger,
        profileId = 1,
        activeProfileId = activeProfileId,
        canSync = canSync,
        nowEpochMs = now,
        activity = activity,
        full = full,
        appVisible = appVisible,
        libraryIsNuvioSynced = library,
        watchIsNuvioSynced = watch,
    )

    private fun pulledAt(atMs: Long) = ProfilePullFreshness(profileId = 1, completedAtEpochMs = atMs)

    private fun failedAt(atMs: Long) = ProfilePullFreshness().record(
        profileId = 1,
        nowEpochMs = atMs,
        result = ProfileSyncResult(setOf(ProfileSyncStep.Library)),
    )

    @Test
    fun `periodic tick fetches only the activity subset`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick))

        assertEquals(SyncPlan.Activity(pullLibrary = true, pullWatchActivity = true, catchUp = false), plan)
    }

    @Test
    fun `periodic tick pulls only the domains synced through Tuvora`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick, library = false, watch = true))

        assertEquals(SyncPlan.Activity(pullLibrary = false, pullWatchActivity = true, catchUp = false), plan)
    }

    @Test
    fun `idle slate makes no request`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick, library = false, watch = false))

        assertEquals(SyncPlan.Skip(SyncSkipReason.IdleSlate), plan)
    }

    @Test
    fun `periodic tick right after a foreground pull makes no request`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick, activity = pulledAt(now - minute)))

        assertEquals(SyncPlan.Skip(SyncSkipReason.RecentlyPulled), plan)
    }

    @Test
    fun `no tick runs while the app is backgrounded`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick, appVisible = false))

        assertEquals(SyncPlan.Skip(SyncSkipReason.Backgrounded), plan)
    }

    @Test
    fun `foreground runs an activity pull with catch-up and never a full pull`() {
        val plan = SyncCadencePolicy.decide(input(SyncTrigger.Foreground))

        assertEquals(SyncPlan.Activity(pullLibrary = true, pullWatchActivity = true, catchUp = true), plan)
    }

    @Test
    fun `foreground within two minutes of a pull makes no request`() {
        val afterActivity = SyncCadencePolicy.decide(
            input(SyncTrigger.Foreground, activity = pulledAt(now - SyncCadencePolicy.ACTIVITY_MIN_INTERVAL_MS + 1)),
        )
        val afterFull = SyncCadencePolicy.decide(input(SyncTrigger.Foreground, full = pulledAt(now - minute)))
        val afterWindow = SyncCadencePolicy.decide(
            input(SyncTrigger.Foreground, activity = pulledAt(now - SyncCadencePolicy.ACTIVITY_MIN_INTERVAL_MS)),
        )

        assertEquals(SyncPlan.Skip(SyncSkipReason.RecentlyPulled), afterActivity)
        assertEquals(SyncPlan.Skip(SyncSkipReason.RecentlyPulled), afterFull)
        assertTrue(afterWindow is SyncPlan.Activity, "outside the window the foreground pull runs")
    }

    @Test
    fun `full pull only on profile entry or an explicit request`() {
        val automatic = listOf(SyncTrigger.Foreground, SyncTrigger.NetworkRestored, SyncTrigger.ForcedActivity, SyncTrigger.PeriodicTick)
        automatic.forEach { trigger ->
            assertFalse(SyncCadencePolicy.decide(input(trigger)) == SyncPlan.Full, "$trigger must not plan a full pull")
        }

        assertEquals(SyncPlan.Full, SyncCadencePolicy.decide(input(SyncTrigger.ProfileEntered)))
        assertEquals(SyncPlan.Full, SyncCadencePolicy.decide(input(SyncTrigger.Explicit)))
    }

    @Test
    fun `duplicate profile entry inside ten seconds is dropped`() {
        val recent = pulledAt(now - SyncCadencePolicy.FULL_DEDUPE_INTERVAL_MS + 1)

        assertEquals(
            SyncPlan.Skip(SyncSkipReason.RecentlyPulled),
            SyncCadencePolicy.decide(input(SyncTrigger.ProfileEntered, full = recent)),
        )
        assertEquals(SyncPlan.Full, SyncCadencePolicy.decide(input(SyncTrigger.Explicit, full = recent)))
    }

    @Test
    fun `no session or another profile makes no request`() {
        SyncTrigger.entries.forEach { trigger ->
            assertEquals(SyncPlan.Skip(SyncSkipReason.NoSession), SyncCadencePolicy.decide(input(trigger, canSync = false)))
            assertEquals(
                SyncPlan.Skip(SyncSkipReason.InactiveProfile),
                SyncCadencePolicy.decide(input(trigger, activeProfileId = 2)),
            )
        }
    }

    @Test
    fun `retry backoff holds automatic pulls but not a reconnect or a user request`() {
        val failing = failedAt(now - 1_000L)

        assertEquals(SyncPlan.Skip(SyncSkipReason.RetryBackoff), SyncCadencePolicy.decide(input(SyncTrigger.Foreground, activity = failing)))
        assertEquals(SyncPlan.Skip(SyncSkipReason.RetryBackoff), SyncCadencePolicy.decide(input(SyncTrigger.PeriodicTick, full = failing)))
        assertTrue(SyncCadencePolicy.decide(input(SyncTrigger.NetworkRestored, activity = failing)) is SyncPlan.Activity)
        assertTrue(SyncCadencePolicy.decide(input(SyncTrigger.ForcedActivity, activity = failing)) is SyncPlan.Activity)
        assertEquals(SyncPlan.Full, SyncCadencePolicy.decide(input(SyncTrigger.Explicit, full = failing)))
    }

    @Test
    fun `missing version vector falls back to a full pull at most every thirty minutes`() {
        val stale = pulledAt(now - SyncCadencePolicy.FULL_FALLBACK_INTERVAL_MS)
        val fresh = pulledAt(now - SyncCadencePolicy.FULL_FALLBACK_INTERVAL_MS + 1)

        assertTrue(SyncCadencePolicy.fallbackAfterCatchUp(CatchUpOutcome.VersionsUnavailable, 1, stale, now))
        assertFalse(SyncCadencePolicy.fallbackAfterCatchUp(CatchUpOutcome.VersionsUnavailable, 1, fresh, now))
        assertFalse(SyncCadencePolicy.fallbackAfterCatchUp(CatchUpOutcome.Ran, 1, stale, now))
    }

    @Test
    fun `cadence matches upstream intervals`() {
        assertEquals(15 * minute, SyncCadencePolicy.PERIODIC_INTERVAL_MS)
        assertEquals(2 * minute, SyncCadencePolicy.ACTIVITY_MIN_INTERVAL_MS)
        assertEquals(10_000L, SyncCadencePolicy.FULL_DEDUPE_INTERVAL_MS)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `periodic loop ticks once per interval and never stacks`() = runTest {
        val ticks = mutableListOf<Int>()
        val loop = PeriodicSyncLoop(intervalMs = 1_000L) { ticks += it }

        assertTrue(loop.start(backgroundScope, profileId = 1))
        assertFalse(loop.start(backgroundScope, profileId = 1), "a second start for the same profile is a no-op")
        advanceTimeBy(999L)
        runCurrent()
        assertEquals(emptyList<Int>(), ticks, "the first tick waits a full interval")
        advanceTimeBy(2_001L)
        runCurrent()
        assertEquals(listOf(1, 1, 1), ticks)
        loop.stop()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `no loop runs once the app is backgrounded`() = runTest {
        val ticks = mutableListOf<Int>()
        val loop = PeriodicSyncLoop(intervalMs = 1_000L) { ticks += it }

        loop.start(backgroundScope, profileId = 1)
        advanceTimeBy(1_001L)
        runCurrent()
        loop.stop()
        assertFalse(loop.isRunning)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(listOf(1), ticks)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `starting for another profile replaces the loop`() = runTest {
        val ticks = mutableListOf<Int>()
        val loop = PeriodicSyncLoop(intervalMs = 1_000L) { ticks += it }

        loop.start(backgroundScope, profileId = 1)
        assertTrue(loop.start(backgroundScope, profileId = 2))
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(listOf(2), ticks)
        loop.stop()
    }
}

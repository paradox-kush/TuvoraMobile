package com.nuvio.app.features.profiles

import com.nuvio.app.ProfileGateRouting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Drives the REAL [ProfileSwitchController.runSwitch] (its side effects injected as fake suspend
 * lambdas), not a hand-rolled model, so these guard the shipped orchestration directly.
 *
 * Two properties are pinned:
 * - **Ordering** — the awaited `switch -> warm -> pull` pipeline runs in that exact order. Awaiting
 *   the switch before the pull is what stops [ProfileRepository]'s `AddonRepository.onProfileChanged`
 *   reset from racing (and wiping) a fast pull.
 * - **Single-flight** — while one switch is in flight the [kotlinx.coroutines.sync.Mutex] is held, so
 *   a concurrent second [ProfileSwitchController.runSwitch] returns `false` and runs none of its
 *   steps. This is the fix for the repeated-tap race: stacking taps used to spin up concurrent
 *   switch/warm/pull pipelines whose overlapping `finally`s flickered the overlay and stampeded the
 *   pull. Once the in-flight switch finishes, a later switch is admitted again.
 *
 * Runs on BOTH the JVM host runner and the Kotlin/Native (iOS simulator) runner — the single-flight
 * guarantee has to hold on native's memory model too. Backticked names avoid commas (native quirk).
 */
class ProfileSwitchSequencingTest {

    @Test
    fun `runSwitch runs switch then warm then pull in order`() = runBlocking {
        val events = mutableListOf<String>()

        val result = ProfileSwitchController.runSwitch(
            profileIndex = 3,
            switchProfile = { events += "switch" },
            warm = { events += "warm" },
            pull = { events += "pull" },
        )

        assertEquals(true, result, "a lone switch should perform the switch")
        assertEquals(
            listOf("switch", "warm", "pull"),
            events,
            "steps must run strictly in switch -> warm -> pull order",
        )
    }

    @Test
    fun `switchingTo reflects the target during the switch and clears after`() = runBlocking {
        assertEquals(null, ProfileSwitchController.switchingTo.value, "idle before any switch")

        val observedDuring = CompletableDeferred<Int?>()
        val result = ProfileSwitchController.runSwitch(
            profileIndex = 7,
            switchProfile = { observedDuring.complete(ProfileSwitchController.switchingTo.value) },
            warm = {},
            pull = {},
        )

        assertEquals(true, result, "the switch should be performed")
        assertEquals(7, observedDuring.await(), "switchingTo exposes the target while the switch runs")
        assertEquals(null, ProfileSwitchController.switchingTo.value, "switchingTo clears once the switch returns")
    }

    @Test
    fun `a concurrent runSwitch is rejected while one is in flight then admitted after`() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        // First switch parks inside switchProfile, holding the single-flight lock.
        val first = launch {
            ProfileSwitchController.runSwitch(
                profileIndex = 1,
                switchProfile = {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                },
                warm = {},
                pull = {},
            )
        }

        firstEntered.await() // the first switch now holds the lock, suspended mid switchProfile

        // A second switch fires WHILE the first is in flight: it must be rejected and run nothing,
        // and it must not clobber the in-flight target published on switchingTo.
        val secondSteps = mutableListOf<String>()
        val secondResult = ProfileSwitchController.runSwitch(
            profileIndex = 2,
            switchProfile = { secondSteps += "switch" },
            warm = { secondSteps += "warm" },
            pull = { secondSteps += "pull" },
        )

        assertEquals(false, secondResult, "a switch already in flight must reject the concurrent call")
        assertEquals(emptyList<String>(), secondSteps, "the rejected switch must run none of its steps")
        assertEquals(1, ProfileSwitchController.switchingTo.value, "switchingTo stays the in-flight target")

        // Release the first; it completes and frees the lock.
        releaseFirst.complete(Unit)
        first.join()
        assertEquals(null, ProfileSwitchController.switchingTo.value, "switchingTo clears after the switch")

        // A later switch (after the first finished) is admitted again and runs the full pipeline.
        val laterSteps = mutableListOf<String>()
        val laterResult = ProfileSwitchController.runSwitch(
            profileIndex = 4,
            switchProfile = { laterSteps += "switch" },
            warm = { laterSteps += "warm" },
            pull = { laterSteps += "pull" },
        )

        assertEquals(true, laterResult, "once the in-flight switch finishes a new switch is admitted")
        assertEquals(
            listOf("switch", "warm", "pull"),
            laterSteps,
            "the later admitted switch runs all steps in order",
        )
    }

    @Test
    fun `upstream preload runs first under the lock then switch then warm then pull`() = runBlocking {
        val events = mutableListOf<String>()

        val result = ProfileSwitchController.runSwitch(
            profileIndex = 5,
            switchProfile = { events += "switch" },
            warm = { events += "warm" },
            pull = { events += "pull" },
            preload = { events += "preload" },
        )

        assertEquals(true, result, "a lone switch should perform the switch")
        assertEquals(
            listOf("preload", "switch", "warm", "pull"),
            events,
            "the preloaded payload must exist before the switch fan-out takes it",
        )
    }

    /**
     * The launch-screen path (AppGate behind upstream's shared LaunchScreen): every picker tap asks
     * [ProfileGateRouting.admitsSwitchRequest] and an admitted one parks a request that the gate hands
     * to the controller. Repeated taps while that switch is in flight must not reach the switch again,
     * and a tap that slips past the gate guard (a native-switcher emission racing the picker) is
     * refused by the controller's own lock. Net effect: exactly one switch.
     */
    @Test
    fun `repeated launch screen taps reach the controller switch exactly once`() = runBlocking {
        var preloads = 0
        var switches = 0
        var warms = 0
        var pulls = 0
        var pendingRequest = false
        val firstInFlight = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val launched = mutableListOf<kotlinx.coroutines.Job>()

        fun tap(profileIndex: Int) {
            if (!ProfileGateRouting.admitsSwitchRequest(
                    hasPendingRequest = pendingRequest,
                    controllerSwitchingTo = ProfileSwitchController.switchingTo.value,
                )
            ) {
                return
            }
            pendingRequest = true
            launched += launch {
                try {
                    ProfileSwitchController.runSwitch(
                        profileIndex = profileIndex,
                        preload = {
                            preloads++
                            firstInFlight.complete(Unit)
                            releaseFirst.await()
                        },
                        switchProfile = { switches++ },
                        warm = { warms++ },
                        pull = { pulls++ },
                    )
                } finally {
                    pendingRequest = false
                }
            }
        }

        tap(3)
        firstInFlight.await()
        repeat(5) { tap(3) }
        repeat(3) { tap(4) }
        val bypassed = ProfileSwitchController.runSwitch(
            profileIndex = 4,
            preload = { preloads++ },
            switchProfile = { switches++ },
            warm = { warms++ },
            pull = { pulls++ },
        )

        assertEquals(false, bypassed, "a request that skips the gate guard is refused by the controller lock")
        assertEquals(1, launched.size, "only the first tap is admitted while its switch is in flight")

        releaseFirst.complete(Unit)
        launched.forEach { it.join() }

        assertEquals(1, preloads, "preload ran once")
        assertEquals(1, switches, "the controller switch ran exactly once")
        assertEquals(1, warms, "warm ran once")
        assertEquals(1, pulls, "pull ran once")
        assertEquals(null, ProfileSwitchController.switchingTo.value, "switchingTo clears after the switch")
        assertEquals(
            true,
            ProfileGateRouting.admitsSwitchRequest(
                hasPendingRequest = pendingRequest,
                controllerSwitchingTo = ProfileSwitchController.switchingTo.value,
            ),
            "a tap after the switch finished is admitted again",
        )
    }

    @Test
    fun failedWarmupUnlocksAndAllowsAnotherSwitch() = runBlocking {
        try {
            ProfileSwitchController.runSwitch(1, {}, { error("disk failure") }, {})
            error("failure was swallowed")
        } catch (_: IllegalStateException) { }
        assertEquals(null, ProfileSwitchController.switchingTo.value)
        assertEquals(true, ProfileSwitchController.runSwitch(2, {}, {}, {}))
    }

    @Test
    fun stalledWarmupTimesOutAndUnlocks() = kotlinx.coroutines.test.runTest {
        var pulled = false
        var failed = false
        try {
            ProfileSwitchController.runSwitch(1, {}, { kotlinx.coroutines.awaitCancellation() }, { pulled = true }, timeoutMs = 100)
        } catch (_: IllegalStateException) { failed = true }
        assertEquals(true, failed)
        assertEquals(false, pulled)
        assertEquals(null, ProfileSwitchController.switchingTo.value)
        assertEquals(true, ProfileSwitchController.runSwitch(2, {}, {}, {}))
    }
}

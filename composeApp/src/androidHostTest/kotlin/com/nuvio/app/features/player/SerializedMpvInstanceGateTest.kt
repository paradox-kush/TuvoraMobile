package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SerializedMpvInstanceGateTest {
    @Test
    fun replacementWaitsUntilPredecessorCompletesDestruction() {
        val gate = SerializedMpvInstanceGate()
        val first = gate.register()
        val second = gate.register()
        var firstReady = false
        var secondReady = false
        var activeWhenSecondBecameReady = -1

        first.whenReady { firstReady = true }
        second.whenReady {
            secondReady = true
            activeWhenSecondBecameReady = gate.snapshot().initializedInstances
        }

        assertTrue(firstReady)
        assertFalse(secondReady)
        first.markInitialized()
        assertEquals(1, gate.snapshot().initializedInstances)

        first.complete()

        assertTrue(secondReady)
        assertEquals(0, activeWhenSecondBecameReady)
        assertEquals(0, gate.snapshot().initializedInstances)
        second.complete()
    }

    @Test
    fun completionIsIdempotentAndUnblocksEveryLaterLeaseInOrder() {
        val gate = SerializedMpvInstanceGate()
        val order = mutableListOf<Long>()
        val first = gate.register()
        val second = gate.register()
        val third = gate.register()
        first.whenReady { order += first.id }
        second.whenReady { order += second.id }
        third.whenReady { order += third.id }

        first.complete()
        first.complete()
        second.complete()
        third.complete()

        assertEquals(listOf(first.id, second.id, third.id), order)
        assertEquals(0, gate.snapshot().waitingInstances)
    }

    // 12-22: mpv's decoder thread never returned, so its close never finished and the next film failed after 8 s.
    @Test
    fun aCoreThatNeverFinishesClosingStopsHoldingUpTheNextOne() {
        val gate = SerializedMpvInstanceGate()
        val stuck = gate.register()
        val next = gate.register()
        var nextAdmitted: Boolean? = null
        stuck.markInitialized()
        next.whenReady { nextAdmitted = gate.admitsNewCore() }
        assertEquals(null, nextAdmitted)

        stuck.abandon()

        assertEquals(true, nextAdmitted)
        assertEquals(1, gate.snapshot().stuckInstances)
        assertEquals(1, gate.snapshot().initializedInstances, "the stuck core still counts as alive")
    }

    @Test
    fun stuckCoresAreCappedSoTheyCannotPileUp() {
        val gate = SerializedMpvInstanceGate()
        val stuck = List(SerializedMpvInstanceGate.MAX_STUCK_CORES) { gate.register().also { it.markInitialized() } }
        stuck.dropLast(1).forEach { it.abandon() }
        assertTrue(gate.admitsNewCore())

        stuck.last().abandon()
        assertFalse(gate.admitsNewCore())

        // One that closes late after all makes room again.
        stuck.first().complete()
        assertTrue(gate.admitsNewCore())
        assertEquals(stuck.size - 1, gate.snapshot().stuckInstances)
    }

    @Test
    fun abandoningACoreThatAlreadyClosedChangesNothing() {
        val gate = SerializedMpvInstanceGate()
        val first = gate.register()
        first.markInitialized()
        first.complete()
        first.abandon()

        assertEquals(0, gate.snapshot().stuckInstances)
        assertTrue(gate.admitsNewCore())
    }
}

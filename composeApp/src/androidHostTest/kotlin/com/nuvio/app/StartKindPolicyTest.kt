package com.nuvio.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins `start_kind` attribution: first claimant within the window of process start. kotlin.test: (expected, actual). */
class StartKindPolicyTest {

    @Test
    fun `a service that starts right after process start claims the run`() {
        assertTrue(StartKindPolicy.shouldRecord(existing = null, processAgeMs = 800L))
        assertTrue(StartKindPolicy.shouldRecord(null, StartKindPolicy.WINDOW_MS))
    }

    @Test
    fun `the first claimant wins`() {
        assertFalse(StartKindPolicy.shouldRecord(existing = StartKind.UI.wire, processAgeMs = 1_000L))
    }

    @Test
    fun `a service inside a long-running process did not start it`() {
        assertFalse(StartKindPolicy.shouldRecord(null, 60 * 60_000L))
        assertFalse(StartKindPolicy.shouldRecord(null, StartKindPolicy.WINDOW_MS + 1))
        assertFalse(StartKindPolicy.shouldRecord(null, -1L))
    }

    @Test
    fun `wire names are stable telemetry values`() {
        assertEquals("ui", StartKind.UI.wire)
        assertEquals("iptv_refresh_worker", StartKind.IPTV_REFRESH_WORKER.wire)
        assertEquals("sign_in_service", StartKind.SIGN_IN_SERVICE.wire)
    }
}

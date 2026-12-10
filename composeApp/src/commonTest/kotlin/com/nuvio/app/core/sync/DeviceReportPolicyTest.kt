package com.nuvio.app.core.sync

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceReportPolicyTest {
    private val window = DeviceReportPolicy.REFRESH_INTERVAL_MS
    private val t0 = 1_000_000L

    @Test
    fun `first foreground reports`() {
        assertTrue(DeviceReportPolicy.shouldReport(null, t0, signedIn = true, hasToken = true))
    }

    @Test
    fun `second foreground inside 15 minutes skips`() {
        assertFalse(DeviceReportPolicy.shouldReport(t0, t0 + window - 1, signedIn = true, hasToken = true))
    }

    @Test
    fun `foreground after 15 minutes reports`() {
        assertTrue(DeviceReportPolicy.shouldReport(t0, t0 + window, signedIn = true, hasToken = true))
    }

    @Test
    fun `foreground after a token-less skip reports`() {
        // The skip records no report time, so the caller passes null again.
        assertFalse(DeviceReportPolicy.shouldReport(null, t0, signedIn = true, hasToken = false))
        assertTrue(DeviceReportPolicy.shouldReport(null, t0 + 1, signedIn = true, hasToken = true))
    }

    @Test
    fun `signed out skips`() {
        assertFalse(DeviceReportPolicy.shouldReport(null, t0, signedIn = false, hasToken = true))
        assertFalse(DeviceReportPolicy.shouldReport(null, t0, signedIn = false, hasToken = false))
    }

    @Test
    fun `a wall clock moved backwards reports instead of waiting`() {
        assertTrue(DeviceReportPolicy.shouldReport(t0, t0 - 1, signedIn = true, hasToken = true))
    }
}

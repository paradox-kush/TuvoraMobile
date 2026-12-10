package com.nuvio.app.core.sync

/**
 * Whether to send `report_device` now. The report is the device row's only writer from the app
 * (upstream's register_current_device is not called), and it bumps `account_devices.last_seen`,
 * which the dashboard and the lifecycle emails read. Sync pushes bump it too, but a device that is
 * open and only browsing pushes nothing, so the app re-reports when it comes to the front, at most
 * once per [REFRESH_INTERVAL_MS] (the old registration's cadence).
 *
 * A report skipped for lack of a token records nothing, so the next foreground reports at once:
 * that closes the cold-start-while-offline gap without a retry loop.
 */
internal object DeviceReportPolicy {
    const val REFRESH_INTERVAL_MS: Long = 15L * 60L * 1000L

    /** [lastReportedAtMs] is null when this client id has not been reported in this process (or it failed). */
    fun shouldReport(lastReportedAtMs: Long?, nowMs: Long, signedIn: Boolean, hasToken: Boolean): Boolean = when {
        !signedIn || !hasToken -> false
        lastReportedAtMs == null -> true
        // The wall clock moved backwards (user or network time change): don't wait out a bogus window.
        nowMs < lastReportedAtMs -> true
        else -> nowMs - lastReportedAtMs >= REFRESH_INTERVAL_MS
    }
}

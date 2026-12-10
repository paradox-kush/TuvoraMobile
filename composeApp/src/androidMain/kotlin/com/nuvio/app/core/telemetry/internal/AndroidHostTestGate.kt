package com.nuvio.app.core.telemetry.internal

/**
 * Host (Robolectric) unit tests never reach PostHog. Since 2026-11-20 a host test that runs the real
 * `NuvioApplication.onCreate` set up the SDK with the production key and shipped `first_run_step` events from ~90 fake
 * `robolectric` devices, skewing the new-install funnel.
 *
 * The decision reads an environment fact, not a flag anything can set: Robolectric reports `Build.FINGERPRINT` as
 * `robolectric`, and no real device does. Under it the telemetry service runs over a silent host and the SDK is never
 * set up (the same "send nothing" path the QA lab uses, without marking the process as a lab).
 */
internal object AndroidHostTestGate {
    const val ROBOLECTRIC_FINGERPRINT = "robolectric"

    fun isHostTest(fingerprint: String?): Boolean = fingerprint == ROBOLECTRIC_FINGERPRINT
}

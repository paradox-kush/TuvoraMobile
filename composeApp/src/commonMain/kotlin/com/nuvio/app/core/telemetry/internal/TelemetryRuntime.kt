package com.nuvio.app.core.telemetry.internal

import com.nuvio.app.core.telemetry.api.TelemetryLabGate
import kotlinx.atomicfu.atomic

/**
 * Process-wide holder for the live [TelemetryService]. The platform entry point calls [start] FIRST in app start,
 * before DI, so the crash handler it installs can write a record for a crash that happens during startup.
 */
internal object TelemetryRuntime {
    private val current = atomic<TelemetryService?>(null)

    val service: TelemetryService? get() = current.value

    /** True when the running service was started for the QA lab: platform code then never sets up an analytics SDK. */
    val qaLab: Boolean get() = TelemetryLabGate.active

    /**
     * Idempotent: a second call returns the running service. [qaLab] (the platform read the lab flag before calling)
     * runs the service over a [LabSilentTelemetryHost], so nothing it does can leave the device.
     */
    fun start(host: TelemetryHost, qaLab: Boolean = false): TelemetryService {
        current.value?.let { return it }
        if (qaLab) TelemetryLabGate.activate()
        val created = TelemetryService(if (qaLab) LabSilentTelemetryHost(host) else host)
        if (!current.compareAndSet(null, created)) return current.value!!
        created.start()
        return created
    }

    /** The crash hook body. No coroutines, no DI, never throws. */
    fun onUncaught(threadName: String, error: Throwable) {
        try { current.value?.handleCrash(threadName, error) } catch (_: Throwable) { }
    }

    internal fun resetForTest() {
        current.value = null
        TelemetryLabGate.resetForTest()
    }
}

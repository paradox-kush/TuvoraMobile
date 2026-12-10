package com.nuvio.app.core.telemetry.internal

/**
 * Coarse, privacy-safe peak-memory buckets for `session_health`, from the samples the telemetry sampler already
 * takes. A baseline for sessions that SURVIVED, so a 300 MB peak can be judged against the device's RAM class.
 * Buckets only, never a raw figure (the raw `peak_*_mb` stay as they were).
 */
internal object SessionMemoryPeaks {
    /** Lower bound in MB of the peak-PSS bucket: 0, 100, 200, 300, 400 or 600 (600+); null when nothing was sampled. A number, so the `mem_*` numeric privacy rule holds. */
    fun pssBucket(peakPssMb: Long): Int? = when {
        peakPssMb <= 0L -> null
        peakPssMb < 100 -> 0
        peakPssMb < 200 -> 100
        peakPssMb < 300 -> 200
        peakPssMb < 400 -> 300
        peakPssMb < 600 -> 400
        else -> 600
    }

    /** java used / java max as a percentage rounded DOWN to tens (0..100); null when either is unknown. */
    fun javaPctBucket(javaMb: Long, javaMaxMb: Long): Int? {
        if (javaMb <= 0L || javaMaxMb <= 0L) return null
        return (javaMb * 100L / javaMaxMb).coerceIn(0L, 100L).toInt() / 10 * 10
    }
}

package com.nuvio.app.core.telemetry.internal

/**
 * Coarse, privacy-safe peak-memory buckets for `session_health`, from the samples the telemetry sampler already
 * takes. A baseline for sessions that SURVIVED, so a 300 MB peak can be judged against the device's RAM class.
 * Buckets only, never a raw figure (the raw `peak_*_mb` stay as they were).
 */
internal object SessionMemoryPeaks {
    /** `lt100`, `100_200`, `200_300`, `300_400`, `400_600`, `600p`; null when nothing was sampled. */
    fun pssBucket(peakPssMb: Long): String? = when {
        peakPssMb <= 0L -> null
        peakPssMb < 100 -> "lt100"
        peakPssMb < 200 -> "100_200"
        peakPssMb < 300 -> "200_300"
        peakPssMb < 400 -> "300_400"
        peakPssMb < 600 -> "400_600"
        else -> "600p"
    }

    /** java used / java max as a percentage rounded DOWN to tens (0..100); null when either is unknown. */
    fun javaPctBucket(javaMb: Long, javaMaxMb: Long): Int? {
        if (javaMb <= 0L || javaMaxMb <= 0L) return null
        return (javaMb * 100L / javaMaxMb).coerceIn(0L, 100L).toInt() / 10 * 10
    }
}

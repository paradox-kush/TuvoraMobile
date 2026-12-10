package com.nuvio.app.core.telemetry

import com.nuvio.app.core.telemetry.internal.SessionHealth
import com.nuvio.app.core.telemetry.internal.SessionMemoryPeaks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionMemoryPeaksTest {
    @Test
    fun `pss buckets at their edges`() {
        assertNull(SessionMemoryPeaks.pssBucket(0), "no sample")
        assertEquals("lt100", SessionMemoryPeaks.pssBucket(99), "99")
        assertEquals("100_200", SessionMemoryPeaks.pssBucket(100), "100")
        assertEquals("200_300", SessionMemoryPeaks.pssBucket(299), "299")
        assertEquals("300_400", SessionMemoryPeaks.pssBucket(300), "300")
        assertEquals("400_600", SessionMemoryPeaks.pssBucket(599), "599")
        assertEquals("600p", SessionMemoryPeaks.pssBucket(600), "600")
    }

    @Test
    fun `java percent rounds down to tens and clamps`() {
        assertEquals(60, SessionMemoryPeaks.javaPctBucket(67, 100), "67 percent")
        assertEquals(100, SessionMemoryPeaks.javaPctBucket(150, 100), "over max")
        assertNull(SessionMemoryPeaks.javaPctBucket(5, 0), "unknown max")
    }

    @Test
    fun `session health carries the peak buckets and resets them on commit`() {
        val h = SessionHealth(0L)
        h.count("x")
        h.noteMemory(javaMb = 40L, pssMb = 250L, javaMaxMb = 256L)
        h.noteMemory(javaMb = 130L, pssMb = 180L, javaMaxMb = 256L)
        val pending = h.snapshot(1L)!!
        assertEquals("200_300", pending.payload["mem_peak_pss_mb_bucket"], "pss peak")
        assertEquals(50, pending.payload["mem_peak_java_pct"], "java peak pct")
        h.commit(pending, 2L)
        h.count("y")
        val next = h.snapshot(3L)!!.payload
        assertNull(next["mem_peak_pss_mb_bucket"], "reset after commit")
        assertNull(next["mem_peak_java_pct"], "reset after commit")
    }
}

package com.nuvio.app.core.memory

import com.nuvio.app.core.memory.MemoryPressureSignalPolicy.Signal
import com.nuvio.app.core.memory.MemoryPressureSignalPolicy.SystemMemory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins which Android signal counts as foreground memory pressure on which API level, and the
 * debounce. Regression: before 12-10 nothing on Android called AppMemory.onPressure, so a
 * RUNNING_* trim seconds before a low-memory kill was only logged. kotlin.test twin of the TV
 * JUnit test (assertEquals(expected, actual, message) here).
 */
class MemoryPressureSignalPolicyTest {

    private val mb = 1024L * 1024L

    private fun mem(availMb: Long, thresholdMb: Long = 200, totalMb: Long = 2048, low: Boolean = false) =
        SystemMemory(lowMemory = low, availBytes = availMb * mb, thresholdBytes = thresholdMb * mb, totalBytes = totalMb * mb)

    @Test
    fun `running trims are pressure below api 34`() {
        for (level in listOf(5, 10, 15)) {
            assertEquals(Signal.PRESSURE, MemoryPressureSignalPolicy.fromTrimLevel(level, 33), "level $level on API 33")
            assertEquals(Signal.PRESSURE, MemoryPressureSignalPolicy.fromTrimLevel(level, 30), "level $level on API 30")
        }
    }

    @Test
    fun `ui hidden and background trims are never pressure`() {
        for (api in listOf(30, 33, 34, 36)) {
            assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromTrimLevel(20, api), "UI_HIDDEN on $api")
            assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromTrimLevel(40, api), "BACKGROUND on $api")
        }
    }

    @Test
    fun `trim levels are not the source from api 34`() {
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromTrimLevel(15, 34), "RUNNING_CRITICAL on 34")
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromTrimLevel(10, 35), "RUNNING_LOW on 35")
    }

    @Test
    fun `memory info is pressure on api 34 when low or near the threshold`() {
        assertEquals(Signal.PRESSURE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 900, low = true), 34), "lowMemory flag")
        assertEquals(Signal.PRESSURE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 200), 34), "at threshold")
        assertEquals(Signal.PRESSURE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 250), 35), "within 25 percent")
    }

    @Test
    fun `memory info relaxes with headroom and is silent in the hysteresis band`() {
        assertEquals(Signal.RELAX, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 400), 34), "twice the threshold")
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 300), 34), "band")
    }

    @Test
    fun `below api 34 memory info only relaxes so one event never counts twice`() {
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 150, low = true), 33), "pressured sample on 33")
        assertEquals(Signal.RELAX, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 1000), 33), "headroom on 33")
    }

    @Test
    fun `an untrustworthy reading is no signal`() {
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 10, thresholdMb = 0), 34), "zero threshold")
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 10, totalMb = 0), 34), "zero total")
        assertEquals(Signal.NONE, MemoryPressureSignalPolicy.fromSystemMemory(mem(availMb = 4096), 34), "avail above total")
    }

    @Test
    fun `debouncer admits at most one pressure per interval`() {
        val d = MemoryPressureSignalPolicy.Debouncer(minIntervalMs = 10_000L)
        assertEquals(Signal.PRESSURE, d.admit(Signal.PRESSURE, 1_000L), "first")
        assertEquals(Signal.NONE, d.admit(Signal.PRESSURE, 5_000L), "burst")
        assertEquals(Signal.NONE, d.admit(Signal.PRESSURE, 10_999L), "just inside")
        assertEquals(Signal.PRESSURE, d.admit(Signal.PRESSURE, 11_000L), "interval elapsed")
    }

    @Test
    fun `debouncer never swallows relax or none`() {
        val d = MemoryPressureSignalPolicy.Debouncer(minIntervalMs = 10_000L)
        d.admit(Signal.PRESSURE, 0L)
        assertEquals(Signal.RELAX, d.admit(Signal.RELAX, 1L), "relax")
        assertEquals(Signal.NONE, d.admit(Signal.NONE, 2L), "none")
        assertEquals(Signal.NONE, d.admit(Signal.PRESSURE, 3L), "relax does not reset the window")
    }

    @Test
    fun `the default interval is shorter than the 30 s sampler`() {
        // Two consecutive pressured samples must both reach the governor's 2-consecutive escalation.
        assertTrue(MemoryPressureSignalPolicy.MIN_PRESSURE_INTERVAL_MS < 30_000L, "default interval")
    }
}

package com.nuvio.app.features.sportsdetail

import com.nuvio.app.features.sportsdetail.internal.WinChanceRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DR-67 / UX379: the win-chance chart's y-window scales to the data, at least 20 points tall, snapped to 5s. */
class WinChanceRangeTest {
    private fun range(vararg v: Float) = WinChanceRange.forSeries(v.toList())

    @Test
    fun `a narrow 52 to 61 market gets a 45 to 70 window`() {
        val r = range(52f, 55f, 61f)
        assertEquals(WinChanceRange(45, 70), r)
        assertTrue(r.span >= 20, "window is at least 20 points")
    }

    @Test
    fun `the window always contains the data`() {
        for ((lo, hi) in listOf(52f to 61f, 2f to 9f, 93f to 99f, 30f to 48f, 0f to 100f, 41f to 41f)) {
            val r = range(lo, hi)
            assertTrue(r.low <= lo && r.high >= hi, "contains $lo..$hi but was $r")
            assertTrue(r.span >= 20, "span >= 20 for $lo..$hi but was $r")
            assertEquals(0, r.low % 5)
            assertEquals(0, r.high % 5)
        }
    }

    @Test
    fun `a low series slides up to zero instead of shrinking`() {
        assertEquals(WinChanceRange(0, 20), range(2f, 9f))
    }

    @Test
    fun `a high series slides down to 100 instead of shrinking`() {
        assertEquals(WinChanceRange(80, 100), range(93f, 99f))
    }

    @Test
    fun `a series spanning 60 points or more uses the full range`() {
        assertEquals(WinChanceRange(0, 100), range(10f, 85f))
        assertEquals(WinChanceRange(0, 100), range(20f, 80f))
    }

    @Test
    fun `a flat series gets 20 points around it`() {
        assertEquals(WinChanceRange(40, 60), range(50f, 50f))
    }

    @Test
    fun `an empty series is the full range`() {
        assertEquals(WinChanceRange.FULL, WinChanceRange.forSeries(emptyList()))
    }

    @Test
    fun `values map into the window and clamp at its edges`() {
        val r = WinChanceRange(45, 70)
        assertEquals(0f, r.fractionOf(0.45f), 0.0001f)
        assertEquals(1f, r.fractionOf(0.70f), 0.0001f)
        assertEquals(0.28f, r.fractionOf(0.52f), 0.0001f)
        assertEquals(0f, r.fractionOf(0.10f))
        assertEquals(1f, r.fractionOf(0.99f))
    }

    @Test
    fun `the even-chance line is only drawn inside the window`() {
        assertTrue(WinChanceRange(45, 70).contains(0.5f))
        assertFalse(WinChanceRange(0, 20).contains(0.5f))
        assertFalse(WinChanceRange(55, 75).contains(0.5f))
        assertTrue(WinChanceRange(20, 40).contains(1f / 3f))
        assertFalse(WinChanceRange(40, 60).contains(1f / 3f))
    }
}

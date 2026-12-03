package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LivePlaybackSpeedPolicyTest {

    @Test
    fun `speed is never offered at the live edge`() {
        assertFalse(LivePlaybackSpeedPolicy.allowsSpeed(isLive = true, isCatchUp = false, isTimeShifted = false))
    }

    @Test
    fun `speed is offered for catch-up and for a paused or rewound channel and for VOD`() {
        assertTrue(LivePlaybackSpeedPolicy.allowsSpeed(isLive = true, isCatchUp = true, isTimeShifted = false), "catch-up")
        assertTrue(LivePlaybackSpeedPolicy.allowsSpeed(isLive = true, isCatchUp = false, isTimeShifted = true), "time-shift")
        assertTrue(LivePlaybackSpeedPolicy.allowsSpeed(isLive = false, isCatchUp = false, isTimeShifted = false), "vod")
    }

    @Test
    fun `the live edge always runs at normal speed whatever was requested`() {
        assertEquals(1f, LivePlaybackSpeedPolicy.effectiveSpeed(2f, allowed = false, headroomMs = null))
        assertEquals(1f, LivePlaybackSpeedPolicy.effectiveSpeed(0.5f, allowed = false, headroomMs = 60_000L))
    }

    @Test
    fun `a fast time-shift drops to normal once it catches up with live`() {
        assertEquals(2f, LivePlaybackSpeedPolicy.effectiveSpeed(2f, allowed = true, headroomMs = 60_000L), "far behind")
        assertEquals(1f, LivePlaybackSpeedPolicy.effectiveSpeed(2f, allowed = true, headroomMs = 5_000L), "at headroom")
        assertEquals(1f, LivePlaybackSpeedPolicy.effectiveSpeed(1.25f, allowed = true, headroomMs = 0L), "at the edge")
    }

    @Test
    fun `a slow time-shift keeps its speed near the edge because it only adds headroom`() {
        assertEquals(0.75f, LivePlaybackSpeedPolicy.effectiveSpeed(0.75f, allowed = true, headroomMs = 1_000L))
    }

    @Test
    fun `a finished recording keeps any speed to its end`() {
        assertEquals(2f, LivePlaybackSpeedPolicy.effectiveSpeed(2f, allowed = true, headroomMs = null))
    }

    @Test
    fun `a platform's own slower speed passes through behind the edge`() {
        assertEquals(0.25f, LivePlaybackSpeedPolicy.effectiveSpeed(0.25f, allowed = true, headroomMs = 1_000L))
    }

    @Test
    fun `the speed pill cycles through the list and wraps`() {
        assertEquals(1.25f, LivePlaybackSpeedPolicy.next(1f))
        assertEquals(0.5f, LivePlaybackSpeedPolicy.next(2f), "wraps after the fastest")
        assertEquals(1.25f, LivePlaybackSpeedPolicy.next(1.0000001f), "engine float noise")
        assertEquals(1.5f, LivePlaybackSpeedPolicy.next(1.3f), "off-list speed goes to the next listed one")
    }

    @Test
    fun `a finished replay has no live end and an airing one is bounded by now`() {
        val start = 1_000_000L
        assertEquals(null, LivePlaybackSpeedPolicy.replayHeadroomMs(start, windowEndMs = start + 3_600_000L, positionMs = 0L, nowMs = start + 7_200_000L, edgeGuardMs = 120_000L))
        // 30 min aired, 2 min guard, playhead at 20 min: 8 min of headroom.
        assertEquals(480_000L, LivePlaybackSpeedPolicy.replayHeadroomMs(start, windowEndMs = start + 3_600_000L, positionMs = 1_200_000L, nowMs = start + 1_800_000L, edgeGuardMs = 120_000L))
        assertEquals(0L, LivePlaybackSpeedPolicy.replayHeadroomMs(start, windowEndMs = start + 3_600_000L, positionMs = 1_790_000L, nowMs = start + 1_800_000L, edgeGuardMs = 120_000L), "never negative")
    }
}

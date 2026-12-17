package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MpvStartPositionTest {

    @Test
    fun a_resume_is_delivered_as_a_load_time_start_option() {
        // B59b: the resume must travel with loadfile, not as a later seek mpv may reject.
        assertEquals("start=99.240", MpvStartPosition.loadOption(99_240L, isLiveStream = false))
        assertEquals("start=0.005", MpvStartPosition.loadOption(5L, isLiveStream = false))
        assertEquals("start=754.000", MpvStartPosition.loadOption(754_000L, isLiveStream = false))
    }

    @Test
    fun no_position_means_play_from_the_start() {
        assertNull(MpvStartPosition.loadOption(null, isLiveStream = false))
        assertNull(MpvStartPosition.loadOption(0L, isLiveStream = false))
        assertNull(MpvStartPosition.loadOption(-1L, isLiveStream = false))
    }

    @Test
    fun live_streams_never_carry_a_start_offset() {
        assertNull(MpvStartPosition.loadOption(99_240L, isLiveStream = true))
    }

    @Test
    fun a_percent_only_resume_loads_at_that_share_of_the_stream() {
        assertEquals("start=42.5000%", MpvStartPosition.loadOption(null, isLiveStream = false, startFraction = 0.425f))
        assertEquals("start=3.1250%", MpvStartPosition.loadOption(0L, isLiveStream = false, startFraction = 0.03125f))
    }

    @Test
    fun a_known_position_wins_over_the_percent() {
        assertEquals("start=99.240", MpvStartPosition.loadOption(99_240L, isLiveStream = false, startFraction = 0.5f))
    }

    @Test
    fun no_percent_offset_for_live_or_out_of_range_shares() {
        assertNull(MpvStartPosition.loadOption(null, isLiveStream = true, startFraction = 0.5f))
        assertNull(MpvStartPosition.loadOption(null, isLiveStream = false, startFraction = 0f))
        assertNull(MpvStartPosition.loadOption(null, isLiveStream = false, startFraction = 1f))
    }
}

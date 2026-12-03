package com.tuvora.tvos.screens

import com.nuvio.app.features.livetv.StreamQuality
import com.nuvio.app.features.livetv.StreamQualityBadges.RecheckOutcome
import com.nuvio.app.features.livetv.StreamQualityProbePolicy.Refusal
import com.nuvio.app.features.livetv.StreamResolutionClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** kotlin.test argument order: assertEquals(expected, actual, message). */
class TvStreamQualityTextTest {
    @Test
    fun `an updated recheck names the new badge`() {
        assertEquals(
            "Sport 1 now shows FHD 50",
            TvStreamQualityText.recheckMessage(RecheckOutcome.Updated(StreamQuality(StreamResolutionClass.FHD, 50)), "Sport 1"),
            "updated",
        )
    }

    @Test
    fun `a refused recheck says the badge updates on the next play`() {
        val text = TvStreamQualityText.recheckMessage(RecheckOutcome.OnNextPlay(Refusal.SINGLE_USE_SOURCE), "Sport 1")
        assertTrue(text.contains("next time it plays"), "stalker and xtream wait for playback")
        val soon = TvStreamQualityText.recheckMessage(RecheckOutcome.OnNextPlay(Refusal.TOO_SOON), "Sport 1")
        assertTrue(soon.contains("moments ago"), "rate limit is explained")
    }
}

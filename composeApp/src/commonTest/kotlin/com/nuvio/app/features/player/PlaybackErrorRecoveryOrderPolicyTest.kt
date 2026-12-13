package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner report 12-13 (support code ZCW9BCYB, 1.29.1): an Xtream movie failed to open in libmpv as "unsupported" and the
 * player showed the error without ever trying ExoPlayer. The IPTV link refresh claimed the error first, got the same
 * Xtream URL back and ended the chain, so the (default-on) engine switch was unreachable for every IPTV source.
 */
class PlaybackErrorRecoveryOrderPolicyTest {
    @Test
    fun anIptvFormatFailureTriesTheOtherEngineBeforeRefreshingTheLink() {
        assertTrue(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(PlaybackFailureCategoryPolicy.UNSUPPORTED, isIptvSource = true))
        assertTrue(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(PlaybackFailureCategoryPolicy.DECODER, isIptvSource = true))
    }

    @Test
    fun anIptvAuthOrNetworkFailureRefreshesTheLinkFirst() {
        for (category in listOf("http_401", "http_403", "http_404", PlaybackFailureCategoryPolicy.NETWORK, PlaybackFailureCategoryPolicy.TIMEOUT, PlaybackFailureCategoryPolicy.UNKNOWN)) {
            assertFalse(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(category, isIptvSource = true), category)
        }
    }

    @Test
    fun addOnSourcesKeepUpstreamsOrder() {
        // Add-on / debrid: an expired link often serves an HTML page that reads as "unsupported"; refresh and next source come first.
        assertFalse(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(PlaybackFailureCategoryPolicy.UNSUPPORTED, isIptvSource = false))
        assertFalse(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(PlaybackFailureCategoryPolicy.DECODER, isIptvSource = false))
    }

    @Test
    fun libmpvsUnrecognizedFormatTextIsAFormatFailure() {
        val category = PlaybackFailureCategoryPolicy.categorize("Failed to open: unrecognized file format")
        assertTrue(PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(category, isIptvSource = true))
    }
}

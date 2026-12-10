package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Lab S7c / B298 (2026-11-25 phone r2, 2026-12-07 TV): a Stalker `.m3u8` that answers an HTML page while the `.ts`
 * form of the stream works. The phone re-minted and re-requested the `.m3u8` five times ("Reconnecting… attempt 4 of
 * 5") and never tried `.ts`. Twin of NuvioTV's LiveFormatLadderPolicy sibling rule.
 */
class LiveFormatStepPolicyTest {

    private val stalker = "http://portal.example/s7/c/S5/live.m3u8"
    private val xtream = "http://panel.example:8080/live/user/pass/104.m3u8"

    private fun next(
        url: String? = stalker,
        singleUse: Boolean = true,
        formatFailure: Boolean = true,
        openFailedWithoutText: Boolean = false,
        tried: Set<LiveFormatStepPolicy.Step> = emptySet(),
    ) = LiveFormatStepPolicy.next(url, singleUse, formatFailure, openFailedWithoutText, tried)

    @Test
    fun s7cAnUnreadableM3u8TriesTheTsFormOnce() {
        assertEquals(LiveFormatStepPolicy.Step.TS_FORM, next())
        assertNull(next(tried = setOf(LiveFormatStepPolicy.Step.TS_FORM)), "at most once per channel")
    }

    @Test
    fun anOpenThatEndedWithNoTextAlsoTriesTheTsForm() {
        // Android/iOS libmpv end a failed open with END_FILE "loading failed" and no text.
        assertEquals(LiveFormatStepPolicy.Step.TS_FORM, next(formatFailure = false, openFailedWithoutText = true))
    }

    @Test
    fun aNamedNetworkOrProviderFailureIsNotAFormatProblem() {
        assertNull(next(formatFailure = false, openFailedWithoutText = false))
    }

    @Test
    fun noTsFormMeansNoStep() {
        assertNull(next(url = "http://portal.example/s7/b/S3/stream"))
        assertNull(next(url = "http://portal.example/s7/d/S7/live.ts"))
        assertNull(next(url = null))
    }

    @Test
    fun theTsFormOfAMintedLinkKeepsItsQuery() {
        assertEquals("http://portal.example/s7/c/S6/live.ts", LiveFormatStepPolicy.tsFormOf("http://portal.example/s7/c/S6/live.m3u8", singleUse = true))
        assertEquals(
            "http://portal.example/play/live.php?mac=00&stream=12&extension=ts&play_token=t",
            LiveFormatStepPolicy.tsFormOf("http://portal.example/play/live.php?mac=00&stream=12&extension=m3u8&play_token=t", singleUse = true),
        )
    }

    @Test
    fun aReusableLinkGetsATsFormOnlyInTheXtreamShape() {
        assertEquals("http://panel.example:8080/live/user/pass/104.ts", LiveFormatStepPolicy.tsFormOf(xtream, singleUse = false))
        assertEquals(
            "http://panel.example/user/pass/7.ts?token=1",
            LiveFormatStepPolicy.tsFormOf("http://panel.example/user/pass/7.m3u8?token=1", singleUse = false),
        )
        assertNull(LiveFormatStepPolicy.tsFormOf("http://cdn.example/stream/channel.m3u8", singleUse = false))
        assertEquals(LiveFormatStepPolicy.Step.TS_FORM, next(url = xtream, singleUse = false))
    }

    @Test
    fun applyRewritesOnlyForTheTsStep() {
        assertEquals("http://portal.example/s7/c/S6/live.ts", LiveFormatStepPolicy.apply(LiveFormatStepPolicy.Step.TS_FORM, "http://portal.example/s7/c/S6/live.m3u8", singleUse = true))
        // A fresh link that no longer has an .m3u8 form is opened as it is.
        assertEquals("http://portal.example/x/S6/live.ts", LiveFormatStepPolicy.apply(LiveFormatStepPolicy.Step.TS_FORM, "http://portal.example/x/S6/live.ts", singleUse = true))
    }
}

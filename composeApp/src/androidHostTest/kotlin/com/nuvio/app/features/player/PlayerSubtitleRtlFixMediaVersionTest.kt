package com.nuvio.app.features.player

import androidx.media3.common.MediaLibraryInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Fails on Media3 bump so SubtitlePainter BiDi interaction (1.9.0+ BidiUtils.wrapText) is re-checked.
 *
 * Tuvora ships its own Media3 1.11.0 build (composeApp/libs/MANIFEST.txt), not upstream's 1.8.0. Its SubtitlePainter
 * wraps any cue with RTL text in `BidiFormatter.unicodeWrap(line, LTR)` (media3-engine/engine-1.11.0
 * SubtitlePainter.java:194). Read at sync 21 (2026-12-17); the on-device RTL pass (Arabic + Hebrew add-on subtitles,
 * built-in and sidecar) is still owed — see the sync-21 report. Bump this only after re-checking that.
 */
class PlayerSubtitleRtlFixMediaVersionTest {

    @Test
    fun media3VersionIsReviewedForBidiBehaviour() {
        assertEquals(
            "Media3 version changed: re-verify SubtitlePainter / BidiUtils.wrapText interaction with PlayerSubtitleRtlFix.",
            "1.11.0",
            MediaLibraryInfo.VERSION
        )
    }
}

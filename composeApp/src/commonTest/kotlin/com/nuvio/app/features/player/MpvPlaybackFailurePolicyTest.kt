package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MpvPlaybackFailurePolicyTest {
    private val known = listOf(
        "loading failed",
        "audio output initialization failed",
        "video output initialization failed",
        "no audio or video data played",
        "unrecognized file format",
        "not supported",
    )

    // What the iPhone/iPad Swift bridge reported before this change, and still reports as the engine text.
    private val iosEngineText = "[ffmpeg/demuxer] mov: moov atom not found\n[mpv] loading failed"
    private val explanation = "The stream server is currently unavailable. Try a different source."

    @Test fun `every mpv_error_string end-file value is kept`() {
        for (phrase in known) {
            assertEquals(phrase, MpvPlaybackFailurePolicy.fromEndFile("error", phrase)?.fileError, phrase)
            assertEquals(phrase, MpvPlaybackFailurePolicy.fromBridge(phrase)?.fileError, phrase)
        }
    }

    @Test fun `text outside the libmpv closed vocabulary never reaches the screen or the log`() {
        val raw = "failed http://panel.example.test:8080/live/user/pass/123.ts?token=abc"
        val leaked = MpvPlaybackFailurePolicy.fromBridge(raw)
        assertEquals(MpvPlaybackFailure(null), leaked, "still a failure")
        val line = MpvPlaybackFailurePolicy.logLine(leaked!!, httpStatus = null)
        // "httpStatus=" is the line's own label; the leak to catch is the URL, host or token.
        assertFalse(line.contains("http://") || line.contains("token") || line.contains("panel"), "leaked: $line")
        assertEquals(MpvPlaybackFailure(null), MpvPlaybackFailurePolicy.fromEndFile("error", raw))
    }

    @Test fun `only reason error is a failure`() {
        assertNull(MpvPlaybackFailurePolicy.fromEndFile("eof", "loading failed"), "eof")
        assertNull(MpvPlaybackFailurePolicy.fromEndFile(null, null), "blank")
        assertEquals(
            MpvPlaybackFailure("loading failed"),
            MpvPlaybackFailurePolicy.fromEndFile("ERROR", " Loading Failed "),
            "case and spaces",
        )
    }

    @Test fun `a bridge with no error end-file reports no failure`() {
        assertNull(MpvPlaybackFailurePolicy.fromBridge(""), "empty")
        assertNull(MpvPlaybackFailurePolicy.fromBridge("   "), "blank")
        assertNull(MpvPlaybackFailurePolicy.fromBridge(null), "no capability")
    }

    @Test fun `each reason maps to the explanation the viewer reads`() {
        fun kind(fileError: String?) = MpvPlaybackFailurePolicy.kind(MpvPlaybackFailure(fileError))
        assertEquals(MpvNonHttpExplanationKind.InvalidContent, kind("unrecognized file format"), "unreadable content")
        assertEquals(MpvNonHttpExplanationKind.InvalidContent, kind("no audio or video data played"), "nothing played")
        assertEquals(MpvNonHttpExplanationKind.UnsupportedFormat, kind("audio output initialization failed"), "audio output")
        assertEquals(MpvNonHttpExplanationKind.UnsupportedFormat, kind("video output initialization failed"), "video output")
        assertEquals(MpvNonHttpExplanationKind.UnsupportedFormat, kind("not supported"), "not supported")
        assertEquals(MpvNonHttpExplanationKind.OpenFailed, kind("loading failed"), "loading failed")
        assertEquals(MpvNonHttpExplanationKind.OpenFailed, kind(null), "unknown")
    }

    // Regression (iPhone/iPad): a failed video showed only the engine's "[mpv] loading failed" with no reason.
    @Test fun `a failed video leads with the readable reason and keeps the detail under it`() {
        val shown = MpvPlaybackFailurePolicy.vodMessage(
            engineMessage = iosEngineText,
            failure = MpvPlaybackFailure("loading failed"),
            isLive = false,
            explanation = explanation,
        )
        assertEquals("$explanation\n\n$iosEngineText", shown)
        assertTrue(shown.startsWith(explanation), "reason first: $shown")
    }

    @Test fun `an HTTP status keeps its own hint`() {
        val engine = "[ffmpeg] http: HTTP error 403 Forbidden\n[mpv] loading failed"
        val failure = MpvPlaybackFailure("loading failed")
        assertFalse(MpvPlaybackFailurePolicy.explainsVod(failure, engine, isLive = false))
        assertEquals(engine, MpvPlaybackFailurePolicy.vodMessage(engine, failure, isLive = false, explanation = explanation))
    }

    @Test fun `live keeps its own reason policies`() {
        val failure = MpvPlaybackFailure("loading failed")
        assertFalse(MpvPlaybackFailurePolicy.explainsVod(failure, iosEngineText, isLive = true))
        assertEquals(
            iosEngineText,
            MpvPlaybackFailurePolicy.vodMessage(iosEngineText, failure, isLive = true, explanation = explanation),
        )
    }

    @Test fun `no libmpv failure leaves the text alone`() {
        assertEquals(
            iosEngineText,
            MpvPlaybackFailurePolicy.vodMessage(iosEngineText, failure = null, isLive = false, explanation = explanation),
        )
        val once = MpvPlaybackFailurePolicy.vodMessage(iosEngineText, MpvPlaybackFailure("loading failed"), false, explanation)
        assertEquals(once, MpvPlaybackFailurePolicy.vodMessage(once, MpvPlaybackFailure("loading failed"), false, explanation), "said once")
    }

    @Test fun `the readable reason does not change how the failure is categorised`() {
        // The phone runtime picks source fallback and engine failover from the shown text's category.
        for ((fileError, engine) in listOf(
            "loading failed" to "[mpv] loading failed",
            "unrecognized file format" to "[mpv] unrecognized file format",
            "video output initialization failed" to "[mpv] video output initialization failed",
        )) {
            val failure = MpvPlaybackFailure(fileError)
            for (reason in listOf(
                explanation,
                "This stream uses a format your device may not support. Try a different source.",
                "Source error: The stream source returned invalid or unplayable content. The link may have expired or " +
                    "the server returned an error page instead of video.\n\nTry a different source.",
            )) {
                val shown = MpvPlaybackFailurePolicy.vodMessage(engine, failure, isLive = false, explanation = reason)
                assertEquals(
                    PlaybackFailureCategoryPolicy.categorize(engine),
                    PlaybackFailureCategoryPolicy.categorize(shown),
                    "category moved for $fileError",
                )
            }
        }
    }

    @Test fun `log line is closed vocabulary`() {
        assertEquals(
            "MPV_PLAYBACK_FAILURE: file_error=loading_failed httpStatus=403",
            MpvPlaybackFailurePolicy.logLine(MpvPlaybackFailure("loading failed"), httpStatus = 403),
        )
        assertEquals(
            "MPV_PLAYBACK_FAILURE: file_error=n/a httpStatus=n/a",
            MpvPlaybackFailurePolicy.logLine(MpvPlaybackFailure(null), httpStatus = null),
        )
    }
}

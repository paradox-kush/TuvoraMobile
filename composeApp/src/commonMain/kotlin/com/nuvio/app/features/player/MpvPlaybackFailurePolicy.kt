package com.nuvio.app.features.player

import com.nuvio.app.core.analytics.LiveReconnectReasonPolicy

/**
 * An explicit libmpv end-file failure. [fileError] is libmpv's own reason, `mpv_error_string()` of the END_FILE
 * error (the `file_error` key of the end-file node): a closed set of fixed phrases (mpv `player/client.c`
 * `err_table`). Anything else is dropped to null, so no URL, host or token in other engine text can reach the
 * screen or a log line through it.
 *
 * Same rule as NuvioTV's `MpvPlaybackFailurePolicy` (b7e1f899f); Android phone reads `file_error` in
 * PlayerEngine.android.kt, iPhone/iPad and Apple TV get it from the Swift bridge
 * (`NuvioPlayerEndFileBridge`, iosMain).
 */
data class MpvPlaybackFailure(val fileError: String?)

/** Which plain-language reason a failure without an HTTP status gets (ported from NuvioTV). */
enum class MpvNonHttpExplanationKind {
    /** The source answered with something that is not video (an error page, an empty file). */
    InvalidContent,
    /** The device could not open an output or decoder for this stream. */
    UnsupportedFormat,
    /** The open failed and nothing names why. */
    OpenFailed,
}

/**
 * The explanation kind for an mpv failure. [logLine] lets Android's filtered log lines refine it; iPhone, iPad
 * and Apple TV pass null and stay on libmpv's closed vocabulary.
 */
internal fun mpvNonHttpExplanationKind(fileError: String?, logLine: String?): MpvNonHttpExplanationKind {
    val file = fileError?.trim()?.lowercase().orEmpty()
    val log = logLine?.lowercase().orEmpty()
    if (file == "unrecognized file format" ||
        file == "no audio or video data played" ||
        log.contains("unrecognized file format")
    ) {
        return MpvNonHttpExplanationKind.InvalidContent
    }
    if (file == "audio output initialization failed" ||
        file == "video output initialization failed" ||
        file == "not supported" ||
        log.contains("codec") ||
        log.contains("decoder") ||
        log.contains("hwdec")
    ) {
        return MpvNonHttpExplanationKind.UnsupportedFormat
    }
    return MpvNonHttpExplanationKind.OpenFailed
}

object MpvPlaybackFailurePolicy {
    /** mpv `err_table` values that can end a file (player/client.c, `mpv_error_string`). */
    private val KNOWN_FILE_ERRORS = setOf(
        "loading failed",
        "audio output initialization failed",
        "video output initialization failed",
        "no audio or video data played",
        "unrecognized file format",
        "not supported",
    )

    /** Only an explicit libmpv error is a failure; eof, stop, quit and playlist redirects are not. */
    fun fromEndFile(reason: String?, fileError: String?): MpvPlaybackFailure? {
        if (!reason.orEmpty().trim().equals("error", ignoreCase = true)) return null
        return MpvPlaybackFailure(knownFileError(fileError))
    }

    /**
     * The failure a Swift bridge reported: its last error end-file's `mpv_error_string()`, or blank when the file
     * did not end in error (the bridge checks `MPV_END_FILE_REASON_ERROR` itself and passes the phrase through).
     */
    fun fromBridge(lastErrorFileError: String?): MpvPlaybackFailure? =
        lastErrorFileError?.takeIf { it.isNotBlank() }?.let { MpvPlaybackFailure(knownFileError(it)) }

    private fun knownFileError(fileError: String?): String? =
        fileError?.trim()?.lowercase()?.takeIf { it in KNOWN_FILE_ERRORS }

    /** Which explanation the viewer reads. */
    fun kind(failure: MpvPlaybackFailure): MpvNonHttpExplanationKind =
        mpvNonHttpExplanationKind(failure.fileError, logLine = null)

    /**
     * Whether the viewer's reason comes from [failure]: an mpv failure with no HTTP status in [engineMessage].
     * A status has its own, sharper hint ([StreamHttpStatusHintPolicy]); live keeps its own reason policies.
     */
    fun explainsVod(failure: MpvPlaybackFailure?, engineMessage: String?, isLive: Boolean): Boolean =
        failure != null && !isLive && LiveReconnectReasonPolicy.httpStatusIn(engineMessage) == null

    /**
     * The VOD error text: the readable [explanation] first, the engine's detail under it (the Android phone shape,
     * `prependMpvStatusExplanation`). Unchanged when [explainsVod] is false or the text already says it.
     */
    fun vodMessage(
        engineMessage: String,
        failure: MpvPlaybackFailure?,
        isLive: Boolean,
        explanation: String,
    ): String {
        if (!explainsVod(failure, engineMessage, isLive)) return engineMessage
        val reason = explanation.trim()
        val detail = engineMessage.trim()
        if (reason.isEmpty() || detail.contains(reason)) return engineMessage
        if (detail.isEmpty()) return reason
        return "$reason\n\n$detail"
    }

    /** Diagnostics line: closed vocabulary only, never engine text. */
    fun logLine(failure: MpvPlaybackFailure, httpStatus: Int?): String =
        "MPV_PLAYBACK_FAILURE: file_error=${failure.fileError?.replace(' ', '_') ?: "n/a"} " +
            "httpStatus=${httpStatus ?: "n/a"}"
}

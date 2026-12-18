package com.nuvio.app.features.player

/**
 * The resume position handed to mpv AT LOAD TIME, as its per-file `start=` option
 * (`loadfile <url> replace -1 start=<seconds>`).
 *
 * mpv rejects a `seek` issued before playback is initialised (`cmd_seek` fails while
 * `!playback_initialized`), so the post-load seek the runtime used to fire could be dropped and the
 * resumed title started at 0:00 (B59b; reproduced on the iOS simulator 2026-09-27). `start=` is the
 * documented way to open a file mid-way — TV mpv and Desktop already load this way.
 */
internal object MpvStartPosition {

    /**
     * The `start=` load option for [initialPositionMs], or null to play from the beginning. With no
     * position, a percent-only resume ([startFraction], 0..1 of the stream's own duration) loads as
     * `start=N%` (upstream 770e68caf), so the first frame shown is already the resume point.
     */
    fun loadOption(initialPositionMs: Long?, isLiveStream: Boolean, startFraction: Float? = null): String? {
        if (isLiveStream) return null
        val ms = initialPositionMs?.takeIf { it > 0L }
        if (ms != null) return "start=${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"
        val fraction = startFraction?.takeIf { it > 0f && it < 1f } ?: return null
        // Four decimals of a percent, as upstream's String.format("%.4f%%"), without a JVM formatter.
        val tenThousandths = kotlin.math.round(fraction.toDouble() * 1_000_000.0).toLong()
        return "start=${tenThousandths / 10_000}.${(tenThousandths % 10_000).toString().padStart(4, '0')}%"
    }

    /**
     * The load option for a player's resume request: a position wins; with none, a percent-only resume
     * ([initialProgressFraction]) loads as `start=N%`. Android libmpv and iOS/Apple TV libmpv both
     * use this, so a percent resume opens at the resume point instead of relying on a post-load seek.
     */
    fun resumeLoadOption(initialPositionMs: Long?, initialProgressFraction: Float?, isLiveStream: Boolean): String? =
        loadOption(
            initialPositionMs = initialPositionMs,
            isLiveStream = isLiveStream,
            startFraction = initialProgressFraction.resumeStartFraction(initialPositionMs?.takeIf { it > 0L } ?: 0L),
        )
}

/** A percent-only resume fraction, only when no position is known and it lies strictly inside 0..1. */
internal fun Float?.resumeStartFraction(startPositionMs: Long): Float? =
    this?.takeIf { startPositionMs <= 0L && it > 0f && it < 1f }

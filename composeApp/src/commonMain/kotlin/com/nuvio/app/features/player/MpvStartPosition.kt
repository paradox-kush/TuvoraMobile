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
}

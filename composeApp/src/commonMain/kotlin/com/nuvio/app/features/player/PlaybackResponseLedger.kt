package com.nuvio.app.features.player

import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import kotlin.concurrent.Volatile

/**
 * What the stream's server last answered the player with, as two closed classes: its `Content-Type`
 * ([PlaybackFailureProps.contentTypeClass]) and the shape of its first bytes ([PlaybackFailureProps.bodyClass]).
 *
 * Owner report 12-13 (ZCW9BCYB): an Xtream movie failed as "unsupported" and the report could not say whether the
 * provider sent a video at all (an expired line or a refused agent answers with an HTML page). This answers it with
 * NO extra request: the player's own HTTP stack notes its responses here (Android: the ExoPlayer OkHttp stack), so an
 * Xtream line's connection count and a Stalker link's single use are untouched. Neither the header value nor the bytes
 * are kept; only their classes, and only for [FRESH_MS].
 *
 * Engines that fetch through their own stack (libmpv's FFmpeg, AVPlayer) cannot note anything, so their failure line
 * carries no response classes rather than a guess.
 */
class PlaybackResponseLedger {
    private class Noted(val atMs: Long, val contentTypeClass: String, val bodyClass: String)

    @Volatile
    private var last: Noted? = null

    /** A new playback: whatever an earlier stream answered no longer describes this one. */
    fun begin() {
        last = null
    }

    fun note(nowMs: Long, contentType: String?, head: ByteArray) {
        last = Noted(nowMs, PlaybackFailureProps.contentTypeClass(contentType), PlaybackFailureProps.bodyClass(head))
    }

    /** `content_type_class` + `body_class` of the last answer, or empty when there is none or it is stale. */
    fun factsAt(nowMs: Long): Map<String, String> {
        val noted = last ?: return emptyMap()
        if (nowMs - noted.atMs !in 0..FRESH_MS) return emptyMap()
        return mapOf("content_type_class" to noted.contentTypeClass, "body_class" to noted.bodyClass)
    }

    companion object {
        /** Long enough to span an open that fails after its retries; short enough that a later failure never borrows it. */
        const val FRESH_MS: Long = 2 * 60 * 1000L

        /** How many leading bytes the sniffing stack peeks: enough for a BOM, whitespace and any magic or tag. */
        const val HEAD_BYTES: Long = 64L

        /** The one ledger the Android ExoPlayer stack writes and its failure recorder reads. */
        val shared: PlaybackResponseLedger = PlaybackResponseLedger()
    }
}

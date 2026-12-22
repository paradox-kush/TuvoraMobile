package com.nuvio.app.features.player

import com.nuvio.app.core.telemetry.api.DiagArea
import com.nuvio.app.core.telemetry.api.DiagEntry
import com.nuvio.app.core.telemetry.api.PlaybackFailureContext
import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.core.telemetry.api.FailureReason
import com.nuvio.app.core.telemetry.api.PlaybackEngine
import com.nuvio.app.core.telemetry.api.PlaybackKind
import com.nuvio.app.core.telemetry.api.PlaybackSignal

/**
 * A playback failure as a flight-recorder entry, so a "won't play" report says WHY.
 *
 * Phone 1.21.0: a report for an add-on movie had a trail of screen changes ending at `player`, with nothing about the
 * failure. NuvioTV's trail carries failure code, engine and phase; this is the same intent with the phone's engines.
 *
 * Closed fields only: `surface` (vod/live/catchup), `engine`, `category` ([PlaybackFailureCategoryPolicy]) and
 * `phase` (open = no frame yet, playing = failed after playback started). Never the stream URL, title, provider or
 * the engine's message text — the message is read here, on the device, and only its category leaves.
 */
object PlaybackFailureTrail {
    const val CODE = "playback_failed"

    enum class Surface { VOD, LIVE, CATCHUP }
    enum class Phase { OPEN, PLAYING }

    private val engines = setOf("exoplayer", "libmpv", "avplayer", "vlc", "mpv")

    fun surfaceOf(streamType: String?, isCatchUpPlayback: Boolean): Surface = when {
        isCatchUpPlayback -> Surface.CATCHUP
        streamType?.trim()?.lowercase() == "live" -> Surface.LIVE
        else -> Surface.VOD
    }

    /** The engine label as one of a fixed set; anything else is `other`. */
    fun engineCode(engine: String): String = engine.trim().lowercase().takeIf { it in engines } ?: "other"

    /**
     * [extras] are the playback-telemetry failure properties (`ext_class`, `res_class`, `http_class`, `attempt_n`; see
     * `PlaybackFailureProps`): closed classes and a count, never the facts they were derived from.
     */
    fun entry(
        nowMs: Long,
        surface: Surface,
        engine: String,
        category: String,
        phase: Phase,
        extras: Map<String, Any> = emptyMap(),
    ): DiagEntry =
        DiagEntry(
            atMs = nowMs,
            area = DiagArea.PLAYBACK,
            code = CODE,
            fields = linkedMapOf<String, Any>(
                "surface" to surface.name.lowercase(),
                "engine" to engineCode(engine),
                "category" to category,
                "phase" to phase.name.lowercase(),
            ).also { it.putAll(extras) },
        )
}

/**
 * Turns an engine's failure text into a closed category. The text is the engine's own (ExoPlayer's display message ends
 * in its `[ERROR_CODE_…]` name, mpv's carries `HTTP error NNN` and its file_error/log line); it is read locally and the
 * result is always one of: `http_<status>`, network, timeout, decoder, unsupported, source_not_found, empty_response,
 * open_failed, unknown.
 */
object PlaybackFailureCategoryPolicy {
    const val NETWORK = "network"
    const val TIMEOUT = "timeout"
    const val DECODER = "decoder"
    const val UNSUPPORTED = "unsupported"
    const val SOURCE_NOT_FOUND = "source_not_found"
    /** B344: the server answered and closed with nothing (FFmpeg "End of file" / "Stream ends prematurely"). */
    const val EMPTY_RESPONSE = "empty_response"
    /** B344: libmpv's bare "loading failed", with no cause logged: an open that failed, not an unknown text. */
    const val OPEN_FAILED = "open_failed"
    const val UNKNOWN = "unknown"

    private val httpStatus = Regex("""\bhttp(?:\s+error)?\s+([1-5][0-9]{2})\b""", RegexOption.IGNORE_CASE)
    private val exoCode = Regex("""\bERROR_CODE_([A-Z0-9_]+)""")

    private val timeoutWords = listOf("timed out", "timeout", "time out")
    private val networkWords = listOf(
        "failed to resolve", "could not resolve", "name or service not known", "unknown host", "connection refused",
        "connection reset", "network is unreachable", "no route to host", "network error", "tls", "ssl", "certificate",
        "broken pipe", "input/output error",
    )
    private val emptyResponseWords = listOf("end of file", "stream ends prematurely")
    private val unsupportedWords = listOf(
        "unrecognized file format", "not supported", "unsupported", "invalid data found", "no audio or video data played",
    )
    private val decoderWords = listOf(
        "decoder", "codec", "hwdec", "mediacodec", "video output initialization failed", "audio output initialization failed",
    )
    private val notFoundWords = listOf("no such file", "not found")

    /**
     * One part of the format line `mpvCodecContextLine` adds under an mpv error ("vo gpu, hwdec mediacodec"). It
     * describes what mpv was set up with, not what failed: it always names the hwdec, so reading it made every
     * failure without an HTTP status a "decoder" one. mpv's own "video output initialization failed" is not one.
     */
    private val contextPart = Regex("""^(?:(?:vo|hwdec|decoder) \S.*|(?:video|audio) (?!output\b)\S.*)$""")

    private fun withoutCodecContext(text: String): String =
        text.lineSequence().filterNot { line -> line.split(", ").any { contextPart.matches(it.trim()) } }.joinToString("\n")

    fun categorize(message: String?): String {
        val text = withoutCodecContext(message.orEmpty())
        if (text.isBlank()) return UNKNOWN
        httpStatus.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { return "http_$it" }
        exoCode.find(text)?.groupValues?.get(1)?.let { return fromExoCodeName(it) }
        val lower = text.lowercase()
        return when {
            timeoutWords.any(lower::contains) -> TIMEOUT
            networkWords.any(lower::contains) -> NETWORK
            unsupportedWords.any(lower::contains) -> UNSUPPORTED
            decoderWords.any(lower::contains) -> DECODER
            notFoundWords.any(lower::contains) -> SOURCE_NOT_FOUND
            emptyResponseWords.any(lower::contains) -> EMPTY_RESPONSE
            "loading failed" in lower -> OPEN_FAILED
            else -> UNKNOWN
        }
    }

    /** Media3 `PlaybackException.errorCodeName` without its `ERROR_CODE_` prefix (a stable public constant name). */
    private fun fromExoCodeName(name: String): String = when {
        name == "IO_NETWORK_CONNECTION_TIMEOUT" || name == "TIMEOUT" -> TIMEOUT
        name == "IO_NETWORK_CONNECTION_FAILED" || name == "IO_CLEARTEXT_NOT_PERMITTED" -> NETWORK
        name == "IO_FILE_NOT_FOUND" -> SOURCE_NOT_FOUND
        name == "DECODING_FORMAT_UNSUPPORTED" || name == "DECODING_FORMAT_EXCEEDS_CAPABILITIES" -> UNSUPPORTED
        name == "IO_INVALID_HTTP_CONTENT_TYPE" || name.startsWith("PARSING_") || name.startsWith("DRM_") -> UNSUPPORTED
        name.startsWith("DECODER_") || name.startsWith("DECODING_") || name.startsWith("AUDIO_TRACK_") -> DECODER
        else -> UNKNOWN
    }
}

/**
 * One per player surface. Remembers whether a frame has shown (the phase) and writes one trail entry per distinct
 * failure report: the iOS and Apple TV engines are polled, and a failure stays reported across polls.
 */
class PlaybackFailureTrailRecorder(
    private val surface: PlaybackFailureTrail.Surface,
    /** Only its extension is read (`ext_class`); never stored or sent. Null leaves `ext_class` out. */
    private val sourceUrl: String? = null,
    private val nowMs: () -> Long = { com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() },
    private val sink: (DiagEntry) -> Unit = { runCatching { TelemetryAccess.current().record(it) } },
    /** B275: the live Stalker source's categories ([PlaybackFailureContext]); read only for the LIVE surface. */
    private val liveFacts: () -> Map<String, String> = { PlaybackFailureContext.live() },
    /** 12-19: the same failure as a `session_health` count (`fail:<kind>:<engine>:<reason>`), never an event. */
    private val signal: (PlaybackSignal) -> Unit = { runCatching { TelemetryAccess.current().recordPlayback(it) } },
) {
    private var started = false
    private var lastReported: String? = null
    private var attempts = 0
    private var videoHeight = 0

    fun onSnapshot(snapshot: PlayerPlaybackSnapshot) {
        if (snapshot.videoHeight > 0) videoHeight = snapshot.videoHeight
        // Not positionMs alone: a resume opens at its saved position before any frame shows.
        if (snapshot.videoProgressTicks > 0L || (snapshot.isPlaying && !snapshot.isLoading)) started = true
    }

    /**
     * [response] is what the server answered the engine with ([PlaybackResponseLedger.factsAt]): only engines whose
     * HTTP the app owns (ExoPlayer on Android) can say; libmpv and AVPlayer fetch through their own stacks.
     */
    fun onError(message: String?, engine: String, response: Map<String, String> = emptyMap()) {
        if (message == null) {
            lastReported = null
            return
        }
        val key = "$engine|$message"
        if (key == lastReported) return
        lastReported = key
        attempts += 1
        val category = PlaybackFailureCategoryPolicy.categorize(message)
        val extras = linkedMapOf<String, Any>()
        if (sourceUrl != null) extras["ext_class"] = PlaybackFailureProps.extClass(sourceUrl)
        extras["res_class"] = PlaybackFailureProps.resClass(videoHeight)
        extras["http_class"] = PlaybackFailureProps.httpClass(category)
        extras.putAll(response)
        extras["attempt_n"] = attempts
        if (surface == PlaybackFailureTrail.Surface.LIVE) extras.putAll(liveFacts())
        signal(
            PlaybackSignal.Failure(
                kind = if (surface == PlaybackFailureTrail.Surface.LIVE) PlaybackKind.LIVE else PlaybackKind.VOD,
                engine = PlaybackEngine.fromLabel(engine),
                reason = FailureReason.fromCategory(category),
            ),
        )
        sink(
            PlaybackFailureTrail.entry(
                nowMs = nowMs(),
                surface = surface,
                engine = engine,
                category = category,
                phase = if (started) PlaybackFailureTrail.Phase.PLAYING else PlaybackFailureTrail.Phase.OPEN,
                extras = extras,
            ),
        )
    }
}

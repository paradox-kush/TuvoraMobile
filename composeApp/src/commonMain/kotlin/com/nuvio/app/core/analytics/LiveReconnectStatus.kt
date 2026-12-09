package com.nuvio.app.core.analytics

/**
 * Why a live channel is reconnecting, from a closed set the player can word on every platform.
 *
 * Only these codes ever leave the policy: the engine text it reads can carry a host or a play token,
 * so the screen shows one of our own sentences and nothing else.
 */
enum class LiveReconnectReason(val code: String) {
    /** HTTP 456: the provider's firewall (often Cloudflare) refused the player's User-Agent. */
    PROVIDER_FIREWALL("provider_firewall"),

    /** HTTP 458 / 509 / 429: the account's connection cap, or the provider asking us to slow down. */
    CONNECTION_LIMIT("connection_limit"),

    /** HTTP 404: the provider no longer serves this stream. */
    STREAM_NOT_FOUND("stream_not_found"),

    /** HTTP 5xx: the provider's own server failed. */
    PROVIDER_SERVER_ERROR("provider_server_error"),

    /** No answer at all: DNS, timeout, refused or reset connection. */
    UNREACHABLE("unreachable"),

    /** The stream ended or froze with nothing naming why — the common case. */
    STREAM_STOPPED("stream_stopped"),
}

/** "Reconnecting… (attempt [attempt] of [maxAttempts])" plus [reason]; shown while the live ladder runs. */
data class LiveReconnectStatus(
    val attempt: Int,
    val maxAttempts: Int,
    val reason: LiveReconnectReason,
)

/**
 * Pure: the HTTP status in an engine's failure text, and the reconnect reason it stands for.
 *
 * Every engine words a refused request differently: Media3's text carries our own ` (HTTP 456)` hint,
 * FFmpeg (libmpv on Android, iOS, Apple TV, desktop) logs `HTTP error 456` or `Server returned 404 Not Found`.
 * The match is anchored on the word that introduces a status, so a port or a channel id never counts.
 */
object LiveReconnectReasonPolicy {

    private val STATUS = Regex(
        """(?:response code|http(?: error| status| status code)?|status(?: code)?|server returned|returned)\s*[:=]?\s*(\d{3})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NETWORK_TEXT = listOf(
        "network error",
        "unable to resolve",
        "unknownhost",
        "failed to resolve",
        "timed out",
        "timeout",
        "connection refused",
        "connection reset",
        "connection failed",
        "could not connect",
        "couldn't connect",
        "unreachable",
        "no route",
    )

    /** The HTTP status named in [message], or null when it names none. */
    fun httpStatusIn(message: String?): Int? =
        message?.let { STATUS.find(it) }?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 100..599 }

    /** The reason for a known HTTP status; null for a status that says nothing a viewer can act on. */
    fun fromHttpStatus(status: Int?): LiveReconnectReason? = when (status) {
        null -> null
        456 -> LiveReconnectReason.PROVIDER_FIREWALL
        429, 458, 509 -> LiveReconnectReason.CONNECTION_LIMIT
        404 -> LiveReconnectReason.STREAM_NOT_FOUND
        in 500..599 -> LiveReconnectReason.PROVIDER_SERVER_ERROR
        else -> null
    }

    /** The reason [message] names: its HTTP status first, then a connection that never got an answer. */
    fun fromFailureText(message: String?): LiveReconnectReason {
        if (message.isNullOrBlank()) return LiveReconnectReason.STREAM_STOPPED
        fromHttpStatus(httpStatusIn(message))?.let { return it }
        // A status was named but it is not one we word (403, 410…): the stream stopped, the provider said no.
        if (httpStatusIn(message) != null) return LiveReconnectReason.STREAM_STOPPED
        val lower = message.lowercase()
        return if (NETWORK_TEXT.any { it in lower }) LiveReconnectReason.UNREACHABLE else LiveReconnectReason.STREAM_STOPPED
    }
}

/**
 * Whether a live channel whose FIRST open failed is worth asking again (pure). A provider that answered 5xx or could
 * not be reached is often back within seconds, so it gets the same bounded ladder as a mid-stream drop; a firewall
 * (456), a connection cap (458/509/429), a missing stream (404) or any other refusal will answer the same way again,
 * and racing a connection cap only makes it worse — those fail at once with the reason and Retry.
 */
object LiveOpenRetryPolicy {

    /**
     * F-3 (sim pass 12-09): open retries for a REFUSED connection. A refusal is the host answering "nothing listens
     * here" within milliseconds, and it answers the same way on every attempt: five attempts on the 2-5-10-20-20 s
     * backoff kept the viewer on "Reconnecting…" for ~55-80 s before the error. One quick retry still covers a server
     * that is restarting; then the error + Retry. A timeout or an unresolved host is not deterministic and keeps
     * the full ladder.
     */
    const val REFUSED_OPEN_ATTEMPTS = 1

    private val REFUSED_TEXT = listOf("connection refused", "could not connect to server", "couldn't connect to server")

    /** Whether [message] says the host refused the connection (FFmpeg tcp, libcurl, Media3 / OkHttp ECONNREFUSED). */
    fun refusedConnection(message: String?): Boolean {
        val text = message?.lowercase() ?: return false
        return REFUSED_TEXT.any { it in text } || "econnrefused" in text
    }

    /** How many retries a failed first open gets: [REFUSED_OPEN_ATTEMPTS] for a refusal, else the shared ladder cap. */
    fun maxAttempts(message: String?): Int =
        if (refusedConnection(message)) REFUSED_OPEN_ATTEMPTS else LivePlaybackRecoveryPolicy.MAX_ATTEMPTS_WITHOUT_PLAYBACK

    fun retries(reason: LiveReconnectReason): Boolean =
        reason == LiveReconnectReason.PROVIDER_SERVER_ERROR || reason == LiveReconnectReason.UNREACHABLE

    /**
     * A reason no timer may ever re-ask, whatever ladder is running (open retry or freeze reconnect): a firewall
     * (456) or a connection cap / rate limit (429, 458, 509). Each re-ask against a capped provider grabs another
     * slot, so the first failure that names one ends the wait, even when its status arrives after earlier,
     * status-less failures.
     */
    fun neverRetries(reason: LiveReconnectReason): Boolean =
        reason == LiveReconnectReason.CONNECTION_LIMIT || reason == LiveReconnectReason.PROVIDER_FIREWALL

    private val NAMES_A_FORMAT_PROBLEM = listOf("unrecognized", "unsupported", "decoder", "decoding", "codec", "malformed")

    /**
     * Whether a failed first open is worth asking again given its [reason] and engine [message]. Beyond [retries], an
     * open that names NO cause at all (Android libmpv ends a refused open with only "loading failed", no status)
     * is not final: it gets the same bounded ladder, then a clear give-up, instead of failing at once with a
     * guess. A status we do not retry (404, 403, 456, 458...) or a text naming a format problem still fails at once.
     */
    fun retries(reason: LiveReconnectReason, message: String?): Boolean {
        if (retries(reason)) return true
        if (reason != LiveReconnectReason.STREAM_STOPPED) return false
        if (LiveReconnectReasonPolicy.httpStatusIn(message) != null) return false
        val text = message?.lowercase().orEmpty()
        return NAMES_A_FORMAT_PROBLEM.none { it in text }
    }

    /**
     * The wait before open retry N (0-based): the freeze ladder's backoff one step on, since the failed open already
     * made its immediate request — 2 s, 5 s, 10 s, then 20 s.
     */
    fun delayMs(attempt: Int): Long = LivePlaybackRecoveryPolicy.backoffMs(attempt.coerceAtLeast(0) + 1)
}

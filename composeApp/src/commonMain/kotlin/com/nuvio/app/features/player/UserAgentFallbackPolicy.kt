package com.nuvio.app.features.player

/**
 * Whether a playback request that a server rejected with 403/428 under a browser User-Agent may be repeated once with a
 * non-browser agent (upstream sync 19: 79a1ee088 / d45916e1b, aligned with NuvioTV).
 *
 * Fork rule (owner decision, sync 18; same intent as TV's `UserAgentFallbackPolicy` and Desktop's
 * `DesktopPlaybackUserAgent.retryHeaders`): the repeat is a SECOND request for the same URL, so it never runs for
 *  - an IPTV panel or stream host ([isPanelHost]): a 403 there means expired or over the line's connection limit, and a
 *    repeat only spends the provider's connection budget (and changes what the panel sees);
 *  - a single-use link (Stalker `create_link`, LiveLinkReconnectPolicy): the first open spent the token;
 *  - a stream opened through the playlist's own DNS (a rewritten `http://<ip>/` URL carrying a `Host` header);
 *  - a signed-in media server ([isMediaServerHost], or a request carrying a credential header): a 403 means "not signed in".
 * Only a plain add-on / CDN stream may retry. Pure: host classes arrive as predicates, so this tests without the registry.
 */
object UserAgentFallbackPolicy {
    const val FALLBACK_USER_AGENT: String = "TuvoraPlayer/1.0"
    val REJECTION_CODES: Set<Int> = setOf(428, 403)

    /** Lower-case header names that mark a signed-in request (media servers, portals). */
    val CREDENTIAL_HEADERS: Set<String> = setOf(
        "authorization", "cookie", "x-plex-token", "x-emby-token", "x-emby-authorization",
        "x-mediabrowser-token", "x-silo-device-id",
    )

    fun isBrowserUserAgent(userAgent: String?): Boolean =
        userAgent?.trim()?.startsWith("Mozilla/", ignoreCase = true) == true

    fun carriesCredentials(headers: Map<String, String>): Boolean =
        headers.keys.any { it.trim().lowercase() in CREDENTIAL_HEADERS }

    /** A playlist-DNS stream is rewritten to the resolved IP and keeps its origin in an explicit `Host` header. */
    fun playlistDnsInUse(headers: Map<String, String>): Boolean =
        headers.keys.any { it.trim().equals("Host", ignoreCase = true) }

    /**
     * Whether the second-agent retry may run. A null [host] decides on the request facts only (the client-level check:
     * the per-request host check runs again once the host is known).
     */
    fun allowed(
        host: String?,
        singleUseLink: Boolean,
        playlistDnsInUse: Boolean,
        carriesCredentials: Boolean,
        isPanelHost: (String) -> Boolean,
        isMediaServerHost: (String) -> Boolean,
    ): Boolean {
        if (singleUseLink || playlistDnsInUse || carriesCredentials) return false
        val normalized = host?.trim()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')?.lowercase()
            ?.takeIf { it.isNotEmpty() } ?: return host == null
        return !isPanelHost(normalized) && !isMediaServerHost(normalized)
    }

    /** One retry, only for a 403/428 answer to a browser agent. */
    fun shouldRetry(httpStatus: Int?, sentUserAgent: String?, alreadyRetried: Boolean): Boolean =
        !alreadyRetried && httpStatus in REJECTION_CODES && isBrowserUserAgent(sentUserAgent)
}

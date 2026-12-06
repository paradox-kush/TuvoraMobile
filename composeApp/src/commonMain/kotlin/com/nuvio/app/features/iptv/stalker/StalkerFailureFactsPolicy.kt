package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.player.PlaybackCredentialScope

/**
 * B275: the three facts a Stalker live "won't play" report needs and could not tell apart, reduced to closed tokens
 * (`PlaybackFailureProps.STALKER_IDENTITY / STALKER_LINK / STREAM_HOST`):
 *  - `stalker_identity`: `mag_fallback` when the stream request carried the MAG X-User-Agent pair (the IDENTITY profile
 *    B259 added), else `neutral`;
 *  - `stalker_link`: `static` (the channel's own `cmd`, no create_link), `minted` (a first create_link), `remint` (a
 *    forced fresh create_link: the retry, the reconnect or the profile switch);
 *  - `stream_host`: `portal` (same host as the portal), `other` (a different host, e.g. a CDN), `unknown` (no portal
 *    identity yet, or a URL that does not parse).
 * The hosts are compared here, in memory; only the token leaves. Pure.
 */
object StalkerFailureFactsPolicy {
    fun identity(requestHeaders: Map<String, String>): String =
        if (requestHeaders.keys.any { it.equals("X-User-Agent", ignoreCase = true) }) "mag_fallback" else "neutral"

    fun link(staticUrl: Boolean, forceMint: Boolean): String = when {
        forceMint -> "remint"
        staticUrl -> "static"
        else -> "minted"
    }

    fun streamHost(portalBaseUrl: String?, streamUrl: String?): String = when {
        portalBaseUrl.isNullOrBlank() || streamUrl.isNullOrBlank() -> "unknown"
        PlaybackCredentialScope.sameHost(portalBaseUrl, streamUrl) -> "portal"
        // Both parse but differ: another host. One that does not parse cannot be compared.
        PlaybackCredentialScope.sameHost(portalBaseUrl, portalBaseUrl) &&
            PlaybackCredentialScope.sameHost(streamUrl, streamUrl) -> "other"
        else -> "unknown"
    }

    /** The trail fields for one live Stalker resolve; the keys are the trail's allow-listed field names. */
    fun facts(
        requestHeaders: Map<String, String>,
        staticUrl: Boolean,
        forceMint: Boolean,
        portalBaseUrl: String?,
        streamUrl: String?,
    ): Map<String, String> = linkedMapOf(
        "stalker_identity" to identity(requestHeaders),
        "stalker_link" to link(staticUrl, forceMint),
        "stream_host" to streamHost(portalBaseUrl, streamUrl),
    )
}

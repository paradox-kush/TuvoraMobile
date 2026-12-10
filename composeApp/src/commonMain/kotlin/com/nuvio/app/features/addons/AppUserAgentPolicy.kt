package com.nuvio.app.features.addons

/**
 * Whether a request that names no User-Agent gets the app's own ("Tuvora/<version>").
 *
 * Upstream (55cdc3931) names the app on every add-on client request. Fork rule (sync 18, owner decision): never on an
 * IPTV provider's request. Provider firewalls key on the client's fingerprint (the HTTP 456 case), so a sync must not
 * change what an Xtream or Stalker panel sees; those requests keep whatever they sent before. A panel is recognised by
 * its host (a saved account, or a stream host an IPTV lane handed out) or, before any account is saved (setup login),
 * by the panel API path.
 */
internal object AppUserAgentPolicy {
    private val PANEL_PATH_MARKERS = listOf(
        "/player_api.php", "/get.php", "/xmltv.php", "/panel_api.php",
        "/portal.php", "/server/load.php", "/stalker_portal/", "/c/",
    )

    fun appUserAgent(versionName: String): String = "Tuvora/${versionName.ifBlank { "dev" }}"

    fun shouldNameApp(
        existingUserAgent: String?,
        host: String,
        encodedPath: String,
        isPanelHost: (String) -> Boolean,
    ): Boolean {
        if (!existingUserAgent.isNullOrBlank()) return false
        if (isPanelHost(host)) return false
        val path = encodedPath.lowercase()
        return PANEL_PATH_MARKERS.none { path == it.trimEnd('/') || path.startsWith(it) || path.endsWith(it) }
    }
}

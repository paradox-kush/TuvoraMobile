package com.nuvio.app.core.deeplink

import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.features.party.PARTY_CODE_LENGTH
import com.nuvio.app.features.party.normalizePartyCode
import com.nuvio.app.features.player.infusePlaybackCallbacks
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface AppDeepLink {
    data class Meta(
        val type: String,
        val id: String,
    ) : AppDeepLink

    data class AddonInstall(
        val manifestUrl: String,
    ) : AppDeepLink

    data object Downloads : AppDeepLink

    /** Opens Home (the away reminder's target): the Home tab, with any open screen closed. */
    data object Home : AppDeepLink

    /**
     * A provider's setup link (`https://tuvora.co/s/<code>`, or `nuvio://s/<code>`). Carries the code
     * text IN MEMORY ONLY (this repository's pending link is never persisted, logged or reported); the
     * shell hands it to the setup-code port, which keeps it for at most 30 minutes.
     */
    data class SetupCode(val code: String) : AppDeepLink {
        override fun toString(): String = "SetupCode(code=[redacted])"
    }
    data class Party(
        val code: String,
    ) : AppDeepLink

    /**
     * Plays one live channel (the day-2 notification's target, DR-57). [fromDayTwo]: opened from that notification,
     * which is reported once.
     */
    data class LiveChannel(
        val contentId: String,
        val fromDayTwo: Boolean = false,
    ) : AppDeepLink
}

internal object AppDeepLinkRepository {
    private val _pendingDeepLink = MutableStateFlow<AppDeepLink?>(null)
    val pendingDeepLink: StateFlow<AppDeepLink?> = _pendingDeepLink.asStateFlow()

    fun handleUrl(url: String) {
        parseAppDeepLink(url)?.let { deepLink ->
            _pendingDeepLink.value = deepLink
        }
    }

    fun markConsumed(deepLink: AppDeepLink) {
        if (_pendingDeepLink.value == deepLink) {
            _pendingDeepLink.value = null
        }
    }
}

fun handleAppUrl(url: String) {
    val normalizedUrl = url.trim()
    if (normalizedUrl.isBlank()) return
    if (infusePlaybackCallbacks.handleUrl(normalizedUrl)) return

    ensureTrackingProvidersRegistered()
    TrackingProviderRegistry.handleAuthCallback(normalizedUrl)
    AppDeepLinkRepository.handleUrl(normalizedUrl)
}

fun buildMetaDeepLinkUrl(
    type: String,
    id: String,
): String = buildString {
    append("$APP_URL_SCHEME://meta?type=")
    append(type.trim().encodeURLParameter())
    append("&id=")
    append(id.trim().encodeURLParameter())
}

fun buildDownloadsDeepLinkUrl(): String = "$APP_URL_SCHEME://downloads"

fun buildHomeDeepLinkUrl(): String = "$APP_URL_SCHEME://home"

/** Plays [contentId], a live channel id; marked as opened from the day-2 notification. */
fun buildLiveChannelDeepLinkUrl(contentId: String): String = buildString {
    append("$APP_URL_SCHEME://live?id=")
    append(contentId.trim().encodeURLParameter())
    append("&from=day_two")
}

/** The scheme of every app link Tuvora generates. Both [APP_URL_SCHEMES] open the app on every platform. */
const val APP_URL_SCHEME = "tuvora"

/** `tuvora://` and the inherited `nuvio://` are exact aliases for every route. */
val APP_URL_SCHEMES = setOf("tuvora", "nuvio")

internal fun parseAppDeepLink(url: String): AppDeepLink? {
    val parsedUrl = runCatching { Url(url) }.getOrNull() ?: return null
    val scheme = parsedUrl.protocol.name.lowercase()
    if (scheme == "https" || scheme == "http") {
        // Exactly what the manifest filters and the app-site association claim: https on tuvora.co (not www,
        // not http), /s/ and /party/ only. Upstream's nuvio.tv party links are not ours to open.
        val host = parsedUrl.host.lowercase()
        val segments = parsedUrl.pathSegments.map(String::trim).filter(String::isNotBlank)
        if (scheme != "https" || host != "tuvora.co") return null
        return when (segments.firstOrNull()) {
            "s" -> segments.getOrNull(1)?.let(AppDeepLink::SetupCode)
            "party" -> partyDeepLink(segments.getOrNull(1))
            else -> null
        }
    }
    if (scheme == "stremio") {
        return if (looksLikeAddonHost(parsedUrl.host.lowercase())) {
            customSchemeToHttpsUrl(url, scheme)?.let(AppDeepLink::AddonInstall)
        } else {
            null
        }
    }
    val host = parsedUrl.host.lowercase()
    val pathSegments = parsedUrl.pathSegments.map(String::trim).filter(String::isNotBlank)
    if (scheme !in APP_URL_SCHEMES) return null

    return when (host) {
        "meta" -> {
            parseMetaFromParameters(parsedUrl)
                ?: parseMetaFromPath(pathSegments)
        }

        "detail", "details", "open", "watch" -> parseMetaFromPath(pathSegments)

        "movie", "movies", "series", "show", "shows", "tv" -> {
            val type = normalizeDeepLinkMediaType(host)
            val id = pathSegments.firstOrNull()?.let(::normalizeDeepLinkId).orEmpty()
            if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
        }

        "imdb", "tmdb" -> parseProviderMetaDeepLink(host, pathSegments, parsedUrl)

        "downloads" -> AppDeepLink.Downloads

        "home" -> AppDeepLink.Home

        "live" -> firstParameter(parsedUrl, "id")?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
            AppDeepLink.LiveChannel(contentId = id, fromDayTwo = firstParameter(parsedUrl, "from") == "day_two")
        }

        // nuvio://s/<code> — the same setup link in the app's own scheme.
        "s" -> pathSegments.firstOrNull()?.let(AppDeepLink::SetupCode)
        "party" -> partyDeepLink(pathSegments.firstOrNull() ?: firstParameter(parsedUrl, "code"))

        "auth" -> null

        else -> {
            if (looksLikeAddonHost(host)) {
                customSchemeToHttpsUrl(url, scheme)?.let(AppDeepLink::AddonInstall)
            } else {
                null
            }
        }
    }
}

private fun partyDeepLink(code: String?): AppDeepLink.Party? =
    code?.let(::normalizePartyCode)?.takeIf { it.length == PARTY_CODE_LENGTH }?.let(AppDeepLink::Party)

private fun parseMetaFromParameters(parsedUrl: Url): AppDeepLink.Meta? {
    val type = firstParameter(parsedUrl, "type", "mediaType", "media_type")
        ?.let(::normalizeDeepLinkMediaType)
        .orEmpty()
    val id = firstParameter(parsedUrl, "id", "imdb", "imdbId", "imdb_id")
        ?.let(::normalizeDeepLinkId)
        ?: firstParameter(parsedUrl, "tmdb", "tmdbId", "tmdb_id")
            ?.let { "tmdb:${it.removePrefix("tmdb:").trim()}" }
        ?: ""
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun parseMetaFromPath(pathSegments: List<String>): AppDeepLink.Meta? {
    if (pathSegments.size < 2) return null
    val type = normalizeDeepLinkMediaType(pathSegments[0])
    val id = normalizeDeepLinkId(pathSegments[1])
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun parseProviderMetaDeepLink(
    provider: String,
    pathSegments: List<String>,
    parsedUrl: Url,
): AppDeepLink.Meta? {
    val first = pathSegments.firstOrNull().orEmpty()
    val second = pathSegments.getOrNull(1).orEmpty()
    val firstAsType = normalizeDeepLinkMediaType(first)
    val queryType = firstParameter(parsedUrl, "type", "mediaType", "media_type")
        ?.let(::normalizeDeepLinkMediaType)
        .orEmpty()
    val type = firstAsType.ifBlank { queryType }
    val rawId = if (firstAsType.isNotBlank()) second else first
    val id = when (provider) {
        "tmdb" -> rawId.removePrefix("tmdb:").trim().takeIf(String::isNotBlank)?.let { "tmdb:$it" }
        else -> normalizeDeepLinkId(rawId).takeIf(String::isNotBlank)
    }.orEmpty()
    return if (type.isBlank() || id.isBlank()) null else AppDeepLink.Meta(type = type, id = id)
}

private fun firstParameter(parsedUrl: Url, vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key ->
        parsedUrl.parameters[key]?.trim()?.takeIf(String::isNotBlank)
    }

private fun normalizeDeepLinkMediaType(value: String): String =
    when (value.trim().lowercase()) {
        "movie", "movies", "film", "films" -> "movie"
        "series", "show", "shows", "tv", "tvshow", "tvshows" -> "series"
        else -> ""
    }

private fun normalizeDeepLinkId(value: String): String =
    value.trim()
        .removePrefix("imdb:")
        .takeIf(String::isNotBlank)
        .orEmpty()

private fun looksLikeAddonHost(host: String): Boolean =
    host.contains('.') ||
        host.equals("localhost", ignoreCase = true) ||
        host.any(Char::isDigit)

private fun customSchemeToHttpsUrl(url: String, scheme: String): String? {
    val prefix = "$scheme://"
    val rest = url.trim()
        .takeIf { it.startsWith(prefix, ignoreCase = true) }
        ?.substring(prefix.length)
        ?.takeIf { it.isNotBlank() && !it.startsWith("/") }
        ?: return null
    return "https://$rest"
}

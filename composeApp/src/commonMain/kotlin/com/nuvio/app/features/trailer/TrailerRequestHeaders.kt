package com.nuvio.app.features.trailer

import com.nuvio.app.features.streams.PlaybackTlsPolicy
import com.nuvio.app.core.contracts.PlaybackTrustHosts
import com.nuvio.app.features.addons.AppUserAgentPolicy
import io.ktor.http.Url

/**
 * The request headers a trailer (YouTube or an add-on direct URL) is opened with: the app's own agent
 * ("Tuvora/<version>"), the same one every add-on client request carries ([AppUserAgentPolicy]). Each engine then
 * applies it the way it applies a stream's headers (Media3 data-spec default, libmpv `http-header-fields`).
 *
 * Never to an IPTV / own-source host or panel path (sync 18 owner rule): a trailer from there keeps the agent it sent
 * before, so the result is empty and the engine's own default stays. Never to YouTube media either ([isYouTubeHost]):
 * `InAppYouTubeExtractor` impersonates YouTube's own clients, googlevideo is known to reject some agents with a 403,
 * and its URLs are only proven to play with the engine's stock agent, so they get exactly what they got before this
 * header existed. A trailer with a separate audio URL names the app only when both URLs qualify, since one header set
 * opens both. Pure; the panel predicate is injectable for tests.
 */
internal object TrailerRequestHeaders {
    fun forSource(
        videoUrl: String,
        audioUrl: String?,
        versionName: String,
        isPanelHost: (String) -> Boolean = PlaybackTrustHosts::isPanelHost,
    ): Map<String, String> {
        val urls = listOfNotNull(videoUrl, audioUrl?.takeIf { it.isNotBlank() })
        val nameApp = urls.all { mayNameApp(it, isPanelHost) }
        return if (nameApp) mapOf("User-Agent" to AppUserAgentPolicy.appUserAgent(versionName)) else emptyMap()
    }

    private fun mayNameApp(url: String, isPanelHost: (String) -> Boolean): Boolean {
        val trimmed = url.trim()
        val isHttp = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
        if (!isHttp) return false
        val parsed = runCatching { Url(trimmed) }.getOrNull() ?: return false
        val host = PlaybackTlsPolicy.normalize(parsed.host) ?: return false
        if (isYouTubeHost(host)) return false
        return AppUserAgentPolicy.shouldNameApp(null, host, parsed.encodedPath, isPanelHost)
    }

    /** YouTube's media and page hosts, and their subdomains: what the extractor hands the engine. */
    private val youTubeHosts = listOf("googlevideo.com", "youtube.com", "ytimg.com", "youtube-nocookie.com")

    internal fun isYouTubeHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        return youTubeHosts.any { h == it || h.endsWith(".$it") }
    }
}

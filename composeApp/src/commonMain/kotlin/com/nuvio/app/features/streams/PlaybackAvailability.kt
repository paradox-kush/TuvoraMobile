package com.nuvio.app.features.streams

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.contracts.OwnSourcePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import com.nuvio.app.core.contracts.IptvCatalogAccess
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.supportsResource
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.servers.ManagedAddonBridge
import com.nuvio.app.features.servers.ManagedBridgeNotice
import com.nuvio.app.features.servers.ManagedBridgePlayGatePolicy
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource

internal fun AddonManifest.supportsStream(type: String, videoId: String): Boolean =
    supportsResource("stream", type, videoId)

internal fun hasCompatiblePlaybackSource(
    addons: List<ManagedAddon>,
    plugins: PluginsUiState,
    type: String,
    videoId: String,
): Boolean = addons.any { it.availableOnDevice && it.manifest?.supportsStream(type, videoId) == true } ||
    (plugins.pluginsEnabled && plugins.scrapers.any { it.enabled && it.supportsType(type) })

internal class PlaybackAvailability(
    private val addons: List<ManagedAddon>,
    private val plugins: PluginsUiState,
    /**
     * Fork: Stremio content types the user's IPTV accounts serve through the IPTV source lane — a
     * source like a scraper, so an IPTV-only user can still play catalog titles.
     */
    private val iptvSourceTypes: Set<String> = emptySet(),
    /** Store builds never use add-ons as sources, so a pending or failed add-on proves nothing there. */
    private val addonSourcesEnabled: Boolean = true,
    /** Why Tuvora Connect (the store builds' add-on route) is not usable right now, if the bridge said (B246). */
    private val managedBridgeNotice: ManagedBridgeNotice? = null,
) {
    /**
     * B162: an add-on whose manifest is still loading (or failed to load) is not proof that nothing can
     * play. Play stays enabled and the source list says what is happening, instead of "Playback unavailable"
     * for the minutes the manifest takes.
     */
    private val addonReadiness = StreamSourcePresentationPolicy.counts(addons)

    fun canStream(type: String, videoId: String): Boolean =
        isIptvId(videoId) ||
            StreamSourcePresentationPolicy.canAttemptPlayback(
                hasUsableSource = false,
                counts = addonReadiness,
                addonSourcesEnabled = addonSourcesEnabled,
            ) ||
            type in iptvSourceTypes ||
            hasCompatiblePlaybackSource(addons, plugins, type, videoId) ||
            MetaDetailsRepository.findEmbeddedStreams(videoId).isNotEmpty() ||
            ServerStreams.canServe(type, videoId) ||
            // Built-in sources are searched on play, so a title can play even with no addon installed.
            UsenetStreamSource.create(type, videoId, season = null, episode = null) != null ||
            // B246: no ready Connect connection must not make Play a dead end; the sources list explains and retries.
            ManagedBridgePlayGatePolicy.allowsOpeningSources(
                streamSourcesEnabled = addonSourcesEnabled,
                hasSyncedAddons = addons.any { it.availableOnDevice },
                notice = managedBridgeNotice,
            )

    fun canPlay(
        type: String,
        videoId: String,
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ): Boolean = canStream(type, videoId) || DownloadsRepository.findPlayableDownload(
        parentMetaId = parentMetaId,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        videoId = videoId,
    ) != null

    companion object {
        // Fork: items of an own source (IPTV Xtream/Stalker/M3U carry "xtream:", media servers their own
        // namespace) are played by that source's resolver directly and never need an addon or scraper.
        // Without this, upstream's play-disable check greys out Play/Resume for IPTV-only users (store
        // builds hide addons). Which ids are "own" is the registered [OwnSourcePolicy], not a literal
        // here. TV twin: 96324df71.
        fun isIptvId(id: String): Boolean = OwnSourcePolicy.isOwnContentId(id)

        fun current(): PlaybackAvailability = PlaybackAvailability(
            addons = AddonRepository.uiState.value.addons,
            plugins = if (AppFeaturePolicy.pluginsEnabled) {
                PluginRepository.uiState.value
            } else {
                PluginsUiState(pluginsEnabled = false)
            },
            iptvSourceTypes = IptvCatalogAccess.catalogOrNull?.servedStreamTypes?.value.orEmpty(),
            addonSourcesEnabled = AppFeaturePolicy.addonStreamSourcesEnabled,
            managedBridgeNotice = ManagedAddonBridge.notice.value,
        )
    }
}

@Composable
internal fun rememberPlaybackAvailability(): PlaybackAvailability {
    val addons by remember {
        AddonRepository.initialize()
        AddonRepository.uiState
    }.collectAsStateWithLifecycle()
    val plugins = if (AppFeaturePolicy.pluginsEnabled) {
        val state by remember {
            PluginRepository.initialize()
            PluginRepository.uiState
        }.collectAsStateWithLifecycle()
        state
    } else {
        PluginsUiState(pluginsEnabled = false)
    }
    val downloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val iptvSourceTypes by remember {
        IptvCatalogAccess.catalogOrNull?.servedStreamTypes ?: MutableStateFlow(emptySet())
    }.collectAsStateWithLifecycle()
    val servers by remember {
        ServerRepository.ensureLoaded()
        ServerRepository.uiState
    }.collectAsStateWithLifecycle()
    val managedNotice by ManagedAddonBridge.notice.collectAsStateWithLifecycle()
    val usenet by remember {
        UsenetRepository.ensureLoaded()
        UsenetRepository.uiState
    }.collectAsStateWithLifecycle()
    return remember(addons, plugins, downloads, iptvSourceTypes, servers.revision, managedNotice, usenet.sources.ready) {
        PlaybackAvailability(addons.addons, plugins, iptvSourceTypes, AppFeaturePolicy.addonStreamSourcesEnabled, managedNotice)
    }
}

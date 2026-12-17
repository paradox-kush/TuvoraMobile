package com.nuvio.app.features.player

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.debrid.DirectDebridStreamPreparer
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.servers.loadBounded
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.DeferredStreamBadges
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.IptvFirstSwitchPolicy
import com.nuvio.app.features.streams.IptvMatchSourceLane
import com.nuvio.app.features.streams.StreamOrderContext
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import com.nuvio.app.features.streams.StreamBadgePresentation
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamLoadCompletion
import com.nuvio.app.features.streams.NoLaneOutcome
import com.nuvio.app.features.streams.StreamSourcePresentationPolicy
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.asDirectSourceGroup
import com.nuvio.app.features.streams.SourceLaneGuard
import com.nuvio.app.features.streams.laneFailureMessage
import com.nuvio.app.features.streams.registerDirectIptv
import com.nuvio.app.features.streams.loadAddonLane
import com.nuvio.app.features.streams.sortedForGroupedDisplay
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.streams.supportsStream
import com.nuvio.app.features.streams.toEmptyStateReason
import com.nuvio.app.features.streams.toPluginProviderGroups
import com.nuvio.app.features.streams.toStreamItem
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetStreamSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

/**
 * Dedicated stream fetcher for use inside the player (sources & episodes panels).
 * Uses its own state so it doesn't interfere with the main [StreamsRepository].
 */
object PlayerStreamsRepository {
    private val log = Logger.withTag("PlayerStreamsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // source panel
    private val _sourceState = MutableStateFlow(StreamsUiState())
    val sourceState: StateFlow<StreamsUiState> = _sourceState.asStateFlow()
    private var sourceJob: Job? = null
    private var sourceRequestKey: String? = null
    private var sourceBadges: DeferredStreamBadges? = null

    // episode streams panel
    private val _episodeStreamsState = MutableStateFlow(StreamsUiState())
    val episodeStreamsState: StateFlow<StreamsUiState> = _episodeStreamsState.asStateFlow()
    private var episodeStreamsJob: Job? = null
    private var episodeStreamsRequestKey: String? = null
    private var episodeStreamsBadges: DeferredStreamBadges? = null

    init {
        // A release that just failed for good, or played, is relabelled and moved in both panels.
        scope.launch {
            UsenetPlayback.outcomeChanges.drop(1).collect {
                for (state in listOf(_sourceState, _episodeStreamsState)) {
                    state.update { current ->
                        val groups = UsenetPlayback.arrangeOutcomes(current.groups)
                        if (groups === current.groups) current else current.copy(groups = groups)
                    }
                }
            }
        }
    }

    /**
     * [forceMintIptv] — set ONLY by the in-player expired-link refresh: a Stalker row whose policy
     * verdict is static would otherwise rebuild the very URL that just 401'd; the refresh needs a
     * freshly minted create_link (see StalkerPlaybackLinkPolicy / resolveMovieUrl's forceMint).
     *
     * [parentMetaId] is the title's own id, which built-in Usenet maps an anime catalog's episode by.
     */
    fun loadSources(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        forceMintIptv: Boolean = false,
        parentMetaId: String? = null,
    ) {
        fetchStreams(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            forceRefresh = forceRefresh,
            forceMintIptv = forceMintIptv,
            parentMetaId = parentMetaId,
            stateFlow = _sourceState,
            requestKeyHolder = { sourceRequestKey },
            setRequestKey = { sourceRequestKey = it },
            jobHolder = { sourceJob },
            setJob = { sourceJob = it },
            badgesHolder = { sourceBadges },
            setBadges = { sourceBadges = it },
        )
    }

    fun loadEpisodeStreams(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        parentMetaId: String? = null,
    ) {
        fetchStreams(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            forceRefresh = forceRefresh,
            forceMintIptv = false,
            parentMetaId = parentMetaId,
            stateFlow = _episodeStreamsState,
            requestKeyHolder = { episodeStreamsRequestKey },
            setRequestKey = { episodeStreamsRequestKey = it },
            jobHolder = { episodeStreamsJob },
            setJob = { episodeStreamsJob = it },
            badgesHolder = { episodeStreamsBadges },
            setBadges = { episodeStreamsBadges = it },
        )
    }

    fun stopSourcesLoading() {
        PluginRepository.setLocalPluginSearchPaused(true)
        cancelSourceJob()
        sourceBadges?.pause()
    }

    fun pauseSearchForPlayback() {
        PluginRepository.setLocalPluginSearchPaused(true)
        cancelSourceJob()
        cancelEpisodeStreamsJob()
        // Badges don't compete with playback; opening a panel again carries on with them.
        sourceBadges?.pause()
        episodeStreamsBadges?.pause()
    }

    private fun cancelSourceJob() {
        val job = sourceJob ?: return
        job.cancel()
        sourceJob = null
        sourceRequestKey = null
        _sourceState.update { current ->
            current.copy(
                isAnyLoading = false,
                groups = current.groups.map { group ->
                    if (group.isLoading) group.copy(isLoading = false) else group
                },
            )
        }
    }

    private fun cancelEpisodeStreamsJob() {
        val job = episodeStreamsJob ?: return
        job.cancel()
        episodeStreamsJob = null
        // Keep requestKey and loaded results intact so that a preloaded next
        // episode cache hit is not discarded when the current episode starts
        // playback (pauseSearchForPlayback). Only clear if still loading.
        val current = _episodeStreamsState.value
        if (current.isAnyLoading) {
            episodeStreamsRequestKey = null
            _episodeStreamsState.update {
                it.copy(
                    isAnyLoading = false,
                    groups = it.groups.map { group ->
                        if (group.isLoading) group.copy(isLoading = false) else group
                    },
                )
            }
        }
    }

    /** F100 inline switch: flips the same setting as Settings and re-orders both visible lists now. */
    fun setIptvFirst(enabled: Boolean) {
        PlayerSettingsRepository.setShowIptvSourcesFirst(enabled)
        _sourceState.update { IptvFirstSwitchPolicy.reorder(it, enabled) }
        _episodeStreamsState.update { IptvFirstSwitchPolicy.reorder(it, enabled) }
    }

    fun selectSourceFilter(addonId: String?) {
        _sourceState.update { it.copy(selectedFilter = addonId) }
    }

    fun selectEpisodeStreamsFilter(addonId: String?) {
        _episodeStreamsState.update { it.copy(selectedFilter = addonId) }
    }

    fun clearEpisodeStreams() {
        PluginRepository.setLocalPluginSearchPaused(true)
        episodeStreamsJob?.cancel()
        episodeStreamsBadges?.cancel()
        episodeStreamsBadges = null
        episodeStreamsRequestKey = null
        _episodeStreamsState.value = StreamsUiState()
    }

    fun clearAll() {
        PluginRepository.setLocalPluginSearchPaused(true)
        sourceJob?.cancel()
        sourceBadges?.cancel()
        sourceBadges = null
        sourceRequestKey = null
        _sourceState.value = StreamsUiState()
        clearEpisodeStreams()
    }

    private fun fetchStreams(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean,
        forceMintIptv: Boolean,
        parentMetaId: String?,
        stateFlow: MutableStateFlow<StreamsUiState>,
        requestKeyHolder: () -> String?,
        setRequestKey: (String?) -> Unit,
        jobHolder: () -> Job?,
        setJob: (Job) -> Unit,
        manifestWaitElapsed: Boolean = false,
        badgesHolder: () -> DeferredStreamBadges?,
        setBadges: (DeferredStreamBadges?) -> Unit,
    ) {
        val streamProvider = com.nuvio.app.core.contracts.StreamSourceAccess.current()
        val pluginUiState = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        }
        val requestKey = "$type::$videoId::$season::$episode::pluginsGrouped=${pluginUiState.groupStreamsByRepository}"
        PluginRepository.setLocalPluginSearchPaused(false)
        val current = stateFlow.value
        val cachedKey = requestKeyHolder()
        if (
            !forceRefresh &&
            cachedKey == requestKey &&
            (current.groups.isNotEmpty() || current.emptyStateReason != null || current.isAnyLoading)
        ) {
            badgesHolder()?.resume()
            return
        }

        setRequestKey(requestKey)
        jobHolder()?.cancel()
        badgesHolder()?.cancel()
        setBadges(null)
        stateFlow.value = StreamsUiState()

        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        val embeddedStreams = MetaDetailsRepository.findEmbeddedStreams(videoId)
        if (embeddedStreams.isNotEmpty()) {
            log.d { "Using ${embeddedStreams.size} embedded streams for type=$type id=$videoId" }
            val group = AddonStreamGroup(
                addonName = embeddedStreams.first().addonName,
                addonId = "embedded",
                streams = embeddedStreams,
                isLoading = false,
            )
            val presentedGroup = StreamBadgePresentation.apply(
                groups = listOf(group),
                rules = streamBadgeRules,
            ).firstOrNull() ?: group
            stateFlow.value = StreamsUiState(
                groups = listOf(presentedGroup),
                activeAddonIds = setOf("embedded"),
                isAnyLoading = false,
            )
            return
        }

        // Xtream IPTV: a namespaced id resolves to one direct stream — no addons/debrid. Without
        // this lane the addon path below finds nothing for xtream ids, so the in-player
        // expired-link refresh (tryRefreshCredentialedSourceAfterError polls THIS repository)
        // could never mint a replacement. Stalker always re-resolves FRESH: its create_link play
        // URLs are single-use/short-TTL, and the registry-cached one was consumed by the last play.
        if (streamProvider.isHandledId(videoId)) {
            val isStalkerSource = streamProvider.isStalkerSource(videoId)
            stateFlow.value = StreamsUiState(isAnyLoading = true)
            val job = scope.launch {
                val needsRegistration = isStalkerSource || streamProvider.needsStreamRegistration(videoId)
                val rebuilt = if (needsRegistration) {
                    registerDirectIptv {
                        MetaDetailsRepository.ensureXtreamStreamRegistered(
                            videoId,
                            forceFresh = isStalkerSource,
                            forceMint = forceMintIptv && isStalkerSource,
                        )
                    }
                } else true
                ensureActive()
                val directStreams = if (rebuilt) streamProvider.directStreamItems(videoId) else emptyList()
                val stream = directStreams.firstOrNull()
                stateFlow.value = if (stream != null) {
                    val group = directStreams.asDirectSourceGroup()
                    val presentedGroup = StreamBadgePresentation.apply(
                        groups = listOf(group),
                        rules = streamBadgeRules,
                    ).firstOrNull() ?: group
                    StreamsUiState(
                        groups = listOf(presentedGroup),
                        activeAddonIds = setOf(stream.addonId),
                        isAnyLoading = false,
                    )
                } else {
                    log.w { "Player xtream lane: no stream for id=$videoId" }
                    StreamsUiState(
                        isAnyLoading = false,
                        emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.ProviderSourceUnavailable,
                    )
                }
            }
            setJob(job)
            return
        }

        val debridSettings = DebridSettingsRepository.snapshot()
        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh, debridSettings)
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        PlayerSettingsRepository.ensureLoaded()
        val playerSettings = PlayerSettingsRepository.uiState.value
        val iptvFirst = playerSettings.showIptvSourcesFirst
        val pluginScrapers = if (AppFeaturePolicy.pluginsEnabled && !isNativeServerRequest) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val pluginProviderGroups = pluginScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )
        // Xtream/Stalker accounts matched to this TMDB/IMDb title. Users whose only sources are
        // IPTV providers get ALL their streams from this lane, so without it every in-player
        // fetch (next episode, episode switch, source switch) comes back empty for them.
        val xtreamSourceGroups = streamProvider.matchSourceGroups(type)
        val iptvGroupIds = xtreamSourceGroups.mapTo(mutableSetOf()) { it.sourceId }

        // The same built-in Usenet source as the stream screen.
        val usenetSource = if (isNativeServerRequest) null else UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)

        if (installedAddons.isEmpty() && pluginProviderGroups.isEmpty() && xtreamSourceGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            stateFlow.value = StreamsUiState(
                isAnyLoading = false,
                emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.NoAddonsInstalled,
            )
            return
        }

        val streamAddons = installedAddons
            .mapNotNull { addon ->
                val manifest = addon.manifest ?: return@mapNotNull null
                if (!manifest.supportsStream(type, videoId)) return@mapNotNull null

                InstalledStreamAddonTarget(
                    addonName = addon.displayTitle.ifBlank { manifest.name },
                    addonId = addon.streamAddonInstanceId(manifest.id),
                    manifest = manifest,
                    manifestUrl = addon.manifestUrl,
                )
            }

        if (streamAddons.isEmpty() && pluginProviderGroups.isEmpty() && xtreamSourceGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            // B162: add-ons still loading their manifests are not "no compatible add-on"; failed ones are not "empty".
            val addonCounts = StreamSourcePresentationPolicy.counts(installedAddons)
            when (StreamSourcePresentationPolicy.noLaneOutcome(addonCounts, manifestWaitElapsed)) {
                NoLaneOutcome.WaitForAddons -> {
                    stateFlow.value = StreamsUiState(isAnyLoading = true)
                    setJob(
                        scope.launch {
                            StreamSourcePresentationPolicy.awaitAddonsSettled(AddonRepository.uiState.map { it.addons })
                            ensureActive()
                            setRequestKey(null)
                            fetchStreams(
                                type = type,
                                videoId = videoId,
                                season = season,
                                episode = episode,
                                forceRefresh = false,
                                forceMintIptv = forceMintIptv,
                                parentMetaId = parentMetaId,
                                stateFlow = stateFlow,
                                requestKeyHolder = requestKeyHolder,
                                setRequestKey = setRequestKey,
                                jobHolder = jobHolder,
                                setJob = setJob,
                                badgesHolder = badgesHolder,
                                setBadges = setBadges,
                                manifestWaitElapsed = true,
                            )
                        },
                    )
                }

                NoLaneOutcome.AddonsFailed -> stateFlow.value = StreamsUiState(
                    isAnyLoading = false,
                    emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.StreamFetchFailed,
                )

                NoLaneOutcome.NoCompatibleAddons -> stateFlow.value = StreamsUiState(
                    isAnyLoading = false,
                    emptyStateReason = com.nuvio.app.features.streams.StreamsEmptyStateReason.NoCompatibleAddons,
                )
            }
            return
        }

        val installedAddonOrder = BuiltInUsenetOrder.sourceOrder(
            addonNames = streamAddons.map { it.addonName },
            addonUrls = streamAddons.map { it.manifestUrl },
            usenetName = usenetSource?.addonName,
            addonsAbove = UsenetRepository.sources().addonsAbove,
        )
        val initialGroups = StreamAutoPlaySelector.orderAddonStreams(streamAddons.map { addon ->
            AddonStreamGroup(
                addonName = addon.addonName,
                addonId = addon.addonId,
                streams = emptyList(),
                isLoading = true,
            )
        } + pluginProviderGroups.map { providerGroup ->
            AddonStreamGroup(
                addonName = providerGroup.addonName,
                addonId = providerGroup.addonId,
                streams = emptyList(),
                isLoading = true,
            )
        } + xtreamSourceGroups.map { src ->
            AddonStreamGroup(
                addonName = src.addonName,
                addonId = src.sourceId,
                streams = emptyList(),
                isLoading = true,
            )
        } + serverSources.map { it.loadingGroup() } + listOfNotNull(usenetSource?.loadingGroup()),
            installedAddonOrder, preferredGroupIds, iptvGroupIds, iptvFirst)
        val isInitiallyLoading = initialGroups.any { it.isLoading }
        stateFlow.value = StreamsUiState(
            groups = initialGroups,
            activeAddonIds = initialGroups.map { it.addonId }.toSet(),
            isAnyLoading = isInitiallyLoading,
            orderContext = StreamOrderContext(installedAddonOrder, preferredGroupIds, iptvGroupIds, iptvFirst),
        )

        val badges = DeferredStreamBadges(scope, streamBadgeRules) { matched ->
            stateFlow.update { current ->
                val groups = StreamBadgePresentation.merge(current.groups, matched)
                if (groups === current.groups) current else current.copy(groups = groups)
            }
        }
        setBadges(badges)

        val job = scope.launch {
            val installedAddonIds = streamAddons.map { it.addonId }.toSet()
            val installedAddonNames = installedAddonOrder.toSet()
            val pluginRemainingByAddonId = pluginProviderGroups
                .associate { it.addonId to it.scrapers.size }
                .toMutableMap()
            val pluginFirstErrorByAddonId = mutableMapOf<String, String>()
            val totalTasks = streamAddons.size +
                pluginProviderGroups.sumOf { it.scrapers.size } +
                xtreamSourceGroups.size +
                serverSources.size +
                (if (usenetSource != null) 1 else 0)
            val completions = Channel<StreamLoadCompletion>(capacity = Channel.BUFFERED)
            val debridAvailabilityJobs = mutableListOf<Job>()

            fun publishCompletion(completion: StreamLoadCompletion) {
                if (completions.trySend(completion).isFailure) {
                    log.d { "Ignoring late player stream load completion after channel close" }
                }
            }

            fun presentStreamGroup(group: AddonStreamGroup): AddonStreamGroup {
                val arrangedGroup = UsenetPlayback.arrangeOutcomes(group)
                val badgeGroup = badges.present(arrangedGroup) { stream ->
                    DebridStreamPresentation.rendersBadges(stream, debridSettings)
                }
                return DebridStreamPresentation.apply(
                    groups = listOf(badgeGroup),
                    settings = debridSettings,
                ).firstOrNull() ?: badgeGroup
            }

            fun publishStreamGroup(group: AddonStreamGroup) {
                stateFlow.update { current ->
                    val updated = StreamAutoPlaySelector.orderAddonStreams(
                        groups = current.groups.map { currentGroup ->
                            if (currentGroup.addonId == group.addonId) group else currentGroup
                        },
                        installedOrder = installedAddonOrder,
                        preferredGroupIds = preferredGroupIds,
                        iptvGroupIds = iptvGroupIds,
                        iptvFirst = PlayerSettingsRepository.uiState.value.showIptvSourcesFirst,
                    )
                    val anyLoading = updated.any { it.isLoading }
                    current.copy(
                        groups = updated,
                        isAnyLoading = anyLoading,
                        emptyStateReason = updated.toEmptyStateReason(anyLoading),
                    )
                }
            }

            fun publishStreamGroupAfterCacheCheck(group: AddonStreamGroup) {
                if (group.addonId !in installedAddonIds || group.streams.isEmpty()) {
                    publishStreamGroup(presentStreamGroup(group))
                    return
                }

                val eligibleGroupIds = setOf(group.addonId)
                val shouldWaitForCacheCheck = LocalDebridAvailabilityService.hasPendingCacheCheck(
                    groups = listOf(group),
                    eligibleGroupIds = eligibleGroupIds,
                )
                if (!shouldWaitForCacheCheck) {
                    publishStreamGroup(presentStreamGroup(group))
                    return
                }

                val checkingGroup = LocalDebridAvailabilityService.markChecking(
                    groups = listOf(group),
                    eligibleGroupIds = eligibleGroupIds,
                ).firstOrNull() ?: group

                val availabilityJob = launch {
                    val availabilityGroup = LocalDebridAvailabilityService.annotateCachedAvailability(
                        groups = listOf(checkingGroup),
                        eligibleGroupIds = eligibleGroupIds,
                    ).firstOrNull() ?: checkingGroup
                    publishStreamGroup(presentStreamGroup(availabilityGroup))
                }
                debridAvailabilityJobs += availabilityJob
            }

            // B63: the IPTV match lanes wait past their budget only while these addon/plugin loads
            // are still running — see IptvSourceWaitPolicy.
            val nonIptvLoads = mutableListOf<Job>()
            val othersSettled = Job()

            streamAddons.forEach { addon ->
                nonIptvLoads += launch {
                    val url = buildAddonResourceUrl(
                        manifestUrl = addon.manifest.transportUrl,
                        resource = "stream",
                        type = type,
                        id = videoId,
                    )

                    val displayName = addon.addonName
                    val group = loadAddonLane(displayName, addon.addonId, addon.manifest.logoUrl) {
                        fetchAddonResponseText(url = url, forceRefresh = forceRefresh)
                    }
                    publishCompletion(StreamLoadCompletion.Addon(group))
                }
            }

            xtreamSourceGroups.forEach { src ->
                launch {
                    val group = IptvMatchSourceLane.resolveGroup(src, othersSettled) {
                        streamProvider.resolveMatchStreams(src.sourceId, type, videoId, season, episode)
                    }
                    publishCompletion(StreamLoadCompletion.Addon(group))
                }
            }

            serverSources.forEach { source ->
                launch { publishCompletion(StreamLoadCompletion.Addon(source.loadBounded())) }
            }

            // Upstream's built-in Usenet lane (see StreamsRepository): intermediate per-indexer groups are
            // published directly; only the settled group counts as this lane's one completion.
            usenetSource?.let { source ->
                nonIptvLoads += launch {
                    var last: AddonStreamGroup? = null
                    val settled = try {
                        source.search().collect { group ->
                            last = group
                            if (group.isLoading) publishStreamGroup(presentStreamGroup(group))
                        }
                        (last ?: source.loadingGroup()).copy(isLoading = false)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        (last ?: source.loadingGroup()).copy(isLoading = false, error = error.laneFailureMessage() ?: error.message)
                    }
                    publishCompletion(StreamLoadCompletion.Addon(settled))
                }
            }

            pluginProviderGroups.forEach { providerGroup ->
                val includeScraperNameInSubtitle = false
                providerGroup.scrapers.forEach { scraper ->
                    nonIptvLoads += launch {
                        val completion = SourceLaneGuard.run(deadlineMs = null) {
                            PluginRepository.executeScraper(
                            scraper = scraper,
                            tmdbId = pluginContentId(
                                videoId = videoId,
                                season = season,
                                episode = episode,
                            ),
                            mediaType = type,
                            season = season,
                            episode = episode,
                        ).getOrThrow()
                        }.fold(
                            onSuccess = { results ->
                                StreamLoadCompletion.PluginScraper(
                                    addonId = providerGroup.addonId,
                                    streams = results.map { result ->
                                        result.toStreamItem(
                                            scraper = scraper,
                                            addonName = providerGroup.addonName,
                                            addonId = providerGroup.addonId,
                                            includeScraperNameInSubtitle = includeScraperNameInSubtitle,
                                        )
                                    },
                                    error = null,
                                )
                            },
                            onFailure = { error ->
                                log.w(error) { "Plugin scraper failed: ${scraper.name}" }
                                StreamLoadCompletion.PluginScraper(
                                    addonId = providerGroup.addonId,
                                    streams = emptyList(),
                                    error = error.laneFailureMessage() ?: getString(Res.string.streams_failed_to_load_scraper, scraper.name),
                                )
                            },
                        )
                        publishCompletion(completion)
                    }
                }
            }

            launch {
                nonIptvLoads.joinAll()
                othersSettled.complete()
            }

            repeat(totalTasks) {
                when (val completion = completions.receive()) {
                    is StreamLoadCompletion.Addon -> {
                        publishStreamGroupAfterCacheCheck(completion.group)
                    }

                    is StreamLoadCompletion.PluginScraper -> {
                        val remaining = (pluginRemainingByAddonId[completion.addonId] ?: 1) - 1
                        pluginRemainingByAddonId[completion.addonId] = remaining.coerceAtLeast(0)
                        if (!completion.error.isNullOrBlank() && pluginFirstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                            pluginFirstErrorByAddonId[completion.addonId] = completion.error
                        }

                        stateFlow.update { current ->
                            val updated = StreamAutoPlaySelector.orderAddonStreams(
                                groups = current.groups.map { group ->
                                    if (group.addonId != completion.addonId) {
                                        group
                                    } else {
                                        val mergedStreams = if (completion.streams.isEmpty()) {
                                            group.streams
                                        } else {
                                            (group.streams + completion.streams).sortedForGroupedDisplay()
                                        }
                                        val stillLoading = remaining > 0
                                        val finalError = if (mergedStreams.isEmpty() && !stillLoading) {
                                            pluginFirstErrorByAddonId[completion.addonId]
                                        } else {
                                            null
                                        }
                                        group.copy(
                                            streams = mergedStreams,
                                            isLoading = stillLoading,
                                            error = finalError,
                                        )
                                    }
                                },
                                installedOrder = installedAddonOrder,
                                preferredGroupIds = preferredGroupIds,
                                iptvGroupIds = iptvGroupIds,
                                iptvFirst = PlayerSettingsRepository.uiState.value.showIptvSourcesFirst,
                            )
                            val anyLoading = updated.any { it.isLoading }
                            current.copy(
                                groups = updated,
                                isAnyLoading = anyLoading,
                                emptyStateReason = updated.toEmptyStateReason(anyLoading),
                            )
                        }
                    }
                }
            }

            for (availabilityJob in debridAvailabilityJobs) {
                availabilityJob.join()
            }
            launch {
                DirectDebridStreamPreparer.prepare(
                    streams = stateFlow.value.groups
                        .filter { it.addonId in installedAddonIds }
                        .flatMap { it.streams },
                    season = season,
                    episode = episode,
                    playerSettings = playerSettings,
                    installedAddonNames = installedAddonNames,
                ) { original, prepared ->
                    stateFlow.update { current ->
                        current.copy(
                            groups = DirectDebridStreamPreparer.replacePreparedStream(
                                groups = current.groups,
                                original = original,
                                prepared = prepared,
                                eligibleGroupIds = installedAddonIds,
                            ),
                        )
                    }
                }
            }
            completions.close()
        }
        setJob(job)
    }
}
private data class PlayerInstalledStreamAddonTarget(
    val addonName: String,
    val addonId: String,
    val manifest: com.nuvio.app.features.addons.AddonManifest,
)

private fun StreamsUiState.streamDiagnostics(): String {
    val streamCount = groups.sumOf { it.streams.size }
    val loadingCount = groups.count { it.isLoading }
    val errorCount = groups.count { !it.error.isNullOrBlank() }
    val sampleGroups = groups.take(4).joinToString(prefix = "[", postfix = "]") { group ->
        buildString {
            append(group.addonName)
            append(':')
            append(group.streams.size)
            if (group.isLoading) append(":loading")
            if (!group.error.isNullOrBlank()) append(":error")
        }
    }
    val suffix = if (groups.size > 4) "+${groups.size - 4}" else ""
    return "groups=${groups.size} streams=$streamCount isAnyLoading=$isAnyLoading " +
        "loadingGroups=$loadingCount errorGroups=$errorCount empty=${emptyStateReason ?: "none"} " +
        "sample=$sampleGroups$suffix"
}

private fun com.nuvio.app.features.addons.ManagedAddon.streamAddonInstanceId(manifestId: String): String =
    "addon:$manifestId:$manifestUrl"


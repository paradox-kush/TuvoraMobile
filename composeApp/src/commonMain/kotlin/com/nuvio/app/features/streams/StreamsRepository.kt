package com.nuvio.app.features.streams

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.debrid.DirectDebridStreamPreparer
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.debrid.DebridStreamPresentation
import com.nuvio.app.features.debrid.LocalDebridAvailabilityService
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.pluginContentId
import com.nuvio.app.features.plugins.PluginsUiState
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.servers.loadBounded
import kotlin.concurrent.Volatile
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive

object StreamsRepository {
    private val log = Logger.withTag("StreamsRepo")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(StreamsUiState())
    val uiState: StateFlow<StreamsUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var activeRequestKey: String? = null
    private var deferredBadges: DeferredStreamBadges? = null

    /**
     * Watches add-ons whose manifests were still loading when this list opened (B162). While it runs the
     * list is "still loading", never "no add-on / no streams": [addonManifestsPending] keeps `isAnyLoading` up.
     */
    private var manifestWaitJob: Job? = null
    @Volatile
    private var addonManifestsPending = false

    init {
        // A release that just failed for good, or played, is relabelled and moved in the list on screen.
        scope.launch {
            UsenetPlayback.outcomeChanges.drop(1).collect {
                _uiState.update { current ->
                    val groups = UsenetPlayback.arrangeOutcomes(current.groups)
                    if (groups === current.groups) current else current.copy(groups = groups)
                }
            }
        }
    }

    fun requestToken(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        manualSelection: Boolean = false,
    ): String =
        "$type::$videoId::$season::$episode::$manualSelection"

    fun load(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = false,
        )
    }

    fun reload(type: String, videoId: String, parentMetaId: String? = null, season: Int? = null, episode: Int? = null, manualSelection: Boolean = false) {
        PluginRepository.setLocalPluginSearchPaused(false)
        load(
            type = type,
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
            forceRefresh = true,
        )
    }

    private fun load(
        type: String,
        videoId: String,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        manualSelection: Boolean,
        forceRefresh: Boolean,
        manifestWaitElapsed: Boolean = false,
    ) {
        val streamProvider = com.nuvio.app.core.contracts.StreamSourceAccess.current()
        val pluginUiState = if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.initialize()
            PluginRepository.uiState.value
        } else {
            PluginsUiState(pluginsEnabled = false)
        }
        val requestToken = requestToken(
            type = type,
            videoId = videoId,
            season = season,
            episode = episode,
            manualSelection = manualSelection,
        )
        val requestKey = "$requestToken::pluginsGrouped=${pluginUiState.groupStreamsByRepository}"
        val currentState = _uiState.value
        if (
            !forceRefresh &&
            activeRequestKey == requestKey &&
            (currentState.groups.isNotEmpty() || currentState.emptyStateReason != null || currentState.isAnyLoading)
        ) {
            log.d { "Skipping stream reload for unchanged request type=$type id=$videoId" }
            // Playback paused the badges of the streams shown; back on the list, they carry on.
            deferredBadges?.resume()
            return
        }

        activeRequestKey = requestKey
        activeJob?.cancel()
        manifestWaitJob?.cancel()
        addonManifestsPending = false
        deferredBadges?.cancel()
        deferredBadges = null
        _uiState.value = StreamsUiState(requestToken = requestToken)

        PlayerSettingsRepository.ensureLoaded()
        val playerSettings = PlayerSettingsRepository.uiState.value
        val debridSettings = DebridSettingsRepository.snapshot()
        val streamBadgeRules = StreamBadgeSettingsRepository.snapshot()
        val autoPlayMode = playerSettings.streamAutoPlayMode
        val isAutoPlayEnabled = !manualSelection && autoPlayMode != StreamAutoPlayMode.MANUAL &&
            !(autoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex))

        // Look up persisted binge group when both settings are enabled
        val persistedBingeGroup = if (
            playerSettings.streamAutoPlayPreferBingeGroup &&
            playerSettings.streamAutoPlayReuseBingeGroup
        ) {
            parentMetaId?.let { BingeGroupCacheRepository.get(it) }
        } else null
        val persistedFilename = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getFilename(it) }
        } else null
        val persistedInfoHash = if (persistedBingeGroup != null) {
            parentMetaId?.let { BingeGroupCacheRepository.getInfoHash(it) }
        } else null

        // Enable direct auto-play flow if normal auto-play is enabled,
        // OR if we have a persisted binge group in MANUAL mode
        val bingeGroupDirectFlow = !manualSelection &&
            persistedBingeGroup != null &&
            autoPlayMode == StreamAutoPlayMode.MANUAL
        val isDirectAutoPlayFlow = isAutoPlayEnabled || bingeGroupDirectFlow

        if (isDirectAutoPlayFlow) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isDirectAutoPlayFlow = true,
                autoPlayDecided = true,
                showDirectAutoPlayOverlay = true,
            )
        }

        fun completeDirectSourceState(state: StreamsUiState): StreamsUiState =
            if (streamProvider.isHandledId(videoId)) DirectSourceCompletionPolicy.complete(
                state, playerSettings, manualSelection, persistedBingeGroup,
                debridSettings.canResolvePlayableLinks, debridSettings.activeResolverProviderId,
            ) else state

        val embeddedStreams = MetaDetailsRepository.findEmbeddedStreams(videoId, parentMetaId)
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
            _uiState.value = completeDirectSourceState(StreamsUiState(
                requestToken = requestToken,
                groups = listOf(presentedGroup),
                autoPlayDecided = true,
                activeAddonIds = setOf("embedded"),
                isAnyLoading = false,
            ))
            return
        }

        // Xtream IPTV: a namespaced id resolves to one direct stream — no addons/debrid.
        // (Series episodes are already handled by embedded streams above; this covers VOD
        // movies, which have no videos, and any registered live channel.)
        if (streamProvider.isHandledId(videoId)) {
            // Stalker play URLs are single-use/short-TTL create_link tokens: NEVER serve the
            // registry-cached one (it was consumed by the last play) — force a fresh mint every
            // stream-list build. Xtream/M3U URLs are stable, so the cache stays their fast path.
            val isStalkerSource = streamProvider.isStalkerSource(videoId)
            val directStreams = if (isStalkerSource || streamProvider.needsStreamRegistration(videoId)) emptyList() else streamProvider.directStreamItems(videoId)
            val xtreamStream = directStreams.firstOrNull()
            if (xtreamStream != null) {
                val group = directStreams.asDirectSourceGroup()
                val presentedGroup = StreamBadgePresentation.apply(
                    groups = listOf(group),
                    rules = streamBadgeRules,
                ).firstOrNull() ?: group
                _uiState.value = completeDirectSourceState(StreamsUiState(
                    requestToken = requestToken,
                    groups = listOf(presentedGroup),
                    activeAddonIds = setOf(xtreamStream.addonId),
                    isAnyLoading = false,
                ))
            } else {
                // Registry miss (persisted id not browsed this session) OR a Stalker source whose
                // cached single-use URL must not be replayed: rebuild/re-mint + re-register via
                // MetaDetailsRepository (which fetches vodInfo for the correct container extension,
                // and for Stalker resolves a FRESH create_link), then retry, before giving up.
                _uiState.value = StreamsUiState(requestToken = requestToken, isAnyLoading = true)
                activeJob?.cancel()
                activeJob = scope.launch {
                    val rebuilt = registerDirectIptv {
                        MetaDetailsRepository.ensureXtreamStreamRegistered(videoId, forceFresh = isStalkerSource)
                    }
                    ensureActive()
                    val retriedStreams = if (rebuilt) streamProvider.directStreamItems(videoId) else emptyList()
                    val retried = retriedStreams.firstOrNull()
                    if (retried != null) {
                        val group = retriedStreams.asDirectSourceGroup()
                        val presentedGroup = StreamBadgePresentation.apply(
                            groups = listOf(group),
                            rules = streamBadgeRules,
                        ).firstOrNull() ?: group
                        _uiState.value = completeDirectSourceState(StreamsUiState(
                            requestToken = requestToken,
                            groups = listOf(presentedGroup),
                            activeAddonIds = setOf(retried.addonId),
                            isAnyLoading = false,
                        ))
                    } else {
                        log.w { "Xtream stream short-circuit: no registered item for id=$videoId" }
                        _uiState.value = completeDirectSourceState(StreamsUiState(
                            requestToken = requestToken,
                            isAnyLoading = false,
                            emptyStateReason = StreamsEmptyStateReason.ProviderSourceUnavailable,
                        ))
                    }
                }
            }
            return
        }

        val isNativeServerRequest = ServerStreams.isNativeRequest(videoId)
        val serverSources = ServerStreams.sources(type, videoId, season, episode, forceRefresh, debridSettings)
        val preferredGroupIds = serverSources.filter { it.preferred }.mapTo(mutableSetOf()) { it.addonId }
        PlayerSettingsRepository.ensureLoaded()
        val iptvFirst = PlayerSettingsRepository.uiState.value.showIptvSourcesFirst
        val installedAddons = if (isNativeServerRequest) emptyList() else AddonRepository.uiState.value.addons.enabledAddons()
        val pluginScrapers = if (AppFeaturePolicy.pluginsEnabled && !isNativeServerRequest) {
            PluginRepository.getEnabledScrapersForType(type)
        } else {
            emptyList()
        }
        val pluginProviderGroups = pluginScrapers.toPluginProviderGroups(
            repositories = pluginUiState.repositories,
            groupByRepository = pluginUiState.groupStreamsByRepository,
        )
        // Built-in sources are searched on play, so a title can play even with no addon installed.
        val usenetSource = if (isNativeServerRequest) null else UsenetStreamSource.create(type, videoId, season, episode, parentMetaId)

        // Xtream IPTV as a stream source for TMDB content: each enabled account gets a
        // group; the TMDB->stream match runs per account (index + verify + cache).
        // Xtream + Stalker. The match index builds from player_api bulk lists that only real Xtream
        // panels have, so M3U must stay out (it'd just fail into backoff) — but Stalker takes a
        // different route inside XtreamStreamSource: the portal's own search endpoint. M3U content
        // still plays via its own namespaced hybrid lane (registry ids).
        val xtreamSourceGroups = streamProvider.matchSourceGroups(type)
        val iptvGroupIds = xtreamSourceGroups.mapTo(mutableSetOf()) { it.sourceId }
        log.d { "Xtream match targets: ${xtreamSourceGroups.size} type=$type" }

        if (installedAddons.isEmpty() && pluginProviderGroups.isEmpty() && xtreamSourceGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            _uiState.value = StreamsUiState(
                requestToken = requestToken,
                isAnyLoading = false,
                emptyStateReason = StreamsEmptyStateReason.NoAddonsInstalled,
                autoPlayDecided = true,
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

        log.d { "Found ${streamAddons.size} addons for stream type=$type id=$videoId" }

        // B162: an add-on contributes a lane only once its manifest has loaded. One that is still loading is
        // not "missing", and one that failed to load is not "empty": decide through the policy.
        val addonCounts = StreamSourcePresentationPolicy.counts(installedAddons)
        val waitForManifests = addonCounts.pending > 0 && !manifestWaitElapsed
        val reloadAfterManifests = {
            load(
                type = type,
                videoId = videoId,
                parentMetaId = parentMetaId,
                season = season,
                episode = episode,
                manualSelection = manualSelection,
                forceRefresh = false,
                manifestWaitElapsed = true,
            )
        }

        if (streamAddons.isEmpty() && pluginProviderGroups.isEmpty() && xtreamSourceGroups.isEmpty() && serverSources.isEmpty() && usenetSource == null) {
            when (StreamSourcePresentationPolicy.noLaneOutcome(addonCounts, manifestWaitElapsed)) {
                NoLaneOutcome.WaitForAddons -> {
                    addonManifestsPending = true
                    _uiState.value = StreamsUiState(
                        requestToken = requestToken,
                        isAnyLoading = true,
                        autoPlayDecided = true,
                    )
                    watchPendingManifests(reloadAfterManifests)
                }

                NoLaneOutcome.AddonsFailed -> _uiState.value = StreamsUiState(
                    requestToken = requestToken,
                    isAnyLoading = false,
                    emptyStateReason = StreamsEmptyStateReason.StreamFetchFailed,
                    autoPlayDecided = true,
                )

                NoLaneOutcome.NoCompatibleAddons -> _uiState.value = StreamsUiState(
                    requestToken = requestToken,
                    isAnyLoading = false,
                    emptyStateReason = StreamsEmptyStateReason.NoCompatibleAddons,
                    autoPlayDecided = true,
                )
            }
            return
        }

        // Initialise loading placeholders
        // Built-in Usenet is listed where it was placed among the addons, and counts as one for auto-play.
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
        addonManifestsPending = waitForManifests
        val isInitiallyLoading = initialGroups.any { it.isLoading } || addonManifestsPending
        _uiState.value = StreamsUiState(
            requestToken = requestToken,
            groups = initialGroups,
            activeAddonIds = initialGroups.map { it.addonId }.toSet(),
            isAnyLoading = isInitiallyLoading,
            emptyStateReason = null,
            isDirectAutoPlayFlow = isDirectAutoPlayFlow,
            autoPlayDecided = true,
            showDirectAutoPlayOverlay = isDirectAutoPlayFlow,
            orderContext = StreamOrderContext(installedAddonOrder, preferredGroupIds, iptvGroupIds, iptvFirst),
        )

        if (waitForManifests) watchPendingManifests(reloadAfterManifests)

        // Add-ons that never became a lane (manifest failed, or still pending after the wait) are named as
        // failed instead of silently missing from the list (B186).
        val unavailableAddons = installedAddons.filter { addon ->
            when (StreamSourcePresentationPolicy.readiness(addon)) {
                AddonLaneReadiness.Failed -> true
                AddonLaneReadiness.Pending -> manifestWaitElapsed
                else -> false
            }
        }

        val badges = DeferredStreamBadges(scope, streamBadgeRules) { matched ->
            _uiState.update { current ->
                val groups = StreamBadgePresentation.merge(current.groups, matched)
                if (groups === current.groups) current else current.copy(groups = groups)
            }
        }
        deferredBadges = badges

        activeJob = scope.launch {
            if (unavailableAddons.isNotEmpty()) {
                val unavailableMessage = SourceLaneTimeoutException(StreamSourcePresentationPolicy.MANIFEST_WAIT_MS).laneFailureMessage()
                _uiState.update { current ->
                    current.copy(
                        groups = current.groups + unavailableAddons.map { addon ->
                            AddonStreamGroup(
                                addonName = addon.displayTitle,
                                addonId = "addon-unavailable:${addon.manifestUrl}",
                                streams = emptyList(),
                                isLoading = false,
                                error = addon.errorMessage?.takeIf { it.isNotBlank() } ?: unavailableMessage,
                            )
                        },
                    )
                }
            }
            val completions = Channel<StreamLoadCompletion>(capacity = Channel.BUFFERED)
            val pluginRemainingByAddonId = pluginProviderGroups
                .associate { it.addonId to it.scrapers.size }
                .toMutableMap()
            val pluginFirstErrorByAddonId = mutableMapOf<String, String>()
            val totalTasks = streamAddons.size +
                pluginProviderGroups.sumOf { it.scrapers.size } +
                xtreamSourceGroups.size +
                serverSources.size +
                (if (usenetSource != null) 1 else 0)

            val installedAddonNames = installedAddonOrder.toSet()
            val installedAddonIds = streamAddons.map { it.addonId }.toSet()
            val debridAvailabilityJobs = mutableListOf<Job>()
            val autoPlayAddonIds = installedAddonIds + listOfNotNull(usenetSource?.addonId)
            var autoSelectTriggered = false
            var timeoutElapsed = false
            fun evaluateAutoPlay(bingeGroupOnly: Boolean = false): StreamAutoPlayEvaluation =
                StreamAutoPlaySelector.evaluateAutoPlayStream(
                    streams = _uiState.value.groups.flatMap { it.streams },
                    mode = autoPlayMode,
                    regexPattern = playerSettings.streamAutoPlayRegex,
                    source = playerSettings.streamAutoPlaySource,
                    installedAddonNames = installedAddonNames,
                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                    selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                    preferredBingeGroup = persistedBingeGroup,
                    preferBingeGroupInSelection = persistedBingeGroup != null,
                    bingeGroupOnly = bingeGroupOnly,
                    debridEnabled = debridSettings.canResolvePlayableLinks,
                    activeResolverProviderId = debridSettings.activeResolverProviderId,
                )

            fun settleAutoPlay(evaluation: StreamAutoPlayEvaluation) {
                if (autoSelectTriggered) return
                autoSelectTriggered = true
                _uiState.update { current ->
                    if (evaluation.stream == null) {
                        current.copy(
                            autoPlayStream = null,
                            autoPlayCandidates = emptyList(),
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                        )
                    } else {
                        current.copy(
                            autoPlayStream = evaluation.stream,
                            autoPlayCandidates = evaluation.readyStreams,
                        )
                    }
                }
            }

            fun updateAutoPlayAfterStreamsChanged() {
                if (!isDirectAutoPlayFlow || autoSelectTriggered) return

                // Try binge group + filename first (most precise), then infoHash
                if (persistedBingeGroup != null && !timeoutElapsed) {
                    val allStreams = _uiState.value.groups.flatMap { it.streams }
                    // Filename match
                    if (persistedFilename != null) {
                        val nextFilename = run {
                            val extracted = FilenameEpisodeMatcher.extractSeasonEpisode(persistedFilename)
                            if (extracted != null) {
                                FilenameEpisodeMatcher.buildNextFilename(
                                    persistedFilename, extracted.first, extracted.second, season, episode ?: 0
                                ) ?: persistedFilename
                            } else persistedFilename
                        }
                        val bingeAndFilename = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                FilenameEpisodeMatcher.matches(stream.behaviorHints.filename, nextFilename)
                        }
                        if (bingeAndFilename != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndFilename, allStreams))
                            return
                        }
                    }
                    // InfoHash match (fallback when filename didn't match or was null)
                    if (persistedInfoHash != null) {
                        val bingeAndInfoHash = allStreams.firstOrNull { stream ->
                            stream.behaviorHints.bingeGroup == persistedBingeGroup &&
                                stream.infoHash?.equals(persistedInfoHash, ignoreCase = true) == true
                        }
                        if (bingeAndInfoHash != null) {
                            settleAutoPlay(StreamAutoPlayEvaluation(bingeAndInfoHash, allStreams))
                            return
                        }
                    }
                }

                val earlyEvaluation = when {
                    timeoutElapsed -> evaluateAutoPlay()
                    persistedBingeGroup != null -> evaluateAutoPlay(bingeGroupOnly = true)
                    else -> null
                }
                if (earlyEvaluation?.stream != null) {
                    settleAutoPlay(earlyEvaluation)
                    return
                }

                if (
                    _uiState.value.groups.areAutoPlaySourcesLoaded(
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonIds = autoPlayAddonIds,
                    )
                ) {
                    settleAutoPlay(evaluateAutoPlay())
                }
            }

            fun publishCompletion(completion: StreamLoadCompletion) {
                if (completions.trySend(completion).isFailure) {
                    log.d { "Ignoring late stream load completion after channel close" }
                }
            }

            fun presentStreamGroup(group: AddonStreamGroup): AddonStreamGroup {
                // Results held from earlier predate releases tried since: label and arrange them again.
                val arrangedGroup = UsenetPlayback.arrangeOutcomes(group)
                val badgeGroup = badges.present(arrangedGroup) { stream ->
                    DebridStreamPresentation.rendersBadges(stream, debridSettings)
                }
                return DebridStreamPresentation.apply(
                    groups = listOf(badgeGroup),
                    settings = debridSettings,
                ).firstOrNull() ?: badgeGroup
            }

            fun publishAddonGroup(group: AddonStreamGroup) {
                _uiState.update { current ->
                    val updated = StreamAutoPlaySelector.orderAddonStreams(
                        groups = current.groups.map { currentGroup ->
                            if (currentGroup.addonId == group.addonId) group else currentGroup
                        },
                        installedOrder = installedAddonOrder,
                        preferredGroupIds = preferredGroupIds,
                        iptvGroupIds = iptvGroupIds,
                        iptvFirst = PlayerSettingsRepository.uiState.value.showIptvSourcesFirst,
                    )
                    val anyLoading = updated.any { it.isLoading } || addonManifestsPending
                    current.copy(
                        groups = updated,
                        isAnyLoading = anyLoading,
                        emptyStateReason = updated.toEmptyStateReason(anyLoading),
                    )
                }
                updateAutoPlayAfterStreamsChanged()
            }

            fun publishAddonGroupAfterCacheCheck(group: AddonStreamGroup) {
                if (group.addonId !in installedAddonIds || group.streams.isEmpty()) {
                    publishAddonGroup(presentStreamGroup(group))
                    return
                }

                val eligibleGroupIds = setOf(group.addonId)
                val shouldWaitForCacheCheck = LocalDebridAvailabilityService.hasPendingCacheCheck(
                    groups = listOf(group),
                    eligibleGroupIds = eligibleGroupIds,
                )
                if (!shouldWaitForCacheCheck) {
                    publishAddonGroup(presentStreamGroup(group))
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
                    publishAddonGroup(presentStreamGroup(availabilityGroup))
                }
                debridAvailabilityJobs += availabilityJob
            }

            updateAutoPlayAfterStreamsChanged()

            val timeoutJob = if (isDirectAutoPlayFlow) {
                val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds
                val isUnlimitedTimeout = timeoutSeconds == Int.MAX_VALUE
                // Timeout semantics:
                // - 0 (instant): timeoutElapsed immediately, full select on each response
                // - 1-30 (bounded): wait the configured delay, then full select
                // - unlimited (Int.MAX_VALUE): timeoutElapsed immediately, full select on each response,
                //   with 60s hard fallback to stream picker
                if (timeoutSeconds <= 0 || isUnlimitedTimeout) {
                    timeoutElapsed = true
                    // For unlimited: launch a hard 60s fallback to dismiss overlay
                    if (isUnlimitedTimeout) {
                        launch {
                            delay(60_000L)
                            if (!autoSelectTriggered) {
                                settleAutoPlay(evaluateAutoPlay())
                            }
                        }
                    } else {
                        null
                    }
                } else {
                    // Bounded timeout (1-30s)
                    launch {
                        delay(timeoutSeconds * 1_000L)
                        timeoutElapsed = true
                        if (!autoSelectTriggered) {
                            val allStreams = _uiState.value.groups.flatMap { it.streams }
                            if (allStreams.isNotEmpty()) {
                                val evaluation = evaluateAutoPlay()
                                if (evaluation.stream != null || !evaluation.hasPendingDebridCandidate) {
                                    settleAutoPlay(evaluation)
                                }
                            }
                        }
                    }
                }
            } else {
                null
            }

            // The list's own backstop (B186): a lane that ignores every lane-level bound (a plugin runtime that
            // never returns) must not hold the screen on "loading" forever. The screen stops waiting, names the
            // lane as timed out and shows what it has; a late completion can still land afterwards.
            val backstopJob = launch {
                delay(StreamSourcePresentationPolicy.LIST_BACKSTOP_MS)
                val stalledMessage = SourceLaneTimeoutException(StreamSourcePresentationPolicy.LIST_BACKSTOP_MS).laneFailureMessage()
                    ?: "This source did not answer in time."
                log.w { "Stream list backstop reached for type=$type id=$videoId; ending stalled lanes" }
                _uiState.update { current ->
                    val ended = StreamSourcePresentationPolicy.endStalledLanes(current.groups, stalledMessage)
                    current.copy(
                        groups = ended,
                        isAnyLoading = addonManifestsPending,
                        emptyStateReason = ended.toEmptyStateReason(addonManifestsPending),
                    )
                }
                if (isDirectAutoPlayFlow && !autoSelectTriggered) {
                    settleAutoPlay(evaluateAutoPlay())
                }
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
                    log.d { "Fetching streams from: $url" }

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
                        // Retry / refresh is the viewer asking again: a playlist whose catalog failed tries now.
                        if (forceRefresh) streamProvider.retryMatchSource(src.sourceId, type)
                        streamProvider.resolveMatchStreams(src.sourceId, type, videoId, season, episode)
                    }
                    publishCompletion(StreamLoadCompletion.Addon(group))
                    // "Still loading" ends when the download does: ask this one lane again, once (B336 follow-up).
                    IptvMatchSourceLane.reaskWhenSettled(group, streamProvider.matchSourceBusy(src.sourceId)) {
                        IptvMatchSourceLane.resolveGroup(src, othersSettled) {
                            streamProvider.resolveMatchStreams(src.sourceId, type, videoId, season, episode)
                        }
                    }?.let { publishAddonGroup(presentStreamGroup(it)) }
                }
            }

            serverSources.forEach { source ->
                launch { publishCompletion(StreamLoadCompletion.Addon(source.loadBounded())) }
            }

            // Upstream's built-in Usenet lane. Its search emits a group per indexer answer and stays loading
            // until the last one; the fork counts one completion per lane, so intermediate groups are
            // published directly and only the settled group goes through the completion channel.
            usenetSource?.let { source ->
                nonIptvLoads += launch {
                    var last: AddonStreamGroup? = null
                    val settled = try {
                        source.search().collect { group ->
                            last = group
                            if (group.isLoading) publishAddonGroup(presentStreamGroup(group))
                        }
                        (last ?: source.loadingGroup()).copy(isLoading = false)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        // A failed lane is reported on its group, never allowed to cancel the whole list.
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
                        val result = completion.group
                        publishAddonGroupAfterCacheCheck(result)
                    }

                    is StreamLoadCompletion.PluginScraper -> {
                        val remaining = (pluginRemainingByAddonId[completion.addonId] ?: 1) - 1
                        pluginRemainingByAddonId[completion.addonId] = remaining.coerceAtLeast(0)
                        if (!completion.error.isNullOrBlank() && pluginFirstErrorByAddonId[completion.addonId].isNullOrBlank()) {
                            pluginFirstErrorByAddonId[completion.addonId] = completion.error
                        }

                        _uiState.update { current ->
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
                            val anyLoading = updated.any { it.isLoading } || addonManifestsPending
                            current.copy(
                                groups = updated,
                                isAnyLoading = anyLoading,
                                emptyStateReason = updated.toEmptyStateReason(anyLoading),
                            )
                        }
                        updateAutoPlayAfterStreamsChanged()
                    }

                }
            }

            for (availabilityJob in debridAvailabilityJobs) {
                availabilityJob.join()
            }

            launch {
                DirectDebridStreamPreparer.prepare(
                    streams = _uiState.value.groups
                        .filter { it.addonId in installedAddonIds }
                        .flatMap { it.streams },
                    season = season,
                    episode = episode,
                    playerSettings = playerSettings,
                    installedAddonNames = installedAddonNames,
                ) { original, prepared ->
                    _uiState.update { current ->
                        current.copy(
                            groups = DirectDebridStreamPreparer.replacePreparedStream(
                                groups = current.groups,
                                original = original,
                                prepared = prepared,
                                eligibleGroupIds = installedAddonIds,
                            ),
                        )
                    }
                    updateAutoPlayAfterStreamsChanged()
                }
            }

            if (isDirectAutoPlayFlow && !autoSelectTriggered) {
                settleAutoPlay(evaluateAutoPlay())
            }
            timeoutJob?.cancel()
            backstopJob.cancel()
        }
    }

    /**
     * Waits (bounded) for add-ons whose manifests were still loading when the list opened. A list that already
     * has streams just stops claiming to load; one that has none runs again with the add-ons that arrived.
     */
    private fun watchPendingManifests(reload: () -> Unit) {
        manifestWaitJob?.cancel()
        manifestWaitJob = scope.launch {
            StreamSourcePresentationPolicy.awaitAddonsSettled(AddonRepository.uiState.map { it.addons })
            ensureActive()
            addonManifestsPending = false
            if (_uiState.value.hasAnyStreams) {
                _uiState.update { current ->
                    val anyLoading = current.groups.any { it.isLoading }
                    current.copy(
                        isAnyLoading = anyLoading,
                        emptyStateReason = current.groups.toEmptyStateReason(anyLoading),
                    )
                }
            } else {
                activeRequestKey = null
                reload()
            }
        }
    }

    /** F100 inline switch: flips the same setting as Settings and re-orders the visible list now. */
    fun setIptvFirst(enabled: Boolean) {
        PlayerSettingsRepository.setShowIptvSourcesFirst(enabled)
        _uiState.update { IptvFirstSwitchPolicy.reorder(it, enabled) }
    }

    fun selectFilter(addonId: String?) {
        _uiState.update { it.withSelectedFilter(addonId) }
    }

    fun consumeAutoPlay() {
        activeRequestKey = null
        _uiState.update {
            it.copy(
                autoPlayStream = null,
                autoPlayCandidates = emptyList(),
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
            )
        }
    }

    fun skipAutoPlayStream(stream: StreamItem): Boolean {
        var hasNext = false
        _uiState.update { current ->
            val failedIndex = current.autoPlayCandidates.indexOf(stream)
            val remaining = if (failedIndex >= 0) {
                current.autoPlayCandidates.drop(failedIndex + 1)
            } else {
                current.autoPlayCandidates.drop(1)
            }
            hasNext = remaining.isNotEmpty()
            current.copy(
                autoPlayStream = remaining.firstOrNull(),
                autoPlayCandidates = remaining,
                isDirectAutoPlayFlow = remaining.isNotEmpty(),
                showDirectAutoPlayOverlay = remaining.isNotEmpty(),
                overlayMessage = null,
            )
        }
        return hasNext
    }

    fun cancelLoading() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        manifestWaitJob?.cancel()
        manifestWaitJob = null
        addonManifestsPending = false
        // This hands over to playback: badges wait so they don't slow its start.
        deferredBadges?.pause()
        _uiState.update { current ->
            if (!current.isAnyLoading && current.groups.none { it.isLoading }) {
                current
            } else {
                val updatedGroups = current.groups.map { group ->
                    if (group.isLoading) group.copy(isLoading = false) else group
                }
                current.copy(
                    groups = updatedGroups,
                    isAnyLoading = false,
                    emptyStateReason = if (updatedGroups.isEmpty()) {
                        current.emptyStateReason
                    } else {
                        updatedGroups.toEmptyStateReason(anyLoading = false)
                    },
                )
            }
        }
    }

    fun clear() {
        PluginRepository.setLocalPluginSearchPaused(true)
        activeJob?.cancel()
        activeJob = null
        manifestWaitJob?.cancel()
        manifestWaitJob = null
        addonManifestsPending = false
        deferredBadges?.cancel()
        deferredBadges = null
        activeRequestKey = null
        _uiState.value = StreamsUiState()
    }

    fun setOverlayVisible(visible: Boolean, message: String? = null) {
        _uiState.update { it.copy(showDirectAutoPlayOverlay = visible, overlayMessage = message) }
    }
}

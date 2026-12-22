package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.creditsStartSeconds
import androidx.compose.runtime.setValue
import com.nuvio.app.features.tracking.TrackingScrobbleCoordinator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.nuvio.app.core.analytics.Breadcrumbs
import com.nuvio.app.core.analytics.LivePlaybackFreezeReporter
import com.nuvio.app.core.analytics.LivePlaybackReconnector
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.p2p.TorrentStartWatch
import com.nuvio.app.features.p2p.TorrentErrorRecoveryPolicy
import com.nuvio.app.features.party.PartyRepository
import com.nuvio.app.features.p2p.formatP2pMegabytes
import com.nuvio.app.features.p2p.formatP2pSpeed
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.ExternalPlayerAvailability
import com.nuvio.app.features.streams.streamAddonInstanceId
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.isIos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource
import com.nuvio.app.core.telemetry.api.FallbackTrigger
import com.nuvio.app.core.telemetry.api.PlaybackEngine
import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import com.nuvio.app.core.telemetry.api.PlaybackKind
import com.nuvio.app.core.telemetry.api.PlaybackSignal
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerScreenRuntime.RenderPlayerRuntimeUi(
    partyPanelWidth: Dp,
    partyPanelInset: Dp,
    dockPartyPanel: Boolean,
) {
    val runtime = this
    val isInPip = rememberIsInPictureInPicture()
    val displayedPositionMs = scrubbingPositionMs ?: playbackSnapshot.positionMs
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    val currentGestureFeedback = liveGestureFeedback ?: gestureFeedback
    val isP2pPlaybackActive = activeTorrentInfoHash != null
    val p2pConnecting = p2pStreamingState as? P2pStreamingState.Connecting
    val p2pStats = p2pStreamingState as? P2pStreamingState.Streaming
    val p2pPeerInfo = p2pStats?.let { stats ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            stats.seeds,
            stats.peers,
        )
    }
    val p2pDownloadSpeed = p2pStats?.let { formatP2pSpeed(it.downloadSpeed) }
    val p2pLoadingBytes = p2pStats?.let { maxOf(it.downloadedBytes, it.deliveredBytes) } ?: 0L
    val connectingPeerInfo = p2pConnecting?.let { state ->
        org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_peer_info,
            state.seeds,
            state.peers,
        )
    }
    val p2pInitialLoadingMessage = when {
        !isP2pPlaybackActive || initialLoadCompleted -> null
        p2pConnecting != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                p2pConnectingPhaseLabel(p2pConnecting.phase)
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_connecting_status,
                    p2pConnectingPhaseLabel(p2pConnecting.phase),
                    connectingPeerInfo.orEmpty(),
                    formatP2pSpeed(p2pConnecting.downloadSpeed),
                )
            }
        }
        p2pStats != null -> {
            if (p2pSettingsUiState.hideTorrentStats) {
                null
            } else {
                org.jetbrains.compose.resources.stringResource(
                    nuvio.composeapp.generated.resources.Res.string.player_torrent_loading_status,
                    formatP2pMegabytes(p2pLoadingBytes),
                    p2pPeerInfo.orEmpty(),
                    p2pDownloadSpeed.orEmpty(),
                )
            }
        }
        else -> org.jetbrains.compose.resources.stringResource(
            nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
        )
    }
    val bufferedAheadMs = (playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs)
        .coerceAtLeast(0L)
    val p2pInitialLoadingProgress = when {
        !isP2pPlaybackActive || initialLoadCompleted || p2pStats == null -> null
        else -> p2pInitialLoadingProgress(
            bufferedAheadMs = bufferedAheadMs,
            downloadedBytes = p2pStats.downloadedBytes,
            deliveredBytes = p2pStats.deliveredBytes,
        )
    }
    val showP2pRebufferStats = isP2pPlaybackActive &&
        initialLoadCompleted &&
        playbackSnapshot.isLoading &&
        p2pStats != null &&
        !p2pSettingsUiState.hideTorrentStats
    val p2pRebufferMessage = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000L)
                .coerceAtLeast(0L)
            "${bufferedSeconds}s buffered · ${p2pPeerInfo.orEmpty()} · ${p2pDownloadSpeed.orEmpty()}"
        }
    }
    val p2pRebufferProgress = when {
        !showP2pRebufferStats -> null
        else -> {
            val bufferedSeconds = ((playbackSnapshot.bufferedPositionMs - playbackSnapshot.positionMs) / 1000f)
                .coerceAtLeast(0f)
            (bufferedSeconds / 10f).coerceIn(0f, 1f)
        }
    }
    val gestureCallbacks = rememberSurfaceGestureCallbacks()
    val fold = LocalFold.current?.takeIf { !isInPip }
    val videoModifier = if (fold != null) Modifier.fillMaxWidth().height(fold.top) else Modifier.fillMaxSize()
    val panelModifier = if (fold != null) Modifier.fillMaxSize().padding(top = fold.bottom) else Modifier.fillMaxSize()
    val playbackGesturesEnabled = initialLoadCompleted && errorMessage == null
    val keyFocusRequester = remember { FocusRequester() }
    LaunchedEffect(keyFocusRequester) {
        keyFocusRequester.requestFocus()
    }

    BindAutoSyncRuntimeEffects() // AutoSync hook

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(end = partyPanelInset)
            .clipToBounds()
            .onSizeChanged { layoutSize = it }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || playerControlsLocked) return@onKeyEvent false
                when {
                    event.key == Key.Spacebar -> togglePlayback()
                    event.key == Key.DirectionLeft && playbackGesturesEnabled -> seekBy(-10_000L)
                    event.key == Key.DirectionRight && playbackGesturesEnabled -> seekBy(10_000L)
                    event.key == Key.DirectionUp -> changeVolumeBy(PlayerKeyVolumeStep)
                    event.key == Key.DirectionDown -> changeVolumeBy(-PlayerKeyVolumeStep)
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusRequester(keyFocusRequester)
            .focusable()
            .playerSurfaceTapGestures(
                layoutSize = layoutSize,
                playbackGesturesEnabled = playbackGesturesEnabled,
                playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                onSurfaceTap = gestureCallbacks.onSurfaceTap,
                onSurfaceDoubleTap = gestureCallbacks.onSurfaceDoubleTap,
                activateHoldToSpeedState = gestureCallbacks.activateHoldToSpeed,
                deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
            )
            .playerSurfaceDragGestures(
                gestureController = gestureController,
                layoutSize = layoutSize,
                playbackGesturesEnabled = playbackGesturesEnabled,
                sideGestureSystemEdgeExclusionPx = sideGestureSystemEdgeExclusionPx,
                horizontalSeekSystemEdgeExclusionPx = horizontalSeekSystemEdgeExclusionPx,
                playerControlsLockedState = gestureCallbacks.playerControlsLocked,
                touchGesturesEnabledState = gestureCallbacks.touchGesturesEnabled,
                isHoldToSpeedGestureActiveState = gestureCallbacks.isHoldToSpeedGestureActive,
                currentPositionMsState = gestureCallbacks.currentPositionMs,
                currentDurationMsState = gestureCallbacks.currentDurationMs,
                deactivateHoldToSpeedState = gestureCallbacks.deactivateHoldToSpeed,
                showHorizontalSeekPreviewState = gestureCallbacks.showHorizontalSeekPreview,
                showBrightnessFeedbackState = gestureCallbacks.showBrightnessFeedback,
                showVolumeFeedbackState = gestureCallbacks.showVolumeFeedback,
                clearLiveGestureFeedbackState = gestureCallbacks.clearLiveGestureFeedback,
                revealLockedOverlayState = gestureCallbacks.revealLockedOverlay,
                commitHorizontalSeekState = gestureCallbacks.commitHorizontalSeek,
            ),
    ) {
        val playerSurfaceSourceUrl = if (isP2pPlaybackActive) p2pResolvedSourceUrl else activeSourceUrl
        val playbackKey = activePlaybackKey
        val initialPositionRequestKey = currentInitialPositionRequestKey()
        // Live channels reached through the full player (rather than the docked Live TV screen)
        // can wedge the same way, with no error for any existing report path to see.
        val isLiveStream = activeStreamType.equals("live", ignoreCase = true)
        val freezeReporter = remember { LivePlaybackFreezeReporter() }
        // Decode-health telemetry (reporting only): one reporter per player session, fed from the same snapshots.
        val decodeHealthReporter = remember { newDecodeHealthReporter() }
        val singleUseLink = remember(activeVideoId, isLiveStream) {
            LiveLinkReconnectPolicy.modeFor(
                isStalkerSource = activeVideoId?.let {
                    com.nuvio.app.core.contracts.StreamSourceAccess.current().isStalkerSource(it)
                } == true,
                isLive = isLiveStream,
            ) == LiveLinkReconnectPolicy.Mode.SINGLE_USE
        }
        // AutoSync reads the stream URL itself (Range requests): never for an own-source (IPTV/Stalker/
        // Xtream), live or catch-up link (a catch-up replay stays streamType "live" here), which a side
        // request can spend or drop.
        val autoSyncMayProbeSource = remember(activeVideoId, activeProviderAddonId, activeStreamType, contentType, singleUseLink) {
            com.nuvio.app.features.autosync.AutoSyncSourcePolicy.mayProbe(
                activeVideoId = activeVideoId,
                providerAddonId = activeProviderAddonId,
                streamType = activeStreamType,
                contentType = contentType,
                singleUseLink = singleUseLink,
            )
        }
        val freezeReconnector = remember { LivePlaybackReconnector(freezeReporter) }
        // The ladder belongs to the channel: a zap or the viewer's Retry starts it over; the
        // pipeline's own reconnects and re-mints (a new URL every time) never do.
        LaunchedEffect(activeVideoId) {
            freezeReconnector.onChannelChanged()
            liveReconnectStatus = null
            liveStalled = false
        }
        LaunchedEffect(liveUserRetryGeneration) {
            if (liveUserRetryGeneration > 0) freezeReconnector.onUserRetry()
            liveReconnectStatus = null
            liveStalled = false
        }
        val liveReconnectFailedMessage = stringResource(Res.string.player_live_reconnect_failed)
        // B309/B315 backstop (bounded-load rule 3, same as LiveTvScreen): while the picture is stalled, a reconnect that
        // tears the engine down emits no snapshot, so the incident clock is also ticked here and still ends in the
        // terminal error with Retry. Runs only while stalled and composed; it makes no request.
        // STARTED, not RESUMED: picture-in-picture is watching, the background is not (6CGW8YVP).
        val stallLifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(activeVideoId, liveStalled, isLiveStream, stallLifecycleOwner) {
            if (!isLiveStream || !liveStalled) return@LaunchedEffect
            stallLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) { // ends when the effect leaves composition (delay is cancellable); makes no request
                    kotlinx.coroutines.delay(1_000L)
                    if (freezeReconnector.onStallTick(com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs())) {
                        liveStalled = false
                        liveReconnectStatus = null
                        liveReconnectFailed = true
                        errorMessage = liveReconnectFailedMessage
                        return@repeatOnLifecycle
                    }
                }
            }
        }
        // Reset per source so a reconnect or source switch records a fresh start; the persisted
        // side of the breadcrumb is what says "died while streaming" on the next launch.
        val playbackStartRecorded = remember(playerSurfaceSourceUrl) { mutableStateOf(false) }
        // Time to first frame runs from the moment this source was asked for (a failover or Retry on the same source
        // keeps counting: the viewer waited that long). The first-frame signal is the app's own start policy.
        val ttffMark = remember(playerSurfaceSourceUrl) { TimeSource.Monotonic.markNow() }
        DisposableEffect(playerSurfaceSourceUrl) {
            onDispose {
                if (isLiveStream) freezeReporter.onLiveSnapshotStopped(playbackSnapshot)
                Breadcrumbs.playbackStopped()
            }
        }

        val resolvedAutoEngineState = remember(sourcePlaybackKey) {
            mutableStateOf<AndroidPlaybackEngine?>(null)
        }
        if (!initialLoadCompleted || resolvedAutoEngineState.value == null) {
            resolvedAutoEngineState.value = resolveAutoPlaybackEngine(
                playbackEngineSetting = playerSettingsUiState.androidPlaybackEngine,
                videoId = activeVideoId,
                streamFilename = activeTorrentFilename ?: activeStreamFilename,
                streamName = activeStreamTitle,
                streamDescription = activeStreamSubtitle,
                contentTitle = title,
                genres = playerMeta?.genres.orEmpty(),
                country = playerMeta?.country,
            )
        }
        val resolvedAutoEngine = resolvedAutoEngineState.value

        var trackersPrepared by remember { mutableStateOf(false) }
        // Upstream (Simkl rewatch): trackers may ask a question before playback starts. The VOD start
        // deadline below does not count that wait (it is the viewer's, not the source's).
        LaunchedEffect(Unit) {
            val media = currentTrackingMedia()
            if (media.hasResolvableIdentity) {
                TrackingScrobbleCoordinator.preparePlayback(
                    media = media,
                    progressPercent = ((initialProgressFraction ?: 0f) * 100f).toDouble(),
                )
            }
            trackersPrepared = true
        }

        // B214/B217: a VOD start that never shows a frame ends in Failed + Retry (the engine's own
        // watchdogs cannot cover a native open that never returns). The clock counts only active
        // time (not paused or backgrounded), restarts on a new source, Retry and "Start from
        // beginning", and is kept across an engine failover (keyed on the source, not the engine).
        val vodStartFailedMessage = stringResource(Res.string.player_vod_start_failed)
        val startLifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(sourcePlaybackKey, startOverGeneration, vodStartRetryGeneration) {
            vodStartFailed = false
            val clock = StartDeadlineClock()
            clock.reset(0L)
            val origin = TimeSource.Monotonic.markNow()
            while (true) {
                delay(VodStartDeadlinePolicy.POLL_INTERVAL_MS)
                val inForeground = startLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                val elapsedMs = clock.tick(origin.elapsedNow().inWholeMilliseconds, suspended = !shouldPlay || !inForeground || !trackersPrepared)
                when (
                    VodStartDeadlinePolicy.decide(
                        elapsedMs = elapsedMs,
                        started = resumePlaybackStarted,
                        isLive = isLiveStream,
                        isTorrent = activeTorrentInfoHash != null,
                        suspended = !shouldPlay || !inForeground || !trackersPrepared,
                        hasError = errorMessage != null,
                        canFailover = playerSettingsUiState.autoSwitchPlaybackEngineOnError &&
                            !engineFailoverTriggered && !engineFailoverDisarmed,
                    )
                ) {
                    VodStartDeadlinePolicy.Action.Wait -> Unit
                    VodStartDeadlinePolicy.Action.FailOver ->
                        maybeFailoverPlaybackEngine(resolvedAutoEngineState.value, trigger = FallbackTrigger.TIMEOUT)
                    VodStartDeadlinePolicy.Action.Fail -> {
                        vodStartFailed = true
                        errorMessage = vodStartFailedMessage
                        controlsVisible = !playerControlsLocked
                        // Park the engine so a late-completing open cannot play behind the dialog;
                        // Retry sets shouldPlay again.
                        shouldPlay = false
                        return@LaunchedEffect
                    }
                }
            }
        }

        // Fork: a torrent start always ends (VodStartDeadlinePolicy skips torrents, which legitimately take long).
        // Each second the engine's sample (peers, bytes) goes to TorrentStartWatch: nobody sharing or no bytes for
        // its window fails with Retry; bytes arriving keep it waiting. Time counts only while the viewer waits.
        // Re-armed per torrent and per restart (the viewer's Retry bumps p2pRestartGeneration).
        val torrentNoPeersMessage = stringResource(Res.string.torrent_error_no_peers)
        val torrentStalledMessage = stringResource(Res.string.torrent_error_stalled)
        LaunchedEffect(activeTorrentInfoHash, activeTorrentFileIdx, p2pRestartGeneration) {
            if (activeTorrentInfoHash == null) return@LaunchedEffect
            val watch = TorrentStartWatch()
            val clock = StartDeadlineClock()
            clock.reset(0L)
            val origin = TimeSource.Monotonic.markNow()
            while (true) {
                delay(TorrentStartWatch.TICK_MS)
                val inForeground = startLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                // A tracker question (Simkl rewatch) is the viewer's wait, not the swarm's: same as the VOD deadline.
                val suspended = !shouldPlay || !inForeground || !trackersPrepared || errorMessage != null
                val activeMs = clock.tick(origin.elapsedNow().inWholeMilliseconds, suspended)
                val engineState = P2pStreamingEngine.state.value
                val sample = TorrentStartWatch.Sample.of(engineState)
                if (resumePlaybackStarted) {
                    reportTorrentStart(TorrentStartWatch.OUTCOME_LOADED, activeMs, sample)
                    return@LaunchedEffect
                }
                // An engine error is owned by the torrent error effect, which shows it with Retry.
                if (engineState is P2pStreamingState.Error) return@LaunchedEffect
                if (suspended) continue
                val verdict = watch.onSample(activeMs, sample)
                val outcome = TorrentStartWatch.outcomeOf(verdict) ?: continue
                reportTorrentStart(outcome, activeMs, sample)
                // Same terminal state as a torrent engine error: Retry reopens this torrent (restartTorrentStreamAt).
                torrentRetryResume = sourceSwapStart()
                P2pStreamingEngine.stopStream()
                torrentErrorFailed = true
                p2pResolvedSourceUrl = null
                playerController = null
                playerControllerSourceUrl = null
                playbackSnapshot = PlayerPlaybackSnapshot()
                initialLoadCompleted = true
                errorMessage = if (verdict == TorrentStartWatch.Verdict.NO_PEERS) torrentNoPeersMessage else torrentStalledMessage
                controlsVisible = !playerControlsLocked
                return@LaunchedEffect
            }
        }

        if (playerSurfaceSourceUrl != null && trackersPrepared) {
            // startOverGeneration: "Start from beginning" re-mounts the surface to reopen at 0:00.
            key(playbackKey, startOverGeneration) {
                val active = remember { mutableStateOf(true) }
                DisposableEffect(Unit) {
                    onDispose { active.value = false }
                }
                PlatformPlayerSurface(
                    sourceUrl = playerSurfaceSourceUrl,
                    sourceAudioUrl = activeSourceAudioUrl,
                    sourceHeaders = activeSourceHeaders,
                    sourceResponseHeaders = activeSourceResponseHeaders,
                    clearKeys = activeStream?.behaviorHints?.clearKeys,
                    externalSubtitles = externalSubtitles,
                    streamType = activeStreamType,
                    // A live Stalker create_link is spent after its first open: the engine must not
                    // re-open it after a drop; the credential refresh mints a fresh one.
                    singleUseLink = singleUseLink,
                    autoSyncMayProbeSource = autoSyncMayProbeSource,
                    playbackSurface = LIVE_FREEZE_SURFACE_PLAYER,
                    modifier = videoModifier,
                    playWhenReady = shouldPlay,
                    initialPositionMs = activeInitialPositionMs.takeIf { it > 0L },
                    initialProgressFraction = activeInitialProgressFraction,
                    initialPositionRequestKey = initialPositionRequestKey,
                    resizeMode = if (partyPanelInset > 0.dp) PlayerResizeMode.Fit else resizeMode,
                    videoZoom = videoZoom,
                    playbackEngine = playbackEngineOverride ?: resolvedAutoEngine,
                    onInitialPositionHandled = { key, handled ->
                        if (active.value && playbackKey == activePlaybackKey && key == currentInitialPositionRequestKey()) {
                            initialSeekApplied = handled
                        }
                    },
                    onControllerReady = { controller ->
                        if (active.value && playbackKey == activePlaybackKey) {
                            playerController = controller
                            playerControllerSourceUrl = activeSourceUrl
                        }
                    },
                    onSnapshot = { snapshot ->
                        if (!active.value || !updatePlaybackSnapshot(snapshot, playbackKey)) return@PlatformPlayerSurface
                        refreshAudioTracksIfChanged()
                        if (!snapshot.isLoading) initialLoadCompleted = true
                        if (!resumePlaybackStarted && ResumeLoadPolicy.playbackStarted(
                                snapshot.videoProgressTicks, snapshot.hasVideoTrack, snapshot.positionMs, activeInitialPositionMs,
                            )
                        ) {
                            resumePlaybackStarted = true
                        }
                        // Re-arm the credential-refresh loop guard once the stream has genuinely recovered
                        // (played continuously well past the refresh baseline). A short-TTL link that dies
                        // ~5s after minting never reaches this threshold, so it cannot re-arm the loop.
                        if (credentialRefreshAttempts > 0 &&
                            PlayerCredentialRefreshPolicy.hasRecovered(snapshot.positionMs, credentialRefreshBaselinePositionMs)
                        ) {
                            credentialRefreshAttempts = 0
                            credentialRefreshBaselinePositionMs = 0L
                        }
                        // B296: a torrent restart that plays on for a few seconds re-arms its one retry.
                        torrentRecovery = TorrentErrorRecoveryPolicy.onProgress(torrentRecovery, snapshot.positionMs)
                        if (!playbackStartRecorded.value && LivePlaybackStartupPolicy.hasStarted(snapshot)) {
                            playbackStartRecorded.value = true
                            TelemetryAccess.current().recordPlayback(
                                PlaybackSignal.Ttff(
                                    kind = if (isLiveStream) PlaybackKind.LIVE else PlaybackKind.VOD,
                                    engine = PlaybackEngine.fromLabel(playerController?.getStreamInfo()?.playerEngine),
                                    ms = ttffMark.elapsedNow().inWholeMilliseconds,
                                ),
                            )
                            Breadcrumbs.playbackStarted(
                                kind = if (isLiveStream) "live" else "vod",
                                engine = playerController?.getStreamInfo()?.playerEngine?.lowercase() ?: "unknown",
                                surface = LIVE_FREEZE_SURFACE_PLAYER,
                                container = LivePlaybackFreezeReporter.streamContainerOf(playerSurfaceSourceUrl),
                                nowMs = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs(),
                            )
                        }
                        if (isLiveStream) {
                            decodeHealthReporter.onLiveSnapshot(
                                snapshot = snapshot,
                                streamInfo = { playerController?.getStreamInfo() },
                                streamUrl = playerSurfaceSourceUrl,
                                contentId = activeVideoId,
                                surface = LIVE_FREEZE_SURFACE_PLAYER,
                            )
                            freezeReporter.onLiveSnapshot(
                                snapshot = snapshot,
                                engine = { playerController?.getStreamInfo()?.playerEngine },
                                streamUrl = playerSurfaceSourceUrl,
                                contentId = activeVideoId,
                                surface = LIVE_FREEZE_SURFACE_PLAYER,
                                reconnector = freezeReconnector,
                                reconnect = { playerController?.retry() },
                                streamShape = { decodeHealthShape(playerController?.getStreamInfo(), playerSurfaceSourceUrl) },
                                // Video-only freeze: the stream is still delivering audio, so reset
                                // the decoder before spending a live link on a re-resolve.
                                resetVideo = { playerController?.resetVideoPipeline() == true },
                                // Ladder exhausted: terminal error with Retry, never a black screen.
                                onGaveUp = {
                                    liveReconnectFailed = true
                                    errorMessage = liveReconnectFailedMessage
                                },
                            )
                            val stall = freezeReconnector.stall.value
                            liveStalled = stall == com.nuvio.app.core.analytics.LiveStallIndicator.STALLED
                            // UX396: never "Reconnecting…" over a picture that is moving.
                            liveReconnectStatus = freezeReconnector.status.value
                                .takeIf { stall != com.nuvio.app.core.analytics.LiveStallIndicator.PLAYING }
                        }
                        // A live channel has no end: ENDED means the upstream closed, and the
                        // reconnect above is what answers it. Pausing here would fight that, and
                        // would leave the picture frozen if the reconnect ladder is still running.
                        if (snapshot.isPlaying && !snapshot.isLoading) UsenetPlayback.onFirstFrame(activeSourceUrl)
                        if (snapshot.isEnded && !isLiveStream) {
                            shouldPlay = false
                            controlsVisible = !playerControlsLocked
                        }
                    },
                    onError = { message ->
                        if (!active.value || playbackKey != activePlaybackKey) return@PlatformPlayerSurface
                        // Only the reason code is kept (the text can carry a host): it words the reconnect line.
                        if (isLiveStream && message != null) {
                            freezeReconnector.noteFailure(message)
                            liveReconnectStatus = freezeReconnector.status.value
                        }
                        val failureCategory = PlaybackFailureCategoryPolicy.categorize(message)
                        // An IPTV format failure: the other engine first, the link refresh would end the chain (12-13).
                        // iOS has one engine (it ignores the choice): never announce a switch there.
                        if (message != null && !isIos &&
                            PlaybackErrorRecoveryOrderPolicy.engineBeforeLinkRefresh(failureCategory, isIptvPlayback()) &&
                            maybeFailoverPlaybackEngine(resolvedAutoEngine, singleUseLink, trigger = FallbackTrigger.fromFailureCategory(failureCategory))
                        ) {
                            return@PlatformPlayerSurface
                        }
                        if (message != null && tryRefreshExpiredLinkAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        if (message != null && tryNextUsenetReleaseAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        if (message != null && tryFallbackToNextSourceAfterError(message)) {
                            return@PlatformPlayerSurface
                        }
                        // Engine failover is decided here, driven by its own player setting;
                        // the engine's own decoder/MIME retries have already been tried.
                        if (message != null && maybeFailoverPlaybackEngine(
                                resolvedAutoEngine,
                                singleUseLink,
                                trigger = FallbackTrigger.fromFailureCategory(PlaybackFailureCategoryPolicy.categorize(message)),
                            )
                        ) {
                            return@PlatformPlayerSurface
                        }
                        errorMessage = message
                        if (message != null) {
                            scrubbingPositionMs = null
                            controlsVisible = !playerControlsLocked
                            removeFailedStreamFromCache()
                        }
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = playerSettingsUiState.pauseOverlayEnabled && pausedOverlayVisible && !controlsVisible && !playerControlsLocked && fold == null,
            enter = fadeIn(animationSpec = tween(durationMillis = 220)),
            exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        ) {
            PauseMetadataOverlay(
                title = title,
                logo = logo,
                isEpisode = isEpisode,
                seasonNumber = activeSeasonNumber,
                episodeNumber = activeEpisodeNumber,
                episodeTitle = activeEpisodeTitle,
                pauseDescription = activePauseDescription ?: activeStreamSubtitle,
                providerName = activeProviderName,
                metrics = metrics,
                horizontalSafePadding = horizontalSafePadding,
                modifier = Modifier.fillMaxSize(),
            )
        }

        RenderPlayerControls(
            displayedPositionMs = displayedPositionMs,
            isEpisode = isEpisode,
            folded = fold != null,
            modifier = panelModifier,
        )
        Box(modifier = videoModifier) {
            RenderPlaybackOverlays(
                runtime = runtime,
                displayedPositionMs = displayedPositionMs,
                currentGestureFeedback = currentGestureFeedback,
                p2pInitialLoadingMessage = p2pInitialLoadingMessage,
                p2pInitialLoadingProgress = p2pInitialLoadingProgress,
                showP2pRebufferStats = showP2pRebufferStats,
                p2pRebufferMessage = p2pRebufferMessage,
                p2pRebufferProgress = p2pRebufferProgress,
                folded = fold != null,
            )
            // The live reconnect ladder is running: which attempt, and why. The error modal owns the give-up.
            val reconnecting = liveReconnectStatus
            if (reconnecting != null && errorMessage == null && !isInPip) {
                LiveReconnectStatusLine(
                    status = reconnecting,
                    modifier = Modifier.align(androidx.compose.ui.Alignment.Center),
                )
            } else if (liveStalled && errorMessage == null && !isInPip) {
                // The picture stopped and the ladder has not started yet: say so within seconds, not after 6 (B315).
                com.nuvio.app.core.ui.NuvioLoadingIndicator(
                    modifier = Modifier.align(androidx.compose.ui.Alignment.Center),
                )
            }
        }
    }
    Box(modifier = panelModifier) {
        RenderParty(
            runtime = runtime,
            panelWidth = partyPanelWidth,
            modal = !dockPartyPanel,
            panelVisible = showPartyPanel && !isInPip,
        )
        RenderPlayerModals(displayedPositionMs = displayedPositionMs)
    }
}

@Composable
private fun p2pConnectingPhaseLabel(phase: String): String = when (phase) {
    "add_magnet" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_fetching_metadata,
    )
    "prepare_stream", "attach_route" -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_preparing_stream,
    )
    else -> org.jetbrains.compose.resources.stringResource(
        nuvio.composeapp.generated.resources.Res.string.player_torrent_starting_engine,
    )
}

private val PlayerScreenRuntime.activeAddonLogo: String?
    get() = addonsUiState.addons.firstNotNullOfOrNull { addon ->
        addon.manifest?.takeIf { addon.streamAddonInstanceId(it.id) == activeProviderAddonId }?.logoUrl
    }

private fun PlayerScreenRuntime.currentInitialPositionRequestKey(): String? {
    val positionMs = activeInitialPositionMs.takeIf { it > 0L }
    val start = positionMs?.toString()
        ?: activeInitialProgressFraction?.takeIf { it > 0f }?.let { "f$it" }
        ?: return null
    return "$activePlaybackIdentity:${activeVideoId.orEmpty()}:$start"
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerControls(
    displayedPositionMs: Long,
    isEpisode: Boolean,
    folded: Boolean,
    modifier: Modifier,
) {
    val isInPip = rememberIsInPictureInPicture()
    val partyState by PartyRepository.state.collectAsStateWithLifecycle()
    val partyActive = partyState.party != null
    val playerBadges = rememberPlayerBadges()
    LaunchedEffect(folded) {
        if (folded) {
            controlsVisible = true
            showParentalGuide = false
        }
    }
    AnimatedVisibility(
        visible = PlayerChromeVisibilityPolicy.shellVisible(
            controlsVisible = controlsVisible || folded,
            showParentalGuide = showParentalGuide,
            controlsLocked = playerControlsLocked,
            inPictureInPicture = isInPip,
        ) && !(folded && isPanelOpen),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        PlayerControlsShell(
            title = title,
            streamTitle = activeStreamTitle,
            providerName = activeProviderName,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
            playbackSnapshot = playbackSnapshot,
            displayedPositionMs = displayedPositionMs,
            metrics = metrics,
            resizeMode = resizeMode,
            isLocked = playerControlsLocked,
            isLive = com.nuvio.app.features.streams.normalizeStreamType(activeStreamType) == "live" ||
                contentType.equals("live", ignoreCase = true),
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            showRemainingTime = showRemainingTime,
            onRuntimeClick = { showRemainingTime = !showRemainingTime },
            releaseInfo = metaUiState.meta?.takeIf { it.id == parentMetaId }?.releaseInfo,
            badges = playerBadges,
            hideDetails = activeSkipInterval != null,
            onInteraction = { controlsActivityTick += 1 },
            showPlaybackControls = controlsVisible,
            onLockToggle = {
                if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
            },
            onBack = {
                flushWatchProgress()
                args.onBack()
            },
            onPartyClick = if (PartyRepository.available.collectAsStateWithLifecycle().value) {
                { openPartyPanel() }
            } else {
                null
            },
            partyActive = partyActive,
            onTogglePlayback = { togglePlayback() },
            onSeekBack = { seekBy(-10_000L) },
            onSeekForward = { seekBy(10_000L) },
            onResizeModeClick = { cycleResizeMode() },
            onVideoZoomClick = { openVideoZoomPanel() },
            // F58: no speed at the live edge (this player has no live time-shift, and catch-up plays in Live TV).
            onSpeedClick = if (liveSpeedAllowed()) ({ cyclePlaybackSpeed() }) else null,
            onSubtitleClick = {
                refreshTracks()
                showSubtitleModal = true
            },
            onAudioClick = {
                refreshTracks()
                showAudioModal = true
            },
            onVideoSettingsClick = if (isIos) {
                {
                    showVideoSettingsModal = true
                    controlsVisible = true
                }
            } else {
                null
            },
            onSourcesClick = if (activeVideoId != null) { { openSourcesPanel() } } else null,
            onEpisodesClick = if (isSeries) { { openEpisodesPanel() } } else null,
            // One Next action for both layouts: the fork's manual flow (card shown, no countdown),
            // gated like upstream so it can't race an auto-advance that is already resolving.
            onNextEpisodeClick = if (
                isSeries && nextEpisodeInfo?.hasAired == true &&
                !nextEpisodeAutoPlaySearching && nextEpisodeAutoPlayCountdown == null
            ) {
                {
                    if (!partyBlocksControl()) {
                        cancelNextEpisodeAutoPlay()
                        nextEpisodeFlowIsManual = true
                        nextEpisodeCardDismissed = false
                        showNextEpisodeCard = true
                        playNextEpisode()
                    }
                }
            } else {
                null
            },
            chapters = chapters,
            onChaptersClick = if (chapters.isNotEmpty()) { { openChaptersPanel() } } else null,
            onOpenInExternalPlayer = args.onOpenInExternalPlayer
                // An IPTV link this player already opened is spent: never hand it off (sync 21 review).
                ?.takeIf {
                    ExternalPlayerAvailability.canHandOffPlaying(
                        providerAddonId = activeProviderAddonId,
                        ownSourceContent = com.nuvio.app.core.contracts.OwnSourcePolicy.isOwnContentId(activeVideoId),
                        ownSourceProvider = com.nuvio.app.core.contracts.OwnSourcePolicy.isOwnProviderId(activeProviderAddonId),
                    )
                }
                // External players cannot be handed ClearKey keys.
                ?.takeUnless { activeStream?.behaviorHints?.clearKeys != null }
                ?.let { openExternal ->
                {
                    val loadedSubtitles = addonSubtitles
                        .takeIf { it.isNotEmpty() }
                        ?.map { sub ->
                            SubtitleInput(
                                url = sub.url,
                                name = buildString {
                                    if (!sub.addonName.isNullOrBlank()) append("[${sub.addonName}] ")
                                    append(sub.display)
                                },
                                lang = sub.language,
                            )
                        }
                    PlayerStreamsRepository.pauseSearchForPlayback()
                    openExternal(
                        ExternalPlayerPlaybackRequest(
                            sourceUrl = activeSourceUrl,
                            title = title,
                            streamTitle = activeStreamTitle,
                            sourceHeaders = activeSourceHeaders,
                            resumePositionMs = playbackSnapshot.positionMs,
                            durationMs = playbackSnapshot.durationMs.takeIf { it > 0L },
                            playbackSession = playbackSession,
                            subtitles = loadedSubtitles,
                            season = activeSeasonNumber,
                            episode = activeEpisodeNumber,
                            episodeTitle = activeEpisodeTitle,
                            contentEndSeconds = contentEndIntervals.creditsStartSeconds(),
                        ),
                    )
                }
            },
            onSubmitIntroClick = if (
                isSeries &&
                playerSettingsUiState.introSubmitEnabled &&
                playerSettingsUiState.introDbApiKey.isNotBlank()
            ) {
                { showSubmitIntroModal = true }
            } else {
                null
            },
            onSwitchEngineClick = if (playerController?.playbackEngine != null) {
                { showSwitchEngineConfirm = true }
            } else {
                null
            },
            onStreamInfoClick = { openStreamInfo() },
            parentalWarnings = parentalWarnings,
            showParentalGuide = showParentalGuide,
            onParentalGuideAnimationComplete = { showParentalGuide = false },
            onScrubChange = { positionMs ->
                isScrubbingTimeline = true
                scrubbingPositionMs = positionMs
            },
            onScrubFinished = { positionMs ->
                val targetMs = if (isPartyControlLocked) ownSeekTarget(positionMs) else positionMs
                if (targetMs == null) {
                    isScrubbingTimeline = false
                    scrubbingPositionMs = null
                } else {
                    finishTimelineScrub(targetMs)
                    playerController?.seekTo(targetMs)
                    scheduleProgressSyncAfterSeek()
                    publishPartyPlayback(positionMs = targetMs)
                }
            },
            horizontalSafePadding = horizontalSafePadding,
            modifier = modifier,
            foldLayout = folded,
            gestureController = gestureController,
            onWake = {
                controlsVisible = true
                controlsActivityTick += 1
            },
        )
    }
    AnimatedVisibility(
        visible = folded && playerControlsLocked && !isInPip,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        FoldLockedControls(
            onUnlock = { unlockPlayerControls() },
            modifier = modifier,
        )
    }
}

@Composable
private fun BoxScope.RenderPlaybackOverlays(
    runtime: PlayerScreenRuntime,
    displayedPositionMs: Long,
    currentGestureFeedback: GestureFeedbackState?,
    p2pInitialLoadingMessage: String?,
    p2pInitialLoadingProgress: Float?,
    showP2pRebufferStats: Boolean,
    p2pRebufferMessage: String?,
    p2pRebufferProgress: Float?,
    folded: Boolean,
) {
    runtime.run {
        val resumeUi = resumeLoadingUi()
        // 12-19: an expired-link error (a page or error document, not media) says "Retry", so it offers Retry.
        val notMediaPageMessage = stringResource(Res.string.player_error_source_not_media)
        val notMediaErrorMessage = stringResource(Res.string.player_error_source_error_message)
        val vodErrorRetryable = !torrentErrorFailed && !vodStartFailed && !liveReconnectFailed &&
            VodErrorRetryPolicy.offersRetry(
                message = errorMessage,
                isLive = activeStreamType.equals("live", ignoreCase = true),
                isTorrent = activeTorrentInfoHash != null,
                retryableMessages = setOf(notMediaPageMessage, notMediaErrorMessage),
            )
        PlayerPlaybackOverlays(
            playerControlsLocked = playerControlsLocked,
            useLegacyLayout = playerSettingsUiState.useLegacyPlayerLayout,
            lockedOverlayVisible = lockedOverlayVisible && !folded,
            showRemainingTime = showRemainingTime,
            playbackSnapshot = playbackSnapshot,
        displayedPositionMs = displayedPositionMs,
        metrics = metrics,
        horizontalSafePadding = horizontalSafePadding,
        onUnlock = { unlockPlayerControls() },
        showOpeningOverlay = playerSettingsUiState.showLoadingOverlay && !initialLoadCompleted && errorMessage == null,
        backdropArtwork = background ?: poster,
        logo = logo,
        title = title,
        onBackWithProgress = {
            flushWatchProgress()
            args.onBack()
        },
        openingLoadingMessage = resumeUi.message ?: if (playerSettingsUiState.showPlayerLoadingStatus) {
            p2pInitialLoadingMessage ?: playerLoadingStatusMessage(
                showStatus = true,
                controllerReady = playerController != null,
                snapshot = playbackSnapshot,
            )
        } else null,
        startOverLabel = resumeUi.startOverLabel,
        onStartOver = resumeUi.onStartOver,
        p2pInitialLoadingProgress = p2pInitialLoadingProgress,
        showP2pRebufferStats = showP2pRebufferStats,
        p2pRebufferMessage = p2pRebufferMessage,
        p2pRebufferProgress = p2pRebufferProgress,
        currentGestureFeedback = currentGestureFeedback,
        renderedGestureFeedback = renderedGestureFeedback,
        initialLoadCompleted = initialLoadCompleted,
        pausedOverlayVisible = pausedOverlayVisible,
        activeSkipInterval = activeSkipInterval,
        skipsToPostCredits = activeSkipInterval?.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)?.skipsToPostCredits == true,
        skipIntervalDismissed = skipIntervalDismissed,
        controlsVisible = controlsVisible,
        onSkipInterval = { interval ->
            interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs)?.let { action ->
                val durationMs = playbackSnapshot.durationMs
                val requestedMs = if (durationMs > 0L) action.targetMs.coerceAtMost(durationMs - 1) else action.targetMs
                val seekMs = if (isPartyControlLocked) ownSeekTarget(requestedMs) else requestedMs
                if (seekMs != null) {
                    playerController?.seekTo(seekMs)
                    scheduleProgressSyncAfterSeek()
                    publishPartyPlayback(positionMs = seekMs)
                    skipIntervalDismissed = true
                }
            }
        },
        onDismissSkipInterval = { skipIntervalDismissed = true },
        sliderEdgePadding = sliderEdgePadding,
        overlayBottomPadding = overlayBottomPadding,
        isSeries = isSeries,
        nextEpisodeInfo = nextEpisodeInfo,
        showNextEpisodeCard = showNextEpisodeCard,
        nextEpisodeAutoPlaySearching = nextEpisodeAutoPlaySearching,
        nextEpisodeAutoPlaySourceName = nextEpisodeAutoPlaySourceName,
        nextEpisodeAutoPlayCountdown = nextEpisodeAutoPlayCountdown,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        onPlayNextEpisode = {
            if (!partyBlocksControl()) {
            // Fork: a user tap supersedes a running auto-advance countdown and takes the manual path.
            cancelNextEpisodeAutoPlay()
            nextEpisodeFlowIsManual = true
            playNextEpisode()
            }
        },
        onDismissNextEpisode = {
            cancelNextEpisodeAutoPlay()
            nextEpisodeCardDismissed = true
            showNextEpisodeCard = false
            nextEpisodeFlowIsManual = false
        },
        stillWatchingCountdown = stillWatchingCountdown,
        onContinueStillWatching = { if (!partyBlocksControl()) onStillWatchingContinue() },
        onExitStillWatching = { exitFromStillWatching() },
        errorMessage = errorMessage,
            onDismissError = {
                flushWatchProgress()
                args.onBack()
            },
            episodeAlertPrompt = if (isSeries) {
                com.nuvio.app.features.notifications.EpisodeAlertPromptInput(
                    contentType = parentMetaType,
                    contentId = parentMetaId,
                    showTitle = title,
                    nextEpisodeAired = nextEpisodeInfo?.hasAired,
                    atEnd = isAtEpisodeEndForAlertPrompt(),
                )
            } else {
                null
            },
            onRetryError = if (torrentErrorFailed) {
                {
                    // The viewer's Retry gets a fresh automatic-restart budget (B296).
                    torrentRecovery = TorrentErrorRecoveryPolicy.onUserRetry()
                    torrentErrorFailed = false
                    restartTorrentStreamAt(torrentRetryResume ?: sourceSwapStart())
                }
            } else if (vodStartFailed) {
                {
                    vodStartFailed = false
                    errorMessage = null
                    shouldPlay = true
                    vodStartRetryGeneration++
                    // No engine yet (the open never produced a controller): remount the surface so Retry reopens it.
                    (playerController?.retry() ?: run { startOverGeneration += 1 })
                }
            } else if (vodErrorRetryable) {
                {
                    errorMessage = null
                    shouldPlay = true
                    vodStartRetryGeneration++
                    (playerController?.retry() ?: run { startOverGeneration += 1 })
                }
            } else if (liveReconnectFailed) {
                {
                    liveReconnectFailed = false
                    errorMessage = null
                    // The viewer's Retry gets fresh, still bounded, budgets: the freeze ladder and the
                    // re-mint cap. Without this a Retry after the cap could only replay the dead link
                    // and land on an error with no Retry at all.
                    credentialRefreshAttempts = 0
                    credentialRefreshBaselinePositionMs = 0L
                    liveUserRetryGeneration++
                    // No engine yet (the open never produced a controller): remount the surface so Retry reopens it.
                    (playerController?.retry() ?: run { startOverGeneration += 1 })
                }
            } else null,
        )
    }
}

@Composable
private fun PlayerScreenRuntime.RenderPlayerModals(displayedPositionMs: Long) {
    PlayerChaptersPanel(
        visible = showChaptersPanel && chapters.isNotEmpty(),
        chapters = chapters,
        positionMs = displayedPositionMs,
        durationMs = playbackSnapshot.durationMs,
        onChapterSelected = { selectChapter(it) },
        onDismiss = {
            showChaptersPanel = false
            controlsVisible = true
        },
    )
    PlayerScreenModalHosts(
        pendingP2pSwitch = pendingP2pSwitch,
        onPendingP2pSwitchChanged = { pendingP2pSwitch = it },
        onP2pEpisodeStreamSelected = { stream, episode, isAutoPlay ->
            switchToP2pEpisodeStream(stream, episode, isAutoPlay)
        },
        onP2pSourceStreamSelected = { stream -> switchToP2pSourceStream(stream) },
        onNextEpisodeAutoPlaySearchingChanged = { nextEpisodeAutoPlaySearching = it },
        onNextEpisodeAutoPlayCountdownChanged = { nextEpisodeAutoPlayCountdown = it },
        onNextEpisodeAutoPlaySourceNameChanged = { nextEpisodeAutoPlaySourceName = it },
        showAudioModal = showAudioModal,
        audioTracks = serverAudioTracks.ifEmpty { audioTracks },
        selectedAudioIndex = serverAudioTracks.firstOrNull { it.isSelected }?.index ?: selectedAudioIndex,
        onAudioTrackSelected = { index ->
            if (serverAudioTracks.isNotEmpty()) {
                selectServerAudioTrack(index)
            } else {
                selectedAudioIndex = index
                persistAudioPreference(audioTracks.firstOrNull { it.index == index })
                playerController?.selectAudioTrack(index)
            }
            scope.launch {
                kotlinx.coroutines.delay(200)
                showAudioModal = false
            }
        },
        onAudioModalDismissed = { showAudioModal = false },
        showAudioDelay = playerController?.supportsAudioDelay == true,
        supportsAssStyleCustomization = playerController?.supportsAssStyleCustomization == true,
        audioDelayMs = audioDelayMs,
        onAudioDelayChanged = { delayMs -> setAudioDelay(delayMs) },
        showAudioAmplification = playerController?.supportsAudioAmplification == true,
        audioAmplificationDb = audioAmplificationDb,
        keepAudioAmplification = playerSettingsUiState.persistAudioAmplification,
        onAudioAmplificationChanged = { db -> setAudioAmplification(db) },
        onKeepAudioAmplificationChanged = { keep -> setKeepAudioAmplification(keep) },
        showCenterMix = centerMixAvailable,
        centerMixLevelDb = centerMixLevelDb,
        onCenterMixLevelChanged = { db -> setCenterMixLevel(db) },
        showNightMode = playerController?.supportsNightMode == true,
        nightMode = playerSettingsUiState.nightMode,
        onNightModeChanged = { mode -> setNightMode(mode) },
        showSubtitleModal = showSubtitleModal,
        subtitleTracks = serverSubtitleTracks.ifEmpty { subtitleTracks },
        selectedSubtitleIndex = if (serverSubtitleTracks.isEmpty()) {
            selectedSubtitleIndex
        } else {
            serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
        },
        addonSubtitles = visibleAddonSubtitles,
        selectedAddonSubtitleId = selectedAddonSubtitleId,
        isLoadingAddonSubtitles = isLoadingAddonSubtitles,
        subtitleStyle = activeSubtitleStyle,
        subtitleDelayMs = subtitleDelayMs,
        selectedAddonSubtitle = selectedAddonSubtitle,
        subtitleAutoSyncState = subtitleAutoSyncState,
        onBuiltInSubtitleTrackSelected = { index ->
            if (serverSubtitleTracks.isNotEmpty() && index >= 0) {
                selectServerSubtitleTrack(index)
            } else {
                val wasCustom = useCustomSubtitles
                isUserExplicitSubtitleSelection = true
                preferredSubtitleSelectionApplied = true
                selectedSubtitleIndex = index
                selectedAddonSubtitleId = null
                useCustomSubtitles = false
                persistInternalSubtitlePreference(subtitleTracks.firstOrNull { it.index == index })
                if (wasCustom) {
                    playerController?.clearExternalSubtitleAndSelect(index)
                } else {
                    playerController?.selectSubtitleTrack(index)
                }
                if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
            }
        },
        onAddonSubtitleSelected = { addon ->
            isUserExplicitSubtitleSelection = true
            selectedAddonSubtitleId = addon.selectionKey
            selectedSubtitleIndex = -1
            useCustomSubtitles = true
            preferredSubtitleSelectionApplied = true
            persistAddonSubtitlePreference(addon)
            attachSelectedAddonSubtitleWithAutoSync(addon.url) // AutoSync hook
            if (hasBurnedInServerSubtitle) clearServerSubtitleTrack()
        },
        onSubtitleStyleChanged = { style ->
            if (isAssSubtitleStyleActive) {
                PlayerSettingsRepository.setAssSubtitleStyle(style)
            } else {
                PlayerSettingsRepository.setSubtitleStyle(style)
            }
        },
        onSubtitleDelayChanged = { delayMs -> setSubtitleDelay(delayMs) },
        onSubtitleDelayReset = { setSubtitleDelay(0) },
        onAutoSyncCapture = { captureSubtitleAutoSyncTime() },
        onAutoSyncCueSelected = { cue -> applySubtitleAutoSyncCue(cue) },
        onAutoSyncReload = { loadSubtitleAutoSyncCues(force = true) },
        onSubtitleModalDismissed = { showSubtitleModal = false },
        showVideoSettingsModal = showVideoSettingsModal,
        playerSettings = playerSettingsUiState,
        onVideoSettingsChanged = {
            playerController?.configureIosVideoOutput(PlayerSettingsRepository.uiState.value)
        },
        onVideoSettingsModalDismissed = { showVideoSettingsModal = false },
        showSourcesPanel = showSourcesPanel,
        sourceStreamsState = sourceStreamsState,
        contentTitle = title,
        activeEpisodeTitle = activeEpisodeTitle,
        currentStream = PlayerCurrentStream(
            url = activeSourceUrl,
            name = activeStreamTitle,
            description = activeStreamSubtitle,
            addonId = activeProviderAddonId,
            infoHash = activeStream?.p2pInfoHash ?: activeTorrentInfoHash,
            fileIdx = activeStream?.p2pFileIdx ?: activeTorrentFileIdx,
            filename = activeSourceFilename,
        ),
        onSourceFilterSelected = PlayerStreamsRepository::selectSourceFilter,
        onIptvFirstChange = PlayerStreamsRepository::setIptvFirst,
        onSourceStreamSelected = { stream -> switchToSource(stream) },
        onReloadSources = {
            val vid = activeVideoId
            if (vid != null) {
                PlayerStreamsRepository.loadSources(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = vid,
                    season = activeSeasonNumber,
                    episode = activeEpisodeNumber,
                    forceRefresh = true,
                )
            }
        },
        onSourcesPanelDismissed = {
            showSourcesPanel = false
            PlayerStreamsRepository.stopSourcesLoading()
            controlsVisible = true
        },
        isSeries = isSeries,
        showEpisodesPanel = showEpisodesPanel,
        allEpisodes = playerMetaVideos,
        parentMetaType = parentMetaType,
        parentMetaId = parentMetaId,
        activeSeasonNumber = activeSeasonNumber,
        activeEpisodeNumber = activeEpisodeNumber,
        watchProgressByVideoId = watchProgressUiState.byVideoIdForContent(parentMetaId),
        watchedKeys = watchedUiState.watchedKeys,
        blurUnwatchedEpisodes = metaScreenSettingsUiState.blurUnwatchedEpisodes,
        episodeStreamsPanelState = episodeStreamsPanelState,
        episodeStreamsRepoState = episodeStreamsRepoState,
        onEpisodeSelectedForDownload = { episode ->
            selectDownloadedEpisodeForPlayback(
                parentMetaId = parentMetaId,
                episode = episode,
                onDownloadedEpisodeSelected = { item, video -> switchToDownloadedEpisode(item, video) },
            )
        },
        onEpisodeStreamsRequested = { episode ->
            PlayerStreamsRepository.loadEpisodeStreams(
                type = contentType ?: parentMetaType,
                parentMetaId = parentMetaId,
                videoId = episode.id,
                season = episode.season,
                episode = episode.episode,
            )
            episodeStreamsPanelState = EpisodeStreamsPanelState(showStreams = true, selectedEpisode = episode)
        },
        onEpisodeStreamFilterSelected = PlayerStreamsRepository::selectEpisodeStreamsFilter,
        onEpisodeStreamSelected = { stream, episode -> switchToEpisodeStream(stream, episode) },
        onBackToEpisodes = {
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
        },
        onReloadEpisodeStreams = {
            val episode = episodeStreamsPanelState.selectedEpisode
            if (episode != null) {
                PlayerStreamsRepository.loadEpisodeStreams(
                    type = contentType ?: parentMetaType,
                    parentMetaId = parentMetaId,
                    videoId = episode.id,
                    season = episode.season,
                    episode = episode.episode,
                    forceRefresh = true,
                )
            }
        },
        onEpisodesPanelDismissed = {
            showEpisodesPanel = false
            episodeStreamsPanelState = EpisodeStreamsPanelState()
            PlayerStreamsRepository.clearEpisodeStreams()
            controlsVisible = true
        },
        showSubmitIntroModal = showSubmitIntroModal,
        activeVideoId = activeVideoId,
        metaUiState = metaUiState,
        displayedPositionMs = displayedPositionMs,
        submitIntroSegmentType = submitIntroSegmentType,
        onSubmitIntroSegmentTypeChanged = { submitIntroSegmentType = it },
        submitIntroStartTimeStr = submitIntroStartTimeStr,
        onSubmitIntroStartTimeChanged = { submitIntroStartTimeStr = it },
        submitIntroEndTimeStr = submitIntroEndTimeStr,
        onSubmitIntroEndTimeChanged = { submitIntroEndTimeStr = it },
        onSubmitIntroDismissed = { showSubmitIntroModal = false },
        onSubmitIntroSuccess = {
            submitIntroStartTimeStr = "00:00"
            submitIntroEndTimeStr = "00:00"
            submitIntroSegmentType = "intro"
            showSubmitIntroModal = false
        },
    )
    StreamInfoOverlay(
        visible = showStreamInfo,
        addonName = activeProviderName,
        addonLogo = activeAddonLogo,
        streamName = activeStreamTitle,
        streamDescription = activeStreamSubtitle,
        playbackEngine = playerController?.playbackEngine,
        serverPlayback = serverPlaybackSummary(),
        mediaInfo = streamMediaInfo,
        audioTrack = audioTracks.firstOrNull { it.index == selectedAudioIndex },
        subtitleTrack = subtitleTracks.firstOrNull { it.index == selectedSubtitleIndex }.takeIf { !useCustomSubtitles },
        addonSubtitle = selectedAddonSubtitle.takeIf { useCustomSubtitles },
        onDismiss = { showStreamInfo = false },
    )
    VideoZoomPanel(
        visible = showVideoZoomPanel,
        zoom = videoZoom,
        onZoomChanged = { zoom -> setVideoZoom(zoom) },
        onDismiss = { showVideoZoomPanel = false },
        memoryScope = PlayerPreferencePolicy.pictureMemoryScope(
            isLive = com.nuvio.app.features.streams.normalizeStreamType(activeStreamType) == "live" ||
                contentType.equals("live", ignoreCase = true),
        ),
    )
    val switchEngineTarget = playerController?.playbackEngine?.switchTarget
    if (switchEngineTarget != null) {
        NuvioStatusModal(
            isVisible = showSwitchEngineConfirm,
            title = stringResource(Res.string.player_engine_switch_title, switchEngineTarget.label),
            message = stringResource(Res.string.player_engine_switch_message),
            confirmText = stringResource(Res.string.action_switch),
            dismissText = stringResource(Res.string.action_cancel),
            onConfirm = {
                showSwitchEngineConfirm = false
                switchPlaybackEngine()
            },
            onDismiss = { showSwitchEngineConfirm = false },
        )
    }
}

/** `torrent_start`: closed fields only (outcome, duration, peer counts, whether any bytes came), never a host or hash. */
private fun reportTorrentStart(outcome: String, durationMs: Long, sample: TorrentStartWatch.Sample) {
    runCatching {
        TelemetryAccess.current().emit(
            TorrentStartWatch.EVENT,
            TorrentStartWatch.reportProperties(outcome, durationMs, sample),
        )
    }
}

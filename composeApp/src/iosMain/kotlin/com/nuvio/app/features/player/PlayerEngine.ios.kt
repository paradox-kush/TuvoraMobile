package com.nuvio.app.features.player

import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import com.nuvio.app.core.diag.LogRedaction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitViewController
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import com.nuvio.app.features.streams.normalizeStreamType
import com.nuvio.app.features.autosync.AutoSyncMpvCoordinator
import com.nuvio.app.features.autosync.AutoSyncMpvEngineController
import com.nuvio.app.features.audiosync.createIosAudioSyncFallback
import com.nuvio.app.features.autosync.IosAutoSyncMpvPlatform
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_play
import nuvio.composeapp.generated.resources.player_error_mpv_unavailable
import org.jetbrains.compose.resources.getString
import nuvio.composeapp.generated.resources.servers_playback_failed
import org.jetbrains.compose.resources.stringResource

private const val TAG = "NuvioiOSPlayer"

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    // B259: never sent here. iOS plays through libmpv/FFmpeg, which re-sends custom headers on every redirect hop to
    // any host, so origin-bound credentials (a Stalker portal's Cookie / Bearer) would leak; [sourceHeaders] only.
    @Suppress("UNUSED_PARAMETER") originBoundHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    isCatchUpPlayback: Boolean,
    singleUseLink: Boolean,
    autoSyncMayProbeSource: Boolean,
    // Accepted for signature parity; iOS renders through the Swift MPVPlayerBridge, which has no
    // Android SurfaceTexture stage and therefore none of the per-frame fence leak this drives.
    @Suppress("UNUSED_PARAMETER") playbackSurface: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    // Accepted for signature parity; the iOS engine has no local-window start yet.
    @Suppress("UNUSED_PARAMETER") startAtLiveWindowStart: Boolean,
    resizeMode: PlayerResizeMode,
    videoZoom: VideoZoom,
    playbackEngine: AndroidPlaybackEngine?,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    // A source on a pinned (self-signed) media server reaches the engine through a verified loopback relay.
    val relayFailedMessage = stringResource(Res.string.servers_playback_failed)
    val pinned = com.nuvio.app.features.servers.rememberPinnedPlayback(sourceUrl) { onError(relayFailedMessage) } ?: return
    // External subtitle files of the same pinned server reach the engine through the same relay.
    val engineSubtitles = remember(externalSubtitles, pinned) { pinned.rewriteSubtitles(externalSubtitles) }
    val engineOnControllerReady = remember(onControllerReady, pinned) {
        if (!pinned.isRelayed) onControllerReady else { controller: PlayerEngineController ->
            onControllerReady(RelayedSubtitleController(controller, pinned::rewrite))
        }
    }
    PlatformPlayerSurfaceInner(
        sourceUrl = pinned.url,
        sourceAudioUrl = sourceAudioUrl,
        sourceHeaders = sourceHeaders,
        sourceResponseHeaders = sourceResponseHeaders,
        clearKeys = clearKeys,
        externalSubtitles = engineSubtitles,
        streamType = streamType,
        isCatchUpPlayback = isCatchUpPlayback,
        singleUseLink = singleUseLink,
        autoSyncMayProbeSource = autoSyncMayProbeSource,
        playbackSurface = playbackSurface,
        useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
        modifier = modifier,
        playWhenReady = playWhenReady,
        initialPositionMs = initialPositionMs,
        initialProgressFraction = initialProgressFraction,
        initialPositionRequestKey = initialPositionRequestKey,
        resizeMode = resizeMode,
        videoZoom = videoZoom,
        playbackEngine = playbackEngine,
        useNativeController = useNativeController,
        onInitialPositionHandled = onInitialPositionHandled,
        onControllerReady = engineOnControllerReady,
        onSnapshot = onSnapshot,
        onError = onError,
    )
}

@OptIn(ExperimentalForeignApi::class)
@Composable
private fun PlatformPlayerSurfaceInner(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    isCatchUpPlayback: Boolean,
    singleUseLink: Boolean,
    autoSyncMayProbeSource: Boolean,
    // Accepted for signature parity; iOS renders through the Swift MPVPlayerBridge, which has no
    // Android SurfaceTexture stage and therefore none of the per-frame fence leak this drives.
    @Suppress("UNUSED_PARAMETER") playbackSurface: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    resizeMode: PlayerResizeMode,
    videoZoom: VideoZoom,
    playbackEngine: AndroidPlaybackEngine?,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    sanitizePlaybackResponseHeaders(sourceResponseHeaders)
    val latestOnControllerReady = rememberUpdatedState(onControllerReady)
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val density = LocalDensity.current
    PlayerSettingsRepository.ensureLoaded()
    val playerSettings by PlayerSettingsRepository.uiState.collectAsStateWithLifecycle()
    val latestPlayerSettings = rememberUpdatedState(playerSettings)
    val latestInitialPositionMs = rememberUpdatedState(initialPositionMs)
    val latestInitialProgressFraction = rememberUpdatedState(initialProgressFraction)
    val latestInitialPositionRequestKey = rememberUpdatedState(initialPositionRequestKey)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    var subtitleText by remember(sourceUrl) { mutableStateOf("") }
    var subtitleStyle by remember { mutableStateOf(SubtitleStyleState.DEFAULT) }

    val bridge = remember {
        NuvioPlayerBridgeFactory.create()
    }

    if (bridge == null) {
        LaunchedEffect(Unit) {
            latestOnError.value(getString(Res.string.player_error_mpv_unavailable))
        }
        return
    }

    val controller = remember(bridge) {
        val liveCache = BridgeLiveCache(bridge)
        object : PlayerEngineController, PlayerSystemControlSource {
            override val keepsPlaybackInBackground: Boolean
                get() = bridge.getKeepsPlaybackInBackground()

            override fun setSystemControlHandler(handler: PlayerSystemControlHandler?) {
                bridge.setSystemControlHandler(handler)
            }

            override fun play() {
                bridge.play()
            }

            override fun pause() {
                bridge.pause()
            }

            override fun seekTo(positionMs: Long) {
                bridge.seekTo(positionMs)
            }

            override fun seekBy(offsetMs: Long) {
                bridge.seekBy(offsetMs)
            }

            override fun retry() {
                bridge.retry()
            }

            override fun restartFromBeginning() {
                bridge.restartFromBeginning()
            }

            override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                runCatching {
                    bridge.updateNowPlayingMetadata(
                        title = info.title,
                        subtitle = info.subtitle,
                        artworkUrl = info.artworkUrl,
                    )
                }.onFailure { error ->
                    Logger.w(TAG, error) { "Failed to update iOS Now Playing metadata" }
                }
            }

            override fun clearNowPlayingInfo() {
                runCatching {
                    bridge.clearNowPlayingInfo()
                }.onFailure { error ->
                    Logger.w(TAG, error) { "Failed to clear iOS Now Playing metadata" }
                }
            }

            override fun configureIosVideoOutput(settings: PlayerSettingsUiState) {
                bridge.applyIosVideoOutputSettings(settings)
            }

            override fun setPlaybackSpeed(speed: Float) {
                bridge.setPlaybackSpeed(speed)
            }

            // Live pause / rewind: libmpv's own demuxer cache is the buffer. Writes are queued by the Swift bridge
            // off the main thread; the window is read from its observed shadow, never from mpv.
            override val supportsLiveBackBuffer: Boolean get() = liveCache.supported

            override fun setLiveCacheBudget(maxBytes: Long, maxBackBytes: Long, cacheSecs: Long) {
                liveCache.setBudget(maxBytes, maxBackBytes, cacheSecs)
            }

            override fun liveSeekWindow(): LiveSeekWindow? = liveCache.window()

            override fun setMuted(muted: Boolean) {
                bridge.setMuted(muted)
            }

            override fun getStreamInfo(): PlayerStreamInfo = runCatching {
                decodePlayerStreamInfo(bridge.getStreamInfoJson(), ENGINE_LABEL_LIBMPV)
            }.getOrElse { error ->
                Logger.w(TAG, error) { "Failed to read iOS stream info" }
                PlayerStreamInfo(playerEngine = ENGINE_LABEL_LIBMPV)
            }

            override fun getAudioTracks(): List<AudioTrack> {
                val count = bridge.getAudioTrackCount()
                return (0 until count).map { i ->
                    AudioTrack(
                        index = bridge.getAudioTrackIndex(i),
                        id = bridge.getAudioTrackId(i),
                        label = bridge.getAudioTrackLabel(i),
                        language = bridge.getAudioTrackLang(i),
                        isSelected = bridge.isAudioTrackSelected(i),
                    )
                }
            }

            override fun getSubtitleTracks(): List<SubtitleTrack> {
                val count = bridge.getSubtitleTrackCount()
                val tracks = (0 until count).map { i ->
                    val trackId = bridge.getSubtitleTrackId(i)
                    val trackLabel = bridge.getSubtitleTrackLabel(i)
                    val trackLanguage = bridge.getSubtitleTrackLang(i)
                    SubtitleTrack(
                        index = bridge.getSubtitleTrackIndex(i),
                        id = trackId,
                        label = trackLabel,
                        language = trackLanguage,
                        isSelected = bridge.isSubtitleTrackSelected(i),
                        isForced = inferForcedSubtitleTrack(
                            label = trackLabel,
                            language = trackLanguage,
                            trackId = trackId,
                        ),
                        formatBadge = subtitleFormatBadgeForCodec(bridge.getSubtitleTrackCodec(i)),
                    )
                }
                Logger.d(TAG) { "getSubtitleTracks: found ${tracks.size} tracks" }
                return tracks
            }

            override fun selectAudioTrack(index: Int) {
                // Convert from logical track index to mpv track id
                val count = bridge.getAudioTrackCount()
                if (count <= 0) return

                val trackId = (0 until count)
                    .firstNotNullOfOrNull { at ->
                        if (bridge.getAudioTrackIndex(at) == index) {
                            bridge.getAudioTrackId(at).toIntOrNull()
                        } else {
                            null
                        }
                    }
                    ?: if (index in 0 until count) {
                        bridge.getAudioTrackId(index).toIntOrNull() ?: (index + 1)
                    } else {
                        null
                    }

                if (trackId != null) {
                    bridge.selectAudioTrack(trackId)
                }
            }

            override fun applyAudioLanguagePreferences(languages: List<String>) {
                bridge.applyAudioLanguagePreferences(languages)
            }

            override fun selectSubtitleTrack(index: Int) {
                if (index < 0) {
                    bridge.selectSubtitleTrack(-1) // disable
                } else {
                    val count = bridge.getSubtitleTrackCount()
                    if (count <= 0) return

                    val trackId = (0 until count)
                        .firstNotNullOfOrNull { at ->
                            if (bridge.getSubtitleTrackIndex(at) == index) {
                                bridge.getSubtitleTrackId(at).toIntOrNull()
                            } else {
                                null
                            }
                        }
                        ?: if (index in 0 until count) {
                            bridge.getSubtitleTrackId(index).toIntOrNull() ?: (index + 1)
                        } else {
                            null
                        }

                    if (trackId != null) {
                        bridge.selectSubtitleTrack(trackId)
                    }
                }
            }

            override fun setSubtitleUri(url: String) {
                Logger.d(TAG) { "setSubtitleUri: ${LogRedaction.url(url)}" }
                bridge.setSubtitleUrl(url)
            }

            override fun clearExternalSubtitle() {
                bridge.clearExternalSubtitle()
            }

            override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                val trackId = if (trackIndex < 0) {
                    -1
                } else {
                    val count = bridge.getSubtitleTrackCount()
                    if (count <= 0) {
                        trackIndex + 1
                    } else {
                        (0 until count)
                            .firstNotNullOfOrNull { at ->
                                if (bridge.getSubtitleTrackIndex(at) == trackIndex) {
                                    bridge.getSubtitleTrackId(at).toIntOrNull()
                                } else {
                                    null
                                }
                            }
                            ?: if (trackIndex in 0 until count) {
                                bridge.getSubtitleTrackId(trackIndex).toIntOrNull() ?: (trackIndex + 1)
                            } else {
                                trackIndex + 1
                            }
                    }
                }
                bridge.clearExternalSubtitleAndSelect(trackId)
            }

            override fun setSubtitleDelayMs(delayMs: Int) {
                bridge.setSubtitleDelayMs(delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS))
            }

            override val supportsAssStyleCustomization = true

            override val rendersAssNatively = true

            override fun applySubtitleStyle(style: SubtitleStyleState) {
                subtitleStyle = style
                bridge.applySubtitleStyle(
                    textColor = style.textColor.toMpvColorString(),
                    backgroundColor = style.backgroundColor.toMpvColorString(),
                    outlineColor = style.outlineColor.toMpvColorString(),
                    outlineSize = if (style.outlineEnabled) style.outlineWidth.toFloat() else 0f,
                    bold = style.bold,
                    fontSize = style.toMpvSubtitleFontSize(),
                    subPos = style.toMpvSubtitlePosition(),
                    stripSdh = style.stripSdh,
                    styledOverlay = style.usesStyledOverlay,
                    customizeAss = style.appearance.customizeAss,
                    assScale = style.assScale,
                )
                // UX61/F47: box, outline and side padding from the shared mapping, applied after the
                // legacy call so background-box (alpha honoured) wins over the bridge's old choice.
                bridge.setMpvProperties(
                    SubtitleStyleMpvMapping.properties(
                        backgroundColorHex = style.backgroundColor.toMpvColorString(),
                        backgroundAlpha = style.backgroundColor.alpha,
                        outlineColorHex = style.outlineColor.toMpvColorString(),
                        outlineSize = if (style.outlineEnabled) style.outlineWidth.toDouble() else 0.0,
                        sideMarginPercent = style.sideMarginPercent,
                    ),
                )
            }
        }
    }

    // AutoSync: the original subtitle shows right away and a confident result replaces it.
    val coroutineScope = rememberCoroutineScope()
    val latestExternalSubtitles = rememberUpdatedState(externalSubtitles)
    val sanitizedSourceHeaders = remember(sourceHeaders) { sanitizePlaybackHeaders(sourceHeaders) }
    val autoSyncCoordinator = remember(sourceUrl, sanitizedSourceHeaders, coroutineScope, autoSyncMayProbeSource) {
        val subtitleHeaders: (String) -> Map<String, String> = { subtitleUrl ->
            latestExternalSubtitles.value
                .firstOrNull { it.url == subtitleUrl }
                ?.headers
                .orEmpty()
        }
        AutoSyncMpvCoordinator(
            scope = coroutineScope,
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizedSourceHeaders,
            getSubtitleHeaders = subtitleHeaders,
            getPreferredLanguage = { latestPlayerSettings.value.preferredSubtitleLanguage },
            platform = IosAutoSyncMpvPlatform,
            // AutoSyncSourcePolicy: an own-source / live / catch-up link is never range-probed.
            mayProbeSource = autoSyncMayProbeSource,
            // Fork: the audio fallback reads the source itself, so it obeys the same single-use gate.
            audioFallbackFactory = {
                if (!autoSyncMayProbeSource) null else createIosAudioSyncFallback(
                    scope = coroutineScope,
                    bridge = bridge,
                    sourceUrl = sourceUrl,
                    sourceHeaders = sanitizedSourceHeaders,
                    getSubtitleHeaders = subtitleHeaders,
                )
            },
        )
    }
    DisposableEffect(autoSyncCoordinator) {
        onDispose { autoSyncCoordinator.dispose() }
    }
    val autoSyncController = remember(controller, autoSyncCoordinator) {
        object :
            AutoSyncMpvEngineController(controller, autoSyncCoordinator, bridge::replaceExternalSubtitle),
            PlayerSystemControlSource by controller {}
    }

    LaunchedEffect(autoSyncController, sourceUrl, sourceAudioUrl, sourceHeaders, sourceResponseHeaders) {
        latestOnControllerReady.value(autoSyncController)
    }

    // Load file and set initial state
    LaunchedEffect(bridge, sourceUrl, sourceAudioUrl, sourceHeaders, clearKeys, externalSubtitles, singleUseLink) {
        bridge.applyIosVideoOutputSettings(latestPlayerSettings.value)
        // A replay must NOT reload-to-live-edge on foreground: it would skip the viewer to the
        // end of the recording they were part-way through.
        val isLive = LivePlaybackRejoinPolicy.rejoinsLiveEdge(streamType, isCatchUpPlayback)
        bridge.setIsLiveStream(isLive)
        // F13: the user's live buffer length (cache cap + rebuffer cushion); null = mpv defaults.
        LiveBufferPolicy.planFor(
            seconds = latestPlayerSettings.value.liveBufferSeconds,
            isLive = normalizeStreamType(streamType) == "live",
            isCatchUp = isCatchUpPlayback,
        )?.let { plan -> bridge.setMpvProperties(LiveBufferPolicy.mpvProperties(plan)) }
        // The resume rides the load (mpv `start=`), not a post-load seek mpv can reject (B59b).
        // A percent-only resume loads as `start=N%`, as Android libmpv does (upstream 770e68caf).
        val startOption = MpvStartPosition.resumeLoadOption(
            initialPositionMs = latestInitialPositionMs.value,
            initialProgressFraction = latestInitialProgressFraction.value,
            isLiveStream = isLive,
        )
        // A spent-after-first-open link (Stalker create_link) opens with reconnect=0; every other
        // source re-states the reconnect default, so nothing leaks from the previous load.
        bridge.applyStreamLavfOptions(
            LiveLinkReconnectPolicy.mpvStreamLavfOptions(LiveLinkReconnectPolicy.modeFor(singleUseLink)),
        )
        bridge.loadFileWithAudio(
            videoUrl = sourceUrl,
            // The split source's audio rides the load as a per-file option (MpvExternalAudio), never the
            // bridge's post-load audio-add, which mpv refuses while the file is still opening.
            audioUrl = null,
            headersJson = encodePlaybackHeadersForBridge(sourceHeaders),
            subtitlesJson = encodeExternalSubtitlesForBridge(externalSubtitles),
            startOption = MpvExternalAudio.loadOptions(startOption, MpvExternalAudio.loadOption(sourceAudioUrl)),
            lavfOptions = clearKeys?.let(::clearKeyLavfOptions).orEmpty(),
        )
        if (startOption != null) {
            latestInitialPositionRequestKey.value?.let { key -> latestOnInitialPositionHandled.value(key, true) }
        }
        if (playWhenReady) {
            bridge.play()
        } else {
            bridge.pause()
        }
    }

    // A Wi-Fi -> mobile data switch leaves libmpv's socket on the old network for good (a weak Wi-Fi keeps trickling
    // and never times out). On a real switch, re-open the same source on the new network: a live channel rejoins the
    // edge, anything else resumes at the playhead ([PlaybackNetworkSwitchPolicy]). Never for a single-use link.
    val latestNetworkSwitchPlayWhenReady = rememberUpdatedState(playWhenReady)
    DisposableEffect(bridge, sourceUrl, sourceAudioUrl, sourceHeaders, clearKeys, externalSubtitles, singleUseLink) {
        var active = true
        val networkSwitch = ApplePlaybackNetworkSwitch.coordinator.register(singleUseLink) {
            dispatch_async(dispatch_get_main_queue()) {
                if (!active) return@dispatch_async
                val isLive = LivePlaybackRejoinPolicy.rejoinsLiveEdge(streamType, isCatchUpPlayback)
                bridge.applyStreamLavfOptions(
                    LiveLinkReconnectPolicy.mpvStreamLavfOptions(LiveLinkReconnectPolicy.modeFor(singleUseLink)),
                )
                bridge.loadFileWithAudio(
                    videoUrl = sourceUrl,
                    audioUrl = null,
                    headersJson = encodePlaybackHeadersForBridge(sourceHeaders),
                    subtitlesJson = encodeExternalSubtitlesForBridge(externalSubtitles),
                    startOption = MpvExternalAudio.loadOptions(
                        MpvStartPosition.loadOption(bridge.getPositionMs(), isLive),
                        MpvExternalAudio.loadOption(sourceAudioUrl),
                    ),
                    lavfOptions = clearKeys?.let(::clearKeyLavfOptions).orEmpty(),
                )
                if (latestNetworkSwitchPlayWhenReady.value) bridge.play() else bridge.pause()
            }
        }
        onDispose {
            active = false
            networkSwitch.dispose()
        }
    }

    // Update playWhenReady
    LaunchedEffect(bridge, playWhenReady) {
        if (playWhenReady) bridge.play() else bridge.pause()
    }

    // Update resize mode
    LaunchedEffect(bridge, resizeMode) {
        bridge.setResizeMode(
            when (resizeMode) {
                PlayerResizeMode.Fit -> 0
                PlayerResizeMode.Fill -> 1
                PlayerResizeMode.Zoom -> 2
            }
        )
    }

    // F36 manual zoom: video-scale-x/y + video-pan-x/y.
    LaunchedEffect(bridge, videoZoom) {
        bridge.setMpvProperties(VideoZoomPolicy.mpvProperties(videoZoom))
    }

    LaunchedEffect(bridge, playerSettings) {
        bridge.applyIosVideoOutputSettings(playerSettings)
    }

    // Polling for snapshots
    LaunchedEffect(bridge) {
        var lastReportedError: String? = null
        var endedHeld = false
        // Each failure lands in the flight recorder as closed codes (surface/engine/category/phase), never the text.
        val failureTrail = PlaybackFailureTrailRecorder(PlaybackFailureTrail.surfaceOf(streamType, isCatchUpPlayback), sourceUrl)
        // Live keeps its own reason policies (LiveTvFailureReasonPolicy); a replay reads like VOD (as on Android).
        val isLiveSurface = LivePlaybackRejoinPolicy.rejoinsLiveEdge(streamType, isCatchUpPlayback)
        while (isActive) {
            // -1 means the track carries no picture; see NuvioPlayerBridge.getVideoFrameTicks.
            val videoTicks = bridge.getVideoFrameTicks()
            // Packed 32/32; see NuvioPlayerBridge.getVoFrameStats.
            val voFrameStats = bridge.getVoFrameStats()
            val snapshot = PlayerPlaybackSnapshot(
                isLoading = bridge.getIsLoading(),
                isOpening = bridge.getIsOpening(),
                isPlaying = bridge.getIsPlaying(),
                isEnded = bridge.getIsEnded(),
                durationMs = bridge.getDurationMs(),
                positionMs = bridge.getPositionMs(),
                bufferedPositionMs = bridge.getBufferedMs(),
                playbackSpeed = bridge.getPlaybackSpeed(),
                videoProgressTicks = videoTicks.coerceAtLeast(0L),
                hasVideoTrack = videoTicks >= 0L,
                voDroppedFrameCount = voFrameStats ushr 32,
                voDelayedFrameCount = voFrameStats and 0xFFFF_FFFFL,
                decodeHealth = bridge.decodeHealthSignals(),
            )
            // The error first, then the snapshot: a failed live open is classified from its text (reason line,
            // bounded open retry) before its ended snapshot can read as a silent end.
            val errorMessage = bridge.getErrorMessage().ifBlank { null }
            if (errorMessage != lastReportedError) {
                lastReportedError = errorMessage
                failureTrail.onError(errorMessage, engine = "libmpv")
                // libmpv's text names the status ("HTTP error 456") but not what it means: add the shared hint.
                // Without a status, a VOD failure leads with what libmpv's file_error means (the Android phone shape).
                latestOnError.value(errorMessage?.let { readableMpvError(it, bridge.mpvEndFileFailure(), isLiveSurface) })
            }
            // libmpv flags the end just before its error text: give the text one poll to land first.
            if (EngineEndedReportPolicy.holdEnded(snapshot.isEnded, errorMessage != null, endedHeld)) {
                endedHeld = true
                delay(250L)
                continue
            }
            if (!snapshot.isEnded) endedHeld = false
            latestOnSnapshot.value(snapshot)
            failureTrail.onSnapshot(snapshot)
            delay(250L)
        }
    }

    // Cleanup
    DisposableEffect(bridge) {
        // Publish the live bridge so the PiP effects in PlayerPlatformEffects.ios.kt can reach it.
        IosPictureInPictureBridgeHolder.register(bridge)
        bridge.setSubtitleTextHandler { subtitleText = it }
        onDispose {
            bridge.setSubtitleTextHandler(null)
            IosPictureInPictureBridgeHolder.unregister(bridge)
            bridge.destroy()
        }
    }

    // Render the player view
    Box(modifier = modifier) {
        UIKitViewController(
            factory = { bridge.createPlayerViewController() },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { size ->
                    if (size.width > 1 && size.height > 1) {
                        bridge.syncVideoSurfaceLayout(
                            width = with(density) { size.width.toDp().value.toDouble() },
                            height = with(density) { size.height.toDp().value.toDouble() },
                        )
                    }
                },
            onResize = { viewController, rect ->
                viewController.view.setFrame(rect)
                rect.useContents {
                    bridge.syncVideoSurfaceLayout(
                        width = size.width,
                        height = size.height,
                    )
                }
            },
            interactive = false,
        )
        val subtitleCues = remember(subtitleText) { parseMpvSubtitleText(subtitleText) }
        StyledSubtitleOverlay(subtitleCues, subtitleStyle)
        
        if (useNativeController) {
            var isPlayingLocal by remember { mutableStateOf(playWhenReady) }
            
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (!isPlayingLocal) Color.Black.copy(alpha = 0.4f) else Color.Transparent)
                    .clickable {
                        if (isPlayingLocal) {
                            bridge.pause()
                            isPlayingLocal = false
                        } else {
                            bridge.play()
                            isPlayingLocal = true
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (!isPlayingLocal) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(Res.string.action_play),
                        tint = Color.White,
                        modifier = Modifier.size(64.dp)
                    )
                }
            }
        }
    }
}

private fun NuvioPlayerBridge.applyIosVideoOutputSettings(settings: PlayerSettingsUiState) {
    configureAudioOutput(audioOutput = settings.iosAudioOutputMode.mpvValue)
    configureVideoOutput(
        hardwareDecoder = settings.iosHardwareDecoderMode.mpvValue,
        targetColorspaceHint = settings.iosTargetColorspaceHintEnabled,
        toneMapping = settings.iosToneMappingMode.mpvValue,
        hdrComputePeak = settings.iosHdrComputePeakEnabled,
        targetPrimaries = settings.iosTargetPrimaries.mpvValue,
        targetTransfer = settings.iosTargetTransfer.mpvValue,
        extendedDynamicRange = settings.iosExtendedDynamicRangeEnabled,
        deband = settings.iosDebandEnabled,
        interpolation = settings.iosInterpolationEnabled,
        brightness = settings.iosBrightness,
        contrast = settings.iosContrast,
        saturation = settings.iosSaturation,
        gamma = settings.iosGamma,
    )
}

private fun Color.toMpvColorString(): String {
    val alphaInt = (alpha * 255f).toInt().coerceIn(0, 255)
    val redInt = (red * 255f).toInt().coerceIn(0, 255)
    val greenInt = (green * 255f).toInt().coerceIn(0, 255)
    val blueInt = (blue * 255f).toInt().coerceIn(0, 255)
    return buildString {
        append('#')
        append(alphaInt.toHexByte())
        append(redInt.toHexByte())
        append(greenInt.toHexByte())
        append(blueInt.toHexByte())
    }
}

private fun SubtitleStyleState.toMpvSubtitlePosition(): Int =
    (100 - (bottomOffset / 2)).coerceIn(0, 150)

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Float =
    (fontSizeSp * 3f).coerceIn(18f, 96f)

private fun Int.toHexByte(): String {
    val digits = "0123456789ABCDEF"
    val value = coerceIn(0, 255)
    return buildString {
        append(digits[value / 16])
        append(digits[value % 16])
    }
}

private fun encodeExternalSubtitlesForBridge(subtitles: List<com.nuvio.app.features.streams.StreamSubtitle>): String? {
    if (subtitles.isEmpty()) return null
    return runCatching {
        Json.encodeToString(subtitles)
    }.getOrNull()
}

private fun encodePlaybackHeadersForBridge(headers: Map<String, String>): String? {
    val sanitized = sanitizePlaybackHeaders(headers)
    if (sanitized.isEmpty()) {
        return null
    }
    return runCatching {
        Json.encodeToString(sanitized)
    }.getOrNull()
}

/**
 * The error text an mpv failure shows on iPhone and iPad: the HTTP status hint when the text names a status, else
 * (VOD) the readable reason for libmpv's file_error ahead of the engine detail. Decisions in [MpvPlaybackFailurePolicy].
 */
private suspend fun readableMpvError(engineMessage: String, failure: MpvPlaybackFailure?, isLive: Boolean): String {
    if (!MpvPlaybackFailurePolicy.explainsVod(failure, engineMessage, isLive)) return withHttpStatusHint(engineMessage)
    val explained = failure ?: return engineMessage
    // Closed vocabulary only: libmpv's phrase from its fixed table, never the engine text (it can name a host).
    Logger.w(TAG) { MpvPlaybackFailurePolicy.logLine(explained, httpStatus = null) }
    return MpvPlaybackFailurePolicy.vodMessage(
        engineMessage = engineMessage,
        failure = explained,
        isLive = isLive,
        explanation = mpvNonHttpExplanationText(MpvPlaybackFailurePolicy.kind(explained)),
    )
}

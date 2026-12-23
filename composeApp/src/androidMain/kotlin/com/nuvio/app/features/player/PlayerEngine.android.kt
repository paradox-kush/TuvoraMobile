package com.nuvio.app.features.player

import com.nuvio.app.features.player.keepawake.PlaybackKeepAwakePolicy
import com.nuvio.app.core.analytics.DecodeHealthPolicy
import com.nuvio.app.core.diag.MpvLogLevelPolicy
import com.nuvio.app.core.diag.NativePlayerFacts
import com.nuvio.app.core.diagnostics.NativePlayerBlackBox
import com.nuvio.app.core.diag.LogRedaction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.nuvio.app.features.usenet.UsenetPlayback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.audiosync.AudioSyncSettings
import com.nuvio.app.features.audiosync.AudioSyncTaps
import com.nuvio.app.features.audiosync.MpvAudioSyncHost
import com.nuvio.app.features.autosync.AutoSyncExtractorsFactory
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.LIBMPV_AUTOSYNC_FILE_PREFIX
import com.nuvio.app.features.autosync.rememberAutoSyncCoordinator
import com.nuvio.app.features.autosync.rememberLibmpvAutoSyncCoordinator
import com.nuvio.app.R
import com.nuvio.app.AppExitReporter
import com.nuvio.app.core.analytics.MpvVideoOutputSignal
import com.nuvio.app.core.contracts.MemoryPortAccess
import com.nuvio.app.core.contracts.MemoryTier
import com.nuvio.app.features.streams.normalizeStreamType
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import com.nuvio.tv.libass.media.widget.AssSubtitleSurfaceView
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "NuvioPlayer"


/**
 * Codec label for the stream info panel. ExoPlayer describes a track by MIME type; strip
 * it back to the short name and run it through the shared table so ExoPlayer and libmpv
 * agree on how a codec is spelled.
 */
private fun Format.displayCodecName(): String? {
    val fromMime = sampleMimeType
        ?.substringAfter('/', "")
        ?.takeIf { it.isNotBlank() }
        ?.removePrefix("x-")
    // RFC 6381 strings ("avc1.640028", "mp4a.40.2") carry the codec before the first dot.
    val fromCodecs = codecs?.substringBefore('.')?.trim()?.takeIf { it.isNotBlank() }
    return StreamCodecNames.display(fromMime ?: fromCodecs)
}
private const val PLAYER_DIAGNOSTIC_TAG = "NuvioPlayerDiag"

private class PlaybackDiagnostics {
    var prepareStartedAtMs: Long = 0L
    var attempt: Int = 0
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
actual fun PlatformPlayerSurface(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    originBoundHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    isCatchUpPlayback: Boolean,
    singleUseLink: Boolean,
    autoSyncMayProbeSource: Boolean,
    playbackSurface: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    startAtLiveWindowStart: Boolean,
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
        // A relayed source is opened on loopback: origin-bound credentials have no origin to stay on there.
        originBoundHeaders = if (pinned.isRelayed) emptyMap() else originBoundHeaders,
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
        startAtLiveWindowStart = startAtLiveWindowStart,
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

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun PlatformPlayerSurfaceInner(
    sourceUrl: String,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    /** Media3 only: the libmpv branch below never receives these (FFmpeg forwards headers across redirects). */
    originBoundHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    isCatchUpPlayback: Boolean,
    singleUseLink: Boolean,
    autoSyncMayProbeSource: Boolean,
    playbackSurface: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    startAtLiveWindowStart: Boolean,
    resizeMode: PlayerResizeMode,
    videoZoom: VideoZoom,
    playbackEngine: AndroidPlaybackEngine?,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizePlaybackHeaders(sourceHeaders),
        sanitizePlaybackResponseHeaders(sourceResponseHeaders),
        normalizeStreamType(streamType).orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )
    // Live no longer force-selects libmpv. The old reason ("raw continuous MPEG-TS, which ExoPlayer
    // can't sustain — buffers forever") is handled now that the extractor sets
    // FLAG_DETECT_ACCESS_UNITS | FLAG_ALLOW_NON_IDR_KEYFRAMES (see LIVE_TS_EXTRACTOR_FLAGS); the
    // premise was never actually tested, because those flags had never been set on mobile.
    //
    // Forcing libmpv dragged every live stream through libplacebo — one leaked sync-file fd per
    // rendered frame, measured at ~25/sec on a Galaxy S24 Ultra, EMFILE at 32768 in ~22 minutes —
    // and through a flat 96MB mpv demuxer cache gated on API level rather than device memory, which
    // is a large slice of a budget phone. ExoPlayer's buffer is already memory-tier aware
    // (playerTargetBufferBytes), so live inherits correct sizing for free.
    //
    // NuvioTV made this same migration already. Live now respects the engine setting
    // (Auto -> ExoPlayer); the startup failover below still switches a stream to libmpv if it
    // genuinely cannot sustain on ExoPlayer.
    // ponytail: if a codec class regresses on ExoPlayer, narrow the force back BY CODEC, not by "live".
    // libmpv decrypts ClearKey DASH and MP4 through FFmpeg, but FFmpeg's HLS demuxer rejects
    // SAMPLE-AES-CTR key tags, so an encrypted HLS stream stays on ExoPlayer.
    val clearKeysNeedExoPlayer = clearKeys != null && remember(sourceUrl, sourceResponseHeaders, streamType) {
        playbackMediaItemFromUrl(sourceUrl, sanitizePlaybackResponseHeaders(sourceResponseHeaders), normalizeStreamType(streamType))
            .localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
    }
    // Upstream "switch player": a per-session override from the player's action row wins over the setting.
    val requestedEngine = if (clearKeysNeedExoPlayer) {
        AndroidPlaybackEngine.ExoPlayer
    } else {
        playbackEngine ?: playerSettings.androidPlaybackEngine
    }
    // A spent-after-first-open link (Stalker create_link) gets no in-engine re-open on either engine.
    val linkReconnectMode = LiveLinkReconnectPolicy.modeFor(singleUseLink)
    // F13: the user's live buffer length (null = engine default; VOD and catch-up never get one).
    val liveBufferPlan = LiveBufferPolicy.planFor(
        seconds = playerSettings.liveBufferSeconds,
        isLive = normalizeStreamType(streamType) == "live",
        isCatchUp = isCatchUpPlayback,
    )
    var activeEngine by remember(playerSourceKey, requestedEngine) {
        val base = requestedEngine.initialAndroidEngine()
        // Fix 2 (telemetry-derived, 2026-08-25): open live on libmpv on the hardware decoders that
        // video-stall on live TS far above the fleet baseline (MediaTek MT8696, Amlogic Onn 4K
        // Streaming Box), even when the resolved engine is ExoPlayer. Live only; device-gated
        // (LiveHardwareDecoderPolicy, narrow + tunable). Android already defaults to libmpv, so this
        // only bites the Auto/ExoPlayer users. NuvioTV made the same change.
        val gated = if (!clearKeysNeedExoPlayer && base == ResolvedAndroidPlaybackEngine.ExoPlayer &&
            normalizeStreamType(streamType) == "live" &&
            LiveHardwareDecoderProbe.preferLibmpvForLive()
        ) {
            ResolvedAndroidPlaybackEngine.Libmpv
        } else {
            base
        }
        mutableStateOf(gated.orExoPlayerWhereLibmpvCannotLoad())
    }

    // Every engine failure lands in the flight recorder as closed codes (surface/engine/category/phase), so a
    // "won't play" report says why; an ExoPlayer failure that fails over to libmpv is recorded too.
    val failureTrail = remember(playerSourceKey) {
        PlaybackFailureTrailRecorder(PlaybackFailureTrail.surfaceOf(streamType, isCatchUpPlayback), sourceUrl)
    }

    when (activeEngine) {
        ResolvedAndroidPlaybackEngine.ExoPlayer -> ExoPlayerSurface(
            sourceUrl = sourceUrl,
            autoSyncMayProbeSource = autoSyncMayProbeSource,
            sourceAudioUrl = sourceAudioUrl,
            sourceHeaders = sourceHeaders,
            originBoundHeaders = originBoundHeaders,
            sourceResponseHeaders = sourceResponseHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            streamType = streamType,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            modifier = modifier,
            playWhenReady = playWhenReady,
            initialPositionMs = initialPositionMs,
            initialProgressFraction = initialProgressFraction,
            initialPositionRequestKey = initialPositionRequestKey,
            startAtLiveWindowStart = startAtLiveWindowStart,
            resizeMode = resizeMode,
            videoZoom = videoZoom,
            liveBufferPlan = liveBufferPlan,
            allowTransportRetry = LiveLinkReconnectPolicy.allowsTransportRetry(linkReconnectMode),
            allowMediaCache = LiveLinkReconnectPolicy.allowsMediaCache(linkReconnectMode),
            allowDecoderFallback = LiveLinkReconnectPolicy.allowsDecoderFallback(linkReconnectMode),
            useNativeController = useNativeController,
            onInitialPositionHandled = onInitialPositionHandled,
            onControllerReady = onControllerReady,
            onSnapshot = { snapshot ->
                failureTrail.onSnapshot(snapshot)
                onSnapshot(snapshot)
            },
            onError = { message, linkAuthFailure ->
                failureTrail.onError(
                    message,
                    engine = "exoplayer",
                    response = PlaybackResponseLedger.shared.factsAt(System.currentTimeMillis()),
                )
                // A 401/403/410 is the LINK being refused, not a decoding problem — libmpv would be
                // handed the same dead URL and fail identically. Worse, swallowing it as `null` here
                // hid it from the screen's expired-link recovery (which only runs for a non-null
                // message), so an IPTV token/stream-id failure could never self-heal on Android.
                // Pass those straight through; keep the engine failover for real playback failures.
                // A single-use link is spent by the first open: libmpv would be handed the dead URL, so it fails here.
                if (message != null && !linkAuthFailure &&
                    requestedEngine == AndroidPlaybackEngine.Auto &&
                    LiveLinkReconnectPolicy.allowsEngineFailover(linkReconnectMode) &&
                    LibmpvAvailabilityPolicy.usable(wanted = true) { LibmpvNativeProbe.loadable }
                ) {
                    Log.w(TAG, "ExoPlayer failed; falling back to libmpv: $message")
                    initialPositionRequestKey?.let { key ->
                        onInitialPositionHandled(key, false)
                    }
                    activeEngine = ResolvedAndroidPlaybackEngine.Libmpv
                    onError(null)
                } else {
                    onError(message)
                }
            },
        )
        ResolvedAndroidPlaybackEngine.Libmpv -> {
            // Upstream 770e68caf: a percent-only resume also rides the load (mpv `start=N%`), via
            // MpvStartPosition inside LibmpvPlayerSurface, which reports the position as handled itself.
            val libmpvStartFraction = initialProgressFraction.resumeStartFraction(initialPositionMs?.takeIf { it > 0L } ?: 0L)
            LibmpvPlayerSurface(
                sourceUrl = sourceUrl,
                autoSyncMayProbeSource = autoSyncMayProbeSource,
                sourceAudioUrl = sourceAudioUrl,
                sourceHeaders = sourceHeaders,
                clearKeys = clearKeys,
                externalSubtitles = externalSubtitles,
                // The ENGINE choice stays live (a replay arrives down the same pipe, so it
                // needs libmpv exactly as much), but this flag drives rejoin-the-live-edge on
                // surface return and zeroes the reported duration. Both are wrong for a
                // recording: the first throws away the viewer's position, the second hides the
                // timeline the replay actually has.
                isLiveStream = LivePlaybackRejoinPolicy.rejoinsLiveEdge(streamType, isCatchUpPlayback),
                initialPositionMs = initialPositionMs,
                initialPositionRequestKey = initialPositionRequestKey,
                onInitialPositionHandled = onInitialPositionHandled,
                modifier = modifier,
                playWhenReady = playWhenReady,
                resizeMode = resizeMode,
                videoZoom = videoZoom,
                liveBufferPlan = liveBufferPlan,
                streamLavfOptions = LiveLinkReconnectPolicy.mpvStreamLavfOptions(linkReconnectMode),
                singleUseLink = singleUseLink,
                // Routed through the policy: on the live path it downgrades a leaking gpu-next to
                // gpu (the fence-fd leak fix — see LiveVideoOutputPolicy); off the live path it
                // passes the user's renderer through unchanged.
                videoOutput = LiveVideoOutputPolicy.videoOutputFor(
                    isLive = normalizeStreamType(streamType) == "live",
                    isCatchUpPlayback = isCatchUpPlayback,
                    surface = playbackSurface,
                    userPreference = playerSettings.androidLibmpvVideoOutput.mpvValue,
                ),
                hardwareDecodingEnabled = playerSettings.androidLibmpvHardwareDecodingEnabled,
                yuv420pEnabled = playerSettings.androidLibmpvYuv420pEnabled,
                preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
                startFraction = libmpvStartFraction,
                onControllerReady = onControllerReady,
                onSnapshot = { snapshot ->
                    failureTrail.onSnapshot(snapshot)
                    onSnapshot(snapshot)
                },
                onError = { message ->
                    failureTrail.onError(message, engine = "libmpv")
                    onError(message)
                },
            )
        }
    }
}

private enum class ResolvedAndroidPlaybackEngine {
    ExoPlayer,
    Libmpv,
}

/** B287: a device whose libmpv will not load plays on ExoPlayer instead of crashing in mpv's constructor. */
private fun ResolvedAndroidPlaybackEngine.orExoPlayerWhereLibmpvCannotLoad(): ResolvedAndroidPlaybackEngine =
    if (LibmpvAvailabilityPolicy.usable(wanted = this == ResolvedAndroidPlaybackEngine.Libmpv) { LibmpvNativeProbe.loadable }) {
        this
    } else {
        ResolvedAndroidPlaybackEngine.ExoPlayer
    }

private fun AndroidPlaybackEngine.initialAndroidEngine(): ResolvedAndroidPlaybackEngine =
    when (this) {
        AndroidPlaybackEngine.Auto,
        AndroidPlaybackEngine.ExoPlayer -> ResolvedAndroidPlaybackEngine.ExoPlayer
        AndroidPlaybackEngine.Libmpv -> ResolvedAndroidPlaybackEngine.Libmpv
    }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ExoPlayerSurface(
    sourceUrl: String,
    /** [com.nuvio.app.features.autosync.AutoSyncSourcePolicy.mayProbe]: false = AutoSync never reads [sourceUrl]. */
    autoSyncMayProbeSource: Boolean,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    /**
     * B259: origin-bound credentials, sent ONLY on the stream's own data source, whose OkHttp interceptor drops them on
     * any redirect hop that is not credential-safe. Never on AutoSync, the MIME probe (HttpURLConnection follows
     * redirects with every header) or subtitle requests.
     */
    originBoundHeaders: Map<String, String>,
    sourceResponseHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    streamType: String?,
    useYoutubeChunkedPlayback: Boolean,
    modifier: Modifier,
    playWhenReady: Boolean,
    initialPositionMs: Long?,
    initialProgressFraction: Float?,
    initialPositionRequestKey: String?,
    /** A local growing HLS playlist (live pause buffer): prepare paused at the start of its window. */
    startAtLiveWindowStart: Boolean,
    resizeMode: PlayerResizeMode,
    videoZoom: VideoZoom,
    liveBufferPlan: LiveBufferPlan?,
    /** False for a single-use link: no OkHttp connection retry and no Media3 load retry ([LiveLinkReconnectPolicy]). */
    allowTransportRetry: Boolean,
    /** False for a single-use link: it bypasses the on-disk media cache ([LiveLinkReconnectPolicy.allowsMediaCache]). */
    allowMediaCache: Boolean,
    /** False for a single-use link: a decoder-failure rebuild would re-open the spent URL ([LiveLinkReconnectPolicy.allowsDecoderFallback]). */
    allowDecoderFallback: Boolean,
    useNativeController: Boolean,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    /** [linkAuthFailure] = the server refused the URL itself (401/403/410), not a decode problem. */
    onError: (message: String?, linkAuthFailure: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    val latestPlayWhenReady = rememberUpdatedState(LocalLiveWindowPolicy.playWhenReady(startAtLiveWindowStart, playWhenReady))
    val coroutineScope = rememberCoroutineScope()

    val playerSettings = remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState.value
    }

    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    val sanitizedSourceResponseHeaders = remember(sourceResponseHeaders) {
        sanitizePlaybackResponseHeaders(sourceResponseHeaders)
    }
    val sanitizedOriginBoundHeaders = remember(originBoundHeaders) {
        sanitizePlaybackHeaders(originBoundHeaders)
    }
    val normalizedStreamType = remember(streamType) {
        normalizeStreamType(streamType)
    }
    val useLibass = playerSettings.useLibass
    val libassRenderMode = playerSettings.libassRenderMode
    val playerSourceKey = listOf(
        sourceUrl,
        sourceAudioUrl.orEmpty(),
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        normalizedStreamType.orEmpty(),
        useYoutubeChunkedPlayback,
        initialPositionRequestKey.orEmpty(),
        clearKeys.orEmpty(),
    )
    // ClearKey DRM answered locally from the stream's keys; null for clear streams.
    val drmSessionManagerProvider = remember(clearKeys) {
        clearKeys?.let { keys ->
            Log.i(TAG, "DRM: ClearKey with ${keys.count { it == ',' } + 1} key(s)")
            DrmSessionManagerProvider { ClearKeyDrmSessionManager(keys) }
        }
    }
    // Tracks whether an ASS track was actively selected and video effects need activation.
    // When this flips to true, the player remember key changes and player rebuilds with effects.
    var videoEffectsNeeded by remember(playerSourceKey) { mutableStateOf(false) }
    val playbackDiagnostics = remember(playerSourceKey) { PlaybackDiagnostics() }
    var subtitleDelayMs by remember(playerSourceKey) { mutableStateOf(0) }
    var selectedExternalSubtitleMimeType by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    // Addon subtitle attached by media reload. A player rebuild (libass VIDEO_EFFECT) prepares
    // resolvedMediaItem again, so it must carry this subtitle or the selection is lost.
    var attachedAddonSubtitleConfig by remember(playerSourceKey) {
        mutableStateOf<MediaItem.SubtitleConfiguration?>(null)
    }
    val latestSubtitleDelayMs = rememberUpdatedState(subtitleDelayMs)
    // Read by the loading and playback threads; outlives player rebuilds of the same surface.
    val audioDelayUs = remember { AtomicLong(0L) }
    // Read by the playback thread's audio sink; every rebuilt player picks up the current gain.
    val audioAmplificationDb = remember { AtomicInteger(AUDIO_AMPLIFICATION_MIN_DB) }
    val centerMixLevelDb = remember { AtomicInteger(0) }
    // Starts at the saved level so the first audio of the session already has it.
    val nightMode = remember { AtomicReference(playerSettings.nightMode) }
    // The current player's FFmpeg audio renderer, for center mix changes during playback.
    val ffmpegAudioRenderer = remember { AtomicReference<FfmpegAudioRenderer?>(null) }
    val latestExternalSubtitleMimeType = rememberUpdatedState(selectedExternalSubtitleMimeType)
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var videoAspectRatio by remember(playerSourceKey) { mutableStateOf(0f) }
    val latestVideoAspectRatio = rememberUpdatedState(videoAspectRatio)
    var currentSubtitleStyle by remember { mutableStateOf(SubtitleStyleState.DEFAULT) }
    val subtitlePresenter = remember(playerSourceKey) { SubtitleCuePresenter { currentSubtitleStyle } }
    val builtInRtlSession = remember(playerSourceKey) { PlayerSubtitleRtlFix.newSession() }
    var lastSelectedTextTrackKey by remember(playerSourceKey) { mutableStateOf<String?>(null) }
    var sidecarControllerRef by remember { mutableStateOf<SidecarSubtitleController?>(null) }
    val subtitleStyleGuard = remember { SubtitleStyleGuard() }
    var decoderPriorityOverride by remember(playerSourceKey) { mutableStateOf<Int?>(null) }
    var fallbackStartPositionMs by remember(playerSourceKey) { mutableStateOf<Long?>(null) }
    var playbackResumeGeneration by remember(playerSourceKey) { mutableStateOf(0) }
    val stallSession = remember(playerSourceKey) { PlaybackReopenSession(initialPositionMs) }
    val fractionResume = remember(playerSourceKey) {
        FractionResumeHold(initialProgressFraction.resumeStartFraction(initialPositionMs ?: 0L))
    }
    val effectiveDecoderPriority = decoderPriorityOverride ?: playerSettings.decoderPriority

    var resolvedMediaItem by remember(playerSourceKey, externalSubtitles, startAtLiveWindowStart) {
        mutableStateOf(
            playbackMediaItemFromUrl(
                url = sourceUrl,
                responseHeaders = sanitizedSourceResponseHeaders,
                streamType = normalizedStreamType,
            ).buildUpon()
                // The live pause buffer is a local HLS playlist whatever its file name says.
                .apply { if (startAtLiveWindowStart) setMimeType(MimeTypes.APPLICATION_M3U8) }
                .setMediaId(sourceUrl)
                .apply {
                    val subtitleConfigs = startupSubtitleConfigurations(externalSubtitles)
                    if (subtitleConfigs.isNotEmpty()) {
                        setSubtitleConfigurations(subtitleConfigs)
                    }
                }
                .build(),
        )
    }
    val isLocalFileSource = remember(resolvedMediaItem) {
        resolvedMediaItem.isLocalFileSource()
    }

    val extractorsFactory = remember(sourceUrl) {
        DefaultExtractorsFactory()
            // A direct live `.ts` is a single-program transport stream. The default multi-PMT mode
            // scans for multiple programs and can mis-select PIDs / mis-frame the ES on some panels,
            // feeding the decoder malformed access units (macroblocking). StreamVault + TiviMate both
            // pin SINGLE_PMT for live .ts. (Phase 0, research/iptv-playback-engine-design.md)
            .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
            .setTsExtractorFlags(LIVE_TS_EXTRACTOR_FLAGS)
            .setTsExtractorTimestampSearchBytes(1500 * TsExtractor.TS_PACKET_SIZE)
            .let { factory -> // AutoSync hook: no observation while disabled.
                AutoSyncPreferencesRepository.ensureLoaded()
                if (AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) {
                    AudioSyncFallback.initialize(context)
                    val audioDelegate = if (AudioSyncSettings.fallbackEnabled.value) {
                        AudioSyncTaps.wrapExtractors(factory, sourceUrl)
                    } else {
                        factory
                    }
                    AutoSyncExtractorsFactory(audioDelegate, sourceUrl)
                } else factory
            }
    }
    val dataSourceFactory = remember(
        context,
        sourceUrl,
        sanitizedSourceHeaders,
        sanitizedOriginBoundHeaders,
        sanitizedSourceResponseHeaders,
        useYoutubeChunkedPlayback,
        externalSubtitles,
        normalizedStreamType,
        playerSettings.vodCacheEnabled,
        playerSettings.vodCacheSizeMode,
        playerSettings.vodCacheSizeMb,
        allowTransportRetry,
        allowMediaCache,
    ) {
        val loopbackSource = isLoopbackPlaybackSource(sourceUrl)
        val upstream = PlatformPlaybackDataSourceFactory.create(
            context = context,
            streamUrl = sourceUrl,
            defaultRequestHeaders = sanitizedSourceHeaders,
            originBoundRequestHeaders = sanitizedOriginBoundHeaders,
            defaultResponseHeaders = sanitizedSourceResponseHeaders,
            useYoutubeChunkedPlayback = useYoutubeChunkedPlayback,
            useLongReadTimeout = loopbackSource,
            externalSubtitles = externalSubtitles,
            retryConnectionFailures = allowTransportRetry,
        )
        val mimeType = playbackMediaItemFromUrl(
            url = sourceUrl,
            responseHeaders = sanitizedSourceResponseHeaders,
            streamType = normalizedStreamType,
        ).localConfiguration?.mimeType
        val adaptive = mimeType == MimeTypes.APPLICATION_M3U8 ||
            mimeType == MimeTypes.APPLICATION_MPD ||
            mimeType == MimeTypes.APPLICATION_SS
        // 12-18: a progressive answer that is a page, not media, ends the open at once (NotMediaResponsePolicy).
        val guarded = if (adaptive) upstream else NotMediaGuardDataSource.Factory(upstream, sourceUrl)
        // A torrent response that closes early would be stored as the whole file.
        // The next open past that length then fails before the stream can resume.
        if (loopbackSource && playerSettings.vodCacheEnabled && !useYoutubeChunkedPlayback && !adaptive) {
            Log.i(TAG, "Skipping VOD cache for loopback playback")
        }
        val media = if (
            !allowMediaCache ||
            !useVodCacheForSource(
                vodCacheEnabled = playerSettings.vodCacheEnabled,
                youtubeChunked = useYoutubeChunkedPlayback,
                adaptive = adaptive,
                loopback = loopbackSource,
            )
        ) {
            // upstream ends in a DefaultDataSource, which opens the data: init segment this may add.
            if (mimeType == MimeTypes.APPLICATION_M3U8) HlsParameterSetInitDataSource.Factory(upstream) else guarded
        } else {
            VodCache.wrap(
                context = context,
                upstream = guarded,
                url = sourceUrl,
                enabled = true,
                sizeMode = playerSettings.vodCacheSizeMode,
                sizeMb = playerSettings.vodCacheSizeMb,
            )
        }
        SubtitleRoutingDataSourceFactory(
            media = media,
            subtitles = subtitleDataSourceFactory(context, externalSubtitles),
        )
    }

    fun ExoPlayer.setPlaybackMediaItem(videoMediaItem: MediaItem, startPositionMs: Long? = null) {
        // A new stream: the failure line must never describe an earlier stream's answer.
        PlaybackResponseLedger.shared.begin()
        if (!sourceAudioUrl.isNullOrBlank()) {
            // Keep libass parsing for addon ASS subtitles, like sources the player builds itself.
            val mediaSourceFactory = getAssMediaSourceFactoryCompat()
                ?: DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory).withLinkRetry(allowTransportRetry).apply {
                    drmSessionManagerProvider?.let(::setDrmSessionManagerProvider)
                }
            val videoSource = mediaSourceFactory.createMediaSource(videoMediaItem)
            val audioSource = mediaSourceFactory.createMediaSource(playbackMediaItemFromUrl(sourceAudioUrl))
            val mergedSource = AudioDelayMediaSource(MergingMediaSource(videoSource, audioSource), audioDelayUs::get)
            if (startPositionMs != null) {
                setMediaSource(mergedSource, startPositionMs.coerceAtLeast(0L))
            } else {
                setMediaSource(mergedSource)
            }
        } else if (startPositionMs != null) {
            setMediaItem(videoMediaItem, startPositionMs.coerceAtLeast(0L))
        } else {
            setMediaItem(videoMediaItem)
        }
    }

    val exoPlayer = remember(
        sourceUrl,
        sourceAudioUrl,
        sanitizedSourceHeaders,
        sanitizedSourceResponseHeaders,
        drmSessionManagerProvider,
        normalizedStreamType,
        useYoutubeChunkedPlayback,
        effectiveDecoderPriority,
        initialPositionRequestKey,
        playerSettings.exoNativeMemoryEnabled,
        playerSettings.bufferEngineEnabled,
        playerSettings.minBufferMs,
        playerSettings.maxBufferMs,
        playerSettings.bufferForPlaybackMs,
        playerSettings.bufferForPlaybackAfterRebufferMs,
        playerSettings.backBufferDurationMs,
        playerSettings.targetBufferSizeMb,
        videoEffectsNeeded,
    ) {
        applyExoPlayerNativeMemory(playerSettings.exoNativeMemoryEnabled)
        // Bluetooth headphones and speakers are stereo: decode audio with FFmpeg and mix surround
        // down to a clean 2.0, so dialogue keeps its level against music and effects.
        val bluetoothOutput = context.isMediaOutputBluetooth()
        val audioDownmix = when {
            bluetoothOutput -> FfmpegAudioDownmix(
                channels = AudioOutputChannels.CHANNELS_2_0,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            playerSettings.effectiveDownmixEnabled -> FfmpegAudioDownmix(
                channels = playerSettings.audioOutputChannels,
                normalize = !playerSettings.maintainOriginalAudioOnDownmix,
            )
            else -> null
        }
        Log.i(TAG, "Audio downmix: ${audioDownmix?.channels?.settingValue ?: "off"} (bluetooth=$bluetoothOutput)")
        val renderersFactory = SubtitleOffsetRenderersFactory(
            context = context,
            subtitleDelayUsProvider = { latestSubtitleDelayMs.value.toLong() * 1_000L },
            audioDelayUsProvider = audioDelayUs::get,
            audioAmplificationDbProvider = audioAmplificationDb::get,
            nightModeProvider = nightMode::get,
            audioDownmix = audioDownmix,
            preferAppAudioDecoder = bluetoothOutput,
            centerMixLevelDbProvider = centerMixLevelDb::get,
            onFfmpegAudioRenderer = ffmpegAudioRenderer::set,
            shouldNormalizeCuePositionProvider = {
                latestExternalSubtitleMimeType.value == MimeTypes.TEXT_VTT
            },
            shouldStripSdhProvider = { currentSubtitleStyle.stripSdh },
            rtlSession = builtInRtlSession,
            presentCues = { cues ->
                val format = playerViewRef?.player?.currentTracks?.groups
                    ?.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                    ?.getTrackFormat(0)
                val presented = if (sidecarControllerRef?.isSidecarActive() == true) emptyList()
                else subtitlePresenter.present(cues, format?.sampleMimeType != MimeTypes.TEXT_SSA && format?.codecs != MimeTypes.TEXT_SSA)
                // F47: inner horizontal padding inside the cue box (only when a box is drawn and the
                // native Exo renderer, not the styled overlay, is the one painting the text).
                val padChars = if (currentSubtitleStyle.backgroundColor.alpha > 0f) SubtitleBoxPadding.EXO_PAD_CHARS else 0
                if (padChars > 0) {
                    presented.map { cue ->
                        val text = cue.text?.toString()
                        if (cue.bitmap == null && !text.isNullOrEmpty()) {
                            cue.buildUpon().setText(SubtitleBoxPadding.padLines(text, padChars)).build()
                        } else cue
                    }
                } else presented
            },
            videoBoundsFractionProvider = {
                playerViewRef?.videoBoundsFraction(latestVideoAspectRatio.value)
            },
        )
            .setExtensionRendererMode(effectiveDecoderPriority)
            .setEnableDecoderFallback(true)
            .setMapDV7ToHevc(playerSettings.mapDV7ToHevc)

        val trackSelector = DefaultTrackSelector(context).apply {
            var parameters = buildUponParameters()
                .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true)
            if (playerSettings.tunnelingEnabled) {
                parameters = parameters.setTunnelingEnabled(true)
            }
            val captioningManager = context.getSystemService(Context.CAPTIONING_SERVICE)
                as? android.view.accessibility.CaptioningManager
            if (captioningManager != null) {
                if (!runCatching { captioningManager.isEnabled }.getOrDefault(false)) {
                    parameters = parameters.setIgnoredTextSelectionFlags(
                        parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_DEFAULT
                    )
                }
                runCatching { captioningManager.locale }.getOrNull()?.let { locale ->
                    parameters = parameters.setPreferredTextLanguage(locale.isO3Language)
                }
            }
            if (playerSettings.subtitleStyle.useForcedSubtitles) {
                parameters = parameters.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                parameters = parameters.setIgnoredTextSelectionFlags(
                    parameters.build().ignoredTextSelectionFlags or C.SELECTION_FLAG_FORCED
                )
            }
            setParameters(parameters)
        }

        // F13: a live channel with a chosen buffer length uses it (LiveBufferPolicy); otherwise the
        // tuned defaults. The byte cap below still bounds memory either way.
        val minBufferMs = liveBufferPlan?.minBufferMs ?: 15_000
        val maxBufferMs = liveBufferPlan?.maxBufferMs ?: 70_000
        val bufferForPlaybackMs = liveBufferPlan?.startMs ?: DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS
        val bufferForPlaybackAfterRebufferMs = liveBufferPlan?.rebufferMs ?: 5_000
        // Merge 13 (upstream 36228818b): the user-facing buffer engine / native-memory toggles drive
        // upstream's NuvioExoPlayerPerformanceHelper, but only when the user opted in and this is not a
        // live channel with its own F13 plan. Both default OFF, so the fork's heap-capped load control
        // below stays the default.
        val useUpstreamLoadControl = liveBufferPlan == null &&
            (playerSettings.bufferEngineEnabled || playerSettings.exoNativeMemoryEnabled)
        val loadControl = if (useUpstreamLoadControl) {
            NuvioExoPlayerPerformanceHelper.buildLoadControl(
                context,
                PlaybackBufferSettings(
                    enabled = playerSettings.bufferEngineEnabled,
                    minBufferMs = playerSettings.minBufferMs,
                    maxBufferMs = playerSettings.maxBufferMs,
                    bufferForPlaybackMs = playerSettings.bufferForPlaybackMs,
                    bufferForPlaybackAfterRebufferMs = playerSettings.bufferForPlaybackAfterRebufferMs,
                    backBufferDurationMs = playerSettings.backBufferDurationMs,
                    targetBufferSizeMb = playerSettings.targetBufferSizeMb,
                ),
            )
        } else DefaultLoadControl.Builder()
            .setTargetBufferBytes(playerTargetBufferBytes())
            // Pinned to media3 1.8.0's default, because the heap/4 byte cap above only bounds
            // memory while it holds: shouldContinueLoading keeps loading below minBufferMs
            // whenever `prioritizeTimeOverSizeThresholds || !targetBufferSizeReached`, so
            // flipping this to true would let a high-bitrate stream buffer straight past the
            // cap that field OOMs forced us onto.
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBufferDurationsMs(
                minBufferMs,
                maxBufferMs,
                bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs
            )
            .build()
        // Published so a reported live freeze carries the thresholds that were actually in
        // effect; a stall that never clears is only explained by these if the player needed
        // more buffered media to resume than a realtime source could produce.
        com.nuvio.app.core.analytics.LivePlaybackBufferProfile.current =
            com.nuvio.app.core.analytics.LivePlaybackBufferProfile.Values(
                minBufferMs = minBufferMs,
                maxBufferMs = maxBufferMs,
                bufferForPlaybackMs = bufferForPlaybackMs,
                bufferForPlaybackAfterRebufferMs = bufferForPlaybackAfterRebufferMs,
            )

        // Audio focus is handled by PlayerAudioFocus, so a denied request (e.g. during a call)
        // doesn't stop playback.
        val playerBuilder = ExoPlayer.Builder(context)
            .setAudioAttributes(playbackAudioAttributes, false)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)

        val player = if (useLibass) {
            // Set render scale before building the player
            val scaleValue = when (playerSettings.libassRenderScale) {
                "THREE_QUARTER" -> 0.75f
                "HALF" -> 0.5f
                "THIRD" -> 0.33f
                "QUARTER" -> 0.25f
                else -> 1.0f
            }
            com.nuvio.tv.libass.media.AssHandler.setRenderScale(scaleValue)
            playerBuilder.buildWithAssSupportCompat(
                context = context,
                dataSourceFactory = dataSourceFactory,
                extractorsFactory = extractorsFactory,
                renderersFactory = renderersFactory,
                allowLoadRetry = allowTransportRetry,
                audioDelayUsProvider = audioDelayUs::get,
                drmSessionManagerProvider = drmSessionManagerProvider,
            ).also { builtPlayer ->
                builtPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(
                    playerSettings.assSubtitleStyle.assScale.toFloat(),
                )
                // Apply video effects only when ASS track was detected as selected.
                // On first init videoEffectsNeeded is false. When onTracksChanged
                // detects a selected ASS track, it flips to true which triggers a
                // player rebuild via the remember key.
                if (videoEffectsNeeded) {
                    val effectiveMode = if (playerSettings.tunnelingEnabled) "OVERLAY" else playerSettings.libassRenderMode
                    if (effectiveMode != "OVERLAY") {
                        builtPlayer.getAssHandlerCompat()?.let { handler ->
                            builtPlayer.setVideoEffects(
                                listOf(com.nuvio.tv.libass.media.effect.AssVideoEffectAsync(handler))
                            )
                        }
                    }
                }
            }
        } else {
            val mediaSourceFactory = DefaultMediaSourceFactory(
                dataSourceFactory,
                extractorsFactory,
            ).withLinkRetry(allowTransportRetry).apply { drmSessionManagerProvider?.let(::setDrmSessionManagerProvider) }

            playerBuilder
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(AudioDelayMediaSourceFactory(mediaSourceFactory, audioDelayUs::get))
                .build()
        }

        player
    }

    // Decode-health telemetry feed (reporting only): counts sink/codec errors, underruns and drops for this player.
    val decodeHealth = remember(exoPlayer) { ExoDecodeHealth().also { exoPlayer.addAnalyticsListener(it) } }
    DisposableEffect(exoPlayer, decodeHealth) {
        onDispose { runCatching { exoPlayer.removeAnalyticsListener(decodeHealth) } }
    }

    val nowPlayingController = remember(context, exoPlayer) {
        AndroidPlayerNowPlayingController(
            context = context,
            controls = AndroidPlayerNowPlayingController.PlaybackControls(
                play = {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                },
                pause = exoPlayer::pause,
                seekTo = { positionMs -> exoPlayer.seekTo(positionMs.coerceAtLeast(0L)) },
                seekBy = { offsetMs ->
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                },
            ),
        )
    }

    fun dispatchExoPlayerSnapshot() {
        val snapshot = exoPlayer.snapshot(decodeHealth).withFractionResumeHold(fractionResume)
        latestOnSnapshot.value(snapshot)
        nowPlayingController.syncPlayback(snapshot)
    }

    fun releaseFractionResumeHold() {
        if (!fractionResume.isHolding) return
        fractionResume.fraction = null
        exoPlayer.playWhenReady = latestPlayWhenReady.value
        dispatchExoPlayerSnapshot()
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController.release() }
    }

    val audioFocus = remember(context, exoPlayer) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { exoPlayer.playWhenReady },
            pause = exoPlayer::pause,
            resume = exoPlayer::play,
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    LaunchedEffect(exoPlayer, resolvedMediaItem, initialPositionRequestKey, playbackResumeGeneration) {
        val mediaItem = attachedAddonSubtitleConfig?.let { config ->
            resolvedMediaItem.buildUpon().setSubtitleConfigurations(listOf(config)).build()
        } ?: resolvedMediaItem
        // Fork live-window start (LocalLiveWindowPolicy) wraps upstream's stall-resume start position.
        val requestedStartPositionMs = LocalLiveWindowPolicy.startPositionMs(
            startAtLiveWindowStart,
            stallSession.prepareStartPositionMs(fallbackStartPositionMs),
        )
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "prepare begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()} " +
                "mime=${mediaItem.localConfiguration?.mimeType ?: "auto"} " +
                "startPositionMs=${requestedStartPositionMs ?: 0L}",
        )
        // A Usenet engine link's startup is timed from here to its first frame.
        UsenetPlayback.markStartup(sourceUrl, "prepare")
        exoPlayer.setPlaybackMediaItem(mediaItem, requestedStartPositionMs)
        if (!stallSession.isReopening(fallbackStartPositionMs)) {
            initialPositionRequestKey?.let { key ->
                latestOnInitialPositionHandled.value(
                    key,
                    requestedStartPositionMs != null || fractionResume.isHolding,
                )
            }
        }
        if (fractionResume.isHolding) exoPlayer.playWhenReady = false
        exoPlayer.prepare()
    }

    val pendingSubtitleTrackIndex = remember { mutableListOf<Int>() }
    val pendingAudioTrackSelection = remember { mutableListOf<TrackSelectionSnapshot>() }
    var subtitleSelectionJob by remember { mutableStateOf<Job?>(null) }
    val isInPip = rememberIsInPictureInPicture()
    // Player size outside PiP, so PiP subtitles keep the full-screen size relative to the video.
    var playerSizeOutsidePip by remember { mutableStateOf(IntSize.Zero) }
    val pipVideoHeightPx by rememberUpdatedState(
        if (isInPip) displayedVideoHeightPx(playerSizeOutsidePip, exoPlayer.videoSize) ?: 0f else null,
    )

    val sidecarController = remember(exoPlayer, coroutineScope) {
        SidecarSubtitleController(
            scope = coroutineScope,
            getPlayer = { exoPlayer },
            getSubtitleDelayMs = { latestSubtitleDelayMs.value },
            getAudioDelayUs = audioDelayUs::get,
            presentCues = { cues -> subtitlePresenter.present(cues, sidecarControllerRef?.subtitleMimeType != MimeTypes.TEXT_SSA) },
        ).also { sidecarControllerRef = it }
    }

    val autoSyncCoordinator = rememberAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        player = exoPlayer,
        sidecar = sidecarController,
        playerSourceKey = playerSourceKey,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        useLibass = useLibass,
        preferredSubtitleLanguage = playerSettings.preferredSubtitleLanguage,
        onMimeTypeSelected = { selectedExternalSubtitleMimeType = it },
        onSubtitleDelayChanged = { subtitleDelayMs = it },
        mayProbeSource = autoSyncMayProbeSource,
    )

    // B279: the Compose screen's hold decision, ANDed in (see PlayerEngineController.setKeepAwakeAllowed).
    var keepAwakeAllowed by remember { mutableStateOf(true) }
    fun syncPlayerViewKeepScreenOn() {
        playerViewRef?.keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn(keepAwakeAllowed)
    }

    fun preserveAudioSelectionForReload(reason: String) {
        pendingAudioTrackSelection.clear()
        val selection = exoPlayer.captureSelectedTrack(C.TRACK_TYPE_AUDIO) ?: return
        pendingAudioTrackSelection.add(selection)
        Log.d(TAG, "$reason: preserving audio track index=${selection.index} id=${selection.id}")
    }

    // A Wi-Fi -> mobile data switch leaves this player's socket on the old network for good. The coordinator flushes
    // the shared playback OkHttp stack on a real switch: Media3's load retry then re-opens the read on the new network,
    // so the player itself has nothing more to do. A single-use link (no transport retry) is never cancelled.
    DisposableEffect(exoPlayer, allowTransportRetry) {
        val networkSwitch = AndroidPlaybackNetworkSwitch.coordinator(context)
            .register(singleUseLink = !allowTransportRetry) {}
        onDispose { networkSwitch.dispose() }
    }

    DisposableEffect(exoPlayer) {
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            exoPlayer.pause()
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            if (exoPlayer.isPlaying) {
                exoPlayer.pause()
            } else {
                if (exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    exoPlayer.seekTo(0L)
                }
                exoPlayer.play()
            }
        }

        fun reportPlayerError(error: PlaybackException) {
            if (
                allowDecoderFallback &&
                playerSettings.decoderPriority == DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON &&
                effectiveDecoderPriority != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER &&
                error.isDecoderFailure()
            ) {
                Log.w(
                    TAG,
                    "Decoder failure (${error.errorCodeName}); retrying with app decoders",
                    error,
                )
                fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                decoderPriorityOverride = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                latestOnError.value(null, false)
                return
            }
            latestOnError.value(
                withFailureHint(runBlocking { error.toDisplayMessage() }, error.failureHint()),
                error.isLinkAuthFailure(),
            )
        }

        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                syncPlayerViewKeepScreenOn()
                // The viewer of a pause buffer is not at the live edge: falling behind the window means
                // "back to its start", not "rejoin live" (and not a mime probe of a local file).
                if (LocalLiveWindowPolicy.restartsAtWindowStart(startAtLiveWindowStart, error.errorCode)) {
                    exoPlayer.seekTo(0L)
                    exoPlayer.prepare()
                    return
                }
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "error attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName ?: "none"} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "message=${diagnosticPlayerMessage(error.message)} " +
                        "causeChain=${diagnosticThrowableChain(error)}",
                    error,
                )

                // 12-18: a page instead of media answers the same on every request: no stall reopen, no mime
                // probe (both would fetch the same page again). Report it now, with Retry.
                if (error.isNotMediaAnswer()) {
                    reportPlayerError(error)
                    return
                }

                val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val durationMs = exoPlayer.duration.coerceAtLeast(0L)
                // A single-use link (Stalker create_link) is spent: reopening the same URL at the stalled
                // position would only spend another request on a 401. Its recovery is the fresh mint.
                if (
                    allowTransportRetry &&
                    stallSession.onFailure(
                        failure = error.toPlaybackSourceFailure(),
                        positionMs = positionMs,
                        durationMs = durationMs,
                    )
                ) {
                    val resumeMs = stallSession.prepareStartPositionMs()
                    Log.w(TAG, "Playback stalled at ${resumeMs}ms. Reopening at that position.")
                    Log.i(
                        PLAYER_DIAGNOSTIC_TAG,
                        "stall resume positionMs=$resumeMs durationMs=$durationMs",
                    )
                    preserveAudioSelectionForReload("stall resume")
                    playbackResumeGeneration = stallSession.resumeGeneration
                    latestOnError.value(null, false)
                    return
                }

                val isSourceError = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                        error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true

                if (isSourceError && !stallSession.probeAttempted) {
                    stallSession.markMimeProbe()
                    coroutineScope.launch {
                        val probedMime = withContext(Dispatchers.IO) {
                            probeMimeType(sourceUrl, sanitizedSourceHeaders)
                        }
                        // The probe can come back empty — the panel refuses a second request, or on
                        // Stalker the single-use create_link token was already spent by the attempt
                        // that just failed. Retry as HLS anyway: a source that doesn't hand back
                        // real MPEG-TS on a `.ts` path is redirecting to an m3u8.
                        val retryMime = probedMime ?: MimeTypes.APPLICATION_M3U8
                        // Only a probed type is a fact; the blind guess doesn't earn a memory.
                        if (probedMime != null) rememberContainerMimeType(sourceUrl, probedMime)
                        Log.d(
                            TAG,
                            "Playback failed with source error. Retrying as $retryMime " +
                                "(probed=${probedMime ?: "none"})...",
                        )
                        resolvedMediaItem = MediaItem.Builder()
                            .setUri(sourceUrl)
                            .setMimeType(retryMime)
                            .setMediaId(sourceUrl)
                            .apply {
                                val subtitleConfigs = externalSubtitles.mapNotNull { subtitle ->
                                    // Upstream dropped the blocking header probe (subtitle formats now resolve off Main);
                                    // the retry uses the same URL-derived type as the primary path.
                                    val mimeType = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)
                                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
                                        .setMimeType(mimeType)
                                        .setLanguage(subtitle.language)
                                        .setLabel(subtitle.name ?: subtitle.language)
                                        .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                                        .build()
                                }
                                if (subtitleConfigs.isNotEmpty()) {
                                    setSubtitleConfigurations(subtitleConfigs)
                                }
                            }
                            .build()
                        // A retry that also fails re-enters here with probeAttempted set, and the
                        // error is reported then.
                        latestOnError.value(null, false)
                    }
                    return
                }

                reportPlayerError(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN($playbackState)"
                }
                Log.d(TAG, "onPlaybackStateChanged: $stateName")
                if (playbackState == Player.STATE_READY) UsenetPlayback.markStartup(sourceUrl, "player_ready")
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "state=$stateName attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)} " +
                        "bufferedMs=${exoPlayer.bufferedPosition.coerceAtLeast(0L)} " +
                        "durationMs=${exoPlayer.duration.coerceAtLeast(0L)} " +
                        "bufferedPercent=${BufferedPercent.of(exoPlayer.bufferedPosition, exoPlayer.duration)} playWhenReady=${exoPlayer.playWhenReady} " +
                        "terminalError=${exoPlayer.playerError?.errorCodeName ?: "none"}",
                )
                if (playbackState == Player.STATE_READY && fractionResume.isHolding) {
                    val awaitsVideoFrame = fractionResume.seekIssued &&
                        exoPlayer.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
                    if (!awaitsVideoFrame) releaseFractionResumeHold()
                }
                if (playbackState == Player.STATE_READY) {
                    fallbackStartPositionMs = null
                    stallSession.onReady()
                    latestOnError.value(null, false)
                    exoPlayer.logCurrentTracks("STATE_READY")
                }
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) audioFocus.request()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "isPlaying=$isPlaying attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                syncPlayerViewKeepScreenOn()
                dispatchExoPlayerSnapshot()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val fraction = fractionResume.fraction ?: return
                if (fractionResume.seekIssued) return
                val durationMs = exoPlayer.duration
                if (durationMs <= 0L) return
                if (exoPlayer.isCurrentMediaItemSeekable) {
                    fractionResume.seekIssued = true
                    exoPlayer.seekTo((durationMs.toDouble() * fraction.toDouble()).toLong())
                } else {
                    releaseFractionResumeHold()
                }
            }

            override fun onRenderedFirstFrame() {
                if (fractionResume.seekIssued) releaseFractionResumeHold()
                Log.i(
                    PLAYER_DIAGNOSTIC_TAG,
                    "firstFrame attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                        "positionMs=${exoPlayer.currentPosition.coerceAtLeast(0L)}",
                )
                // The frame is on screen: a Usenet release's startup ends here, before it reports playing.
                UsenetPlayback.onFirstFrame(sourceUrl)
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                dispatchExoPlayerSnapshot()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                latestOnSnapshot.value(exoPlayer.snapshot(decodeHealth).withFractionResumeHold(fractionResume))
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspectRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
                }
                playerViewRef?.post {
                    playerViewRef?.syncLibassOverlayGeometry()
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                Log.d(TAG, "onTracksChanged: ${tracks.groups.size} groups total")
                val selectedTextTrackKey = selectedTextTrackKey(tracks)
                if (selectedTextTrackKey != lastSelectedTextTrackKey) {
                    lastSelectedTextTrackKey = selectedTextTrackKey
                    builtInRtlSession.reset()
                }
                if (!tracks.isEmpty) UsenetPlayback.markStartup(sourceUrl, "tracks_known")
                exoPlayer.logCurrentTracks("onTracksChanged")
                pendingAudioTrackSelection.firstOrNull()?.let { selection ->
                    if (tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                        pendingAudioTrackSelection.clear()
                        val restored = exoPlayer.restoreTrackSelection(selection)
                        Log.d(TAG, "onTracksChanged: restored pending audio selection=$restored")
                    }
                }
                if (pendingSubtitleTrackIndex.isNotEmpty() && tracks.groups.isNotEmpty()) {
                    val idx = pendingSubtitleTrackIndex.removeAt(0)
                    Log.d(TAG, "onTracksChanged: applying pending subtitle selection index=$idx")
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, idx < 0)
                        .build()
                    if (idx >= 0) {
                        exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, idx)
                    }
                }
                // Trigger player rebuild with video effects when ASS track becomes selected
                // and render mode is VIDEO_EFFECT.
                if (!videoEffectsNeeded && useLibass && libassRenderMode != "OVERLAY") {
                    val hasSelectedAss = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_TEXT &&
                            (0 until group.length).any { i ->
                                group.isTrackSelected(i) && group.getTrackFormat(i).isAssSubtitleFormat()
                            }
                    }
                    val hasDvVideo = tracks.groups.any { group ->
                        group.isSelected && group.type == C.TRACK_TYPE_VIDEO &&
                            (0 until group.length).any { i ->
                                group.getTrackFormat(i).sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                            }
                    }
                    if (hasSelectedAss && !hasDvVideo) {
                        Log.d(TAG, "onTracksChanged: ASS track selected, triggering video effect rebuild")
                        // Save current subtitle selection to restore after rebuild.
                        // Find the selected text track index in the current tracks.
                        var selectedSubIdx = -1
                        var textIdx = 0
                        for (group in tracks.groups) {
                            if (group.type != C.TRACK_TYPE_TEXT) continue
                            for (i in 0 until group.length) {
                                if (group.isTrackSelected(i)) {
                                    selectedSubIdx = textIdx
                                }
                                textIdx++
                            }
                        }
                        if (selectedSubIdx >= 0) {
                            pendingSubtitleTrackIndex.clear()
                            pendingSubtitleTrackIndex.add(selectedSubIdx)
                        }
                        fallbackStartPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        videoEffectsNeeded = true
                    }
                }
                dispatchExoPlayerSnapshot()
            }

        }
        exoPlayer.addListener(listener)
        val usenetStartupListener = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                UsenetPlayback.markStartup(sourceUrl, "decoder_ready")
                UsenetPlayback.markStartupValue(sourceUrl, "decoder_init_duration", initializationDurationMs)
            }
        }
        exoPlayer.addAnalyticsListener(usenetStartupListener)
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            exoPlayer.removeListener(listener)
            exoPlayer.removeAnalyticsListener(usenetStartupListener)
            playerViewRef?.keepScreenOn = false
            subtitleSelectionJob?.cancel()
            sidecarController.stopSidecarAddonSubtitle(clearView = true)
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> exoPlayer.playWhenReady =
                    latestPlayWhenReady.value && !fractionResume.isHolding
                Lifecycle.Event.ON_STOP -> {
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController.isActive
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        exoPlayer.pause()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerViewRef?.releaseLibassOverlay()
            // The release runs on Main (ExoPlayer's rule), so its duration is the stall the viewer's UI takes.
            val exoReleaseStartedAtMs = SystemClock.elapsedRealtime()
            var exoReleaseError: Throwable? = null
            try { exoPlayer.releaseWithAssSupportCompat() } catch (t: Throwable) { exoReleaseError = t }
            runCatching {
                com.nuvio.app.core.telemetry.api.TelemetryAccess.current().recordPlayback(
                    com.nuvio.app.core.telemetry.api.PlaybackSignal.Teardown(
                        com.nuvio.app.core.telemetry.api.PlaybackEngine.MEDIA3,
                        SystemClock.elapsedRealtime() - exoReleaseStartedAtMs,
                        failed = exoReleaseError != null,
                    ),
                )
            }
            exoReleaseError?.let { throw it } // recorded, then the original behaviour: a failing release still surfaces
            if (VodCache.playheadBytesProvider != null) {
                VodCache.playheadBytesProvider = null
            }
            VodCache.evictCachedSession()
        }
    }

    DisposableEffect(exoPlayer, playerSettings.vodCacheEnabled) {
        if (!playerSettings.vodCacheEnabled) {
            return@DisposableEffect onDispose { }
        }
        val provider = {
            val duration = exoPlayer.duration
            val position = exoPlayer.currentPosition
            val bitrate = exoPlayer.videoFormat?.bitrate ?: 0
            if (duration > 0L && position > 0L && bitrate > 0) {
                position * bitrate.toLong() / 8_000L
            } else {
                0L
            }
        }
        VodCache.playheadBytesProvider = provider
        onDispose {
            if (VodCache.playheadBytesProvider === provider) {
                VodCache.playheadBytesProvider = null
            }
        }
    }

    LaunchedEffect(exoPlayer, playWhenReady) {
        exoPlayer.playWhenReady = latestPlayWhenReady.value && !fractionResume.isHolding
        syncPlayerViewKeepScreenOn()
        dispatchExoPlayerSnapshot()
    }

    val latestChapterSourceUrl = rememberUpdatedState(sourceUrl)
    val latestChapterSourceHeaders = rememberUpdatedState(sanitizedSourceHeaders)
    LaunchedEffect(exoPlayer) {
        onControllerReady(
            autoSyncCoordinator.wrap(object : PlayerEngineController { // AutoSync hook
                override val playbackEngine = AndroidPlaybackEngine.ExoPlayer

                private val audioTrackCache = AudioTrackCache()

                override fun play() {
                    exoPlayer.playWhenReady = true
                    exoPlayer.play()
                }

                override val readsChaptersFromFile: Boolean get() = true

                // Media3's Matroska extractor skips chapters, so they are read from the file, as in
                // NuvioTV: when the chapter UI or skip intro needs them, and only for Matroska/WebM,
                // which spares MP4 and HLS the extra request.
                override suspend fun getChapters(): List<PlayerChapter> {
                    val settings = PlayerSettingsRepository.uiState.value
                    val read = shouldReadExoChapters(
                        chaptersEnabled = settings.androidExoChaptersEnabled,
                        skipIntroEnabled = settings.skipIntroEnabled,
                        containerMimeType = exoPlayer.videoFormat?.containerMimeType,
                    )
                    if (!read) return emptyList()
                    return MatroskaChapterLoader.load(latestChapterSourceUrl.value, latestChapterSourceHeaders.value)
                }

                override fun pause() {
                    exoPlayer.pause()
                }

                override fun setKeepAwakeAllowed(allowed: Boolean) {
                    keepAwakeAllowed = allowed
                    syncPlayerViewKeepScreenOn()
                }

                override fun seekTo(positionMs: Long) {
                    exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
                }

                override fun seekBy(offsetMs: Long) {
                    exoPlayer.seekTo((exoPlayer.currentPosition + offsetMs).coerceAtLeast(0L))
                }

                override fun retry() {
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                }

                override fun getStreamInfo(): PlayerStreamInfo = runCatching {
                    val video = exoPlayer.videoFormat
                    val audio = exoPlayer.audioFormat
                    PlayerStreamInfo(
                        videoCodec = video?.displayCodecName(),
                        videoWidth = video?.width?.takeIf { it > 0 },
                        videoHeight = video?.height?.takeIf { it > 0 },
                        videoFrameRate = video?.frameRate?.takeIf { it > 0f },
                        videoBitrate = video?.bitrate?.takeIf { it > 0 },
                        audioCodec = audio?.displayCodecName(),
                        audioChannelCount = audio?.channelCount?.takeIf { it > 0 },
                        audioSampleRate = audio?.sampleRate?.takeIf { it > 0 },
                        audioBitrate = audio?.bitrate?.takeIf { it > 0 },
                        playerEngine = ENGINE_LABEL_EXOPLAYER,
                        hdr = video?.colorInfo?.colorTransfer?.let { it == C.COLOR_TRANSFER_ST2084 || it == C.COLOR_TRANSFER_HLG },
                        decodeMode = decodeHealth.videoDecodeMode,
                        // Format.NO_VALUE (-1) when the stream did not declare it (most live MPEG-TS): unknown.
                        videoReorderDepth = video?.maxNumReorderSamples?.takeIf { it >= 0 },
                    )
                }.getOrElse {
                    Log.w(TAG, "Failed to read ExoPlayer stream info: ${it.message}")
                    PlayerStreamInfo(playerEngine = ENGINE_LABEL_EXOPLAYER)
                }

                override fun setPlaybackSpeed(speed: Float) {
                    exoPlayer.setPlaybackSpeed(speed)
                }

                override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                    nowPlayingController.updateMetadata(info)
                }

                override fun clearNowPlayingInfo() {
                    nowPlayingController.clear()
                }

                override fun getAudioTracks(): List<AudioTrack> =
                    audioTrackCache.tracks(exoPlayer, context)

                override suspend fun getMediaInfo(): PlayerMediaInfo {
                    val video = exoPlayer.videoFormat
                    val audio = exoPlayer.audioFormat
                    return PlayerMediaInfo(
                        videoCodec = exoVideoCodec(video),
                        videoWidth = video?.width?.takeIf { it > 0 },
                        videoHeight = video?.height?.takeIf { it > 0 },
                        videoFrameRate = video?.frameRate?.takeIf { it > 0f },
                        videoBitrate = video?.bitrate?.takeIf { it > 0 },
                        audioCodec = audio?.displayCodecName(),
                        audioChannels = audio?.channelCount?.takeIf { it > 0 },
                        audioSampleRate = audio?.sampleRate?.takeIf { it > 0 },
                        audioProfiles = exoAudioProfiles(audio),
                        hdr = video?.hdrFormats().orEmpty(),
                        bitDepth = video?.exoBitDepth(),
                    )
                }

                override fun getSubtitleTracks(): List<SubtitleTrack> {
                    val tracks = exoPlayer.extractSubtitleTracks(context)
                    Log.d(TAG, "getSubtitleTracks: found ${tracks.size} tracks")
                    tracks.forEach { t ->
                        Log.d(TAG, "  track idx=${t.index} id=${t.id} label='${t.label}' lang=${t.language} selected=${t.isSelected}")
                    }
                    return tracks
                }

                override fun selectAudioTrack(index: Int) {
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_AUDIO, index)
                }

                override fun applyAudioLanguagePreferences(languages: List<String>) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguages(*languages.toTypedArray())
                        .build()
                }

                override fun selectSubtitleTrack(index: Int) {
                    Log.d(TAG, "selectSubtitleTrack: index=$index")
                    builtInRtlSession.reset()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    if (index < 0) {
                        Log.d(TAG, "selectSubtitleTrack: disabling text tracks")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        return
                    }
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                    exoPlayer.selectTrackByIndex(C.TRACK_TYPE_TEXT, index)
                    Log.d(TAG, "selectSubtitleTrack: after selection, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                    exoPlayer.logCurrentTracks("after selectSubtitleTrack")
                }

                override fun setSubtitleUri(url: String) {
                    Log.d(TAG, "setSubtitleUri: url=${LogRedaction.url(url)}")
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    // UX: a text add-on subtitle is attached as a sidecar (cues fetched and rendered on their
                    // own) so picking one never re-prepares the stream, which would stall and rebuffer it.
                    // The subtitle's own headers only: the stream's cookies/tokens never go to the subtitle host.
                    if (sidecarController.canAttachAddonSubtitleViaLibass(url, useLibass)) {
                        Log.d(TAG, "setSubtitleUri: using libass external track for url=${LogRedaction.url(url)}")
                        sidecarController.stopSidecarAddonSubtitle(clearView = true)
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        if (sidecarController.startLibassAddonSubtitle(url = url, headers = headers)) {
                            attachedAddonSubtitleConfig = null
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    if (sidecarController.canAttachAddonSubtitleViaSidecar(url, useLibass)) {
                        Log.d(TAG, "setSubtitleUri: using buffer-preserving sidecar for url=${LogRedaction.url(url)}")
                        val headers = externalSubtitles.firstOrNull { it.url == url }?.headers.orEmpty()
                        val attached = sidecarController.startSidecarAddonSubtitle(
                            url = url,
                            headers = headers,
                            useLibass = useLibass,
                        )
                        if (attached) {
                            attachedAddonSubtitleConfig = null
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                            return
                        }
                    }
                    // This subtitle takes the player path (e.g. ASS with libass). A sidecar left over from the
                    // previous pick would keep painting its cues underneath it, so stop it first.
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    subtitleSelectionJob = coroutineScope.launch {
                        val currentPosition = exoPlayer.currentPosition
                        val wasPlaying = exoPlayer.isPlaying
                        val currentMediaItem = exoPlayer.currentMediaItem ?: run {
                            Log.e(TAG, "setSubtitleUri: currentMediaItem is null, aborting")
                            return@launch
                        }
                        preserveAudioSelectionForReload("setSubtitleUri")
                        val resolvedMime = PlayerSubtitleUtils.mimeTypeFromUrl(url)
                        selectedExternalSubtitleMimeType = resolvedMime
                        Log.d(TAG, "setSubtitleUri: currentPosition=$currentPosition, wasPlaying=$wasPlaying")
                        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(markedSubtitleUri(url))
                            .setId(addonSubtitleTrackId(url))
                            .setMimeType(resolvedMime)
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(
                            TAG,
                            "setSubtitleUri: subtitleConfig built, uri=${LogRedaction.url(subtitleConfig.uri.toString())}, mime=${subtitleConfig.mimeType}, selectionFlags=${subtitleConfig.selectionFlags}"
                        )
                        attachedAddonSubtitleConfig = subtitleConfig
                        val newMediaItem = currentMediaItem.buildUpon()
                            .setSubtitleConfigurations(listOf(subtitleConfig))
                            .build()
                        Log.d(TAG, "setSubtitleUri: newMediaItem subtitleConfigs count=${newMediaItem.localConfiguration?.subtitleConfigurations?.size}")
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setPreferredTextRoleFlags(C.ROLE_FLAG_SUBTITLE)
                            .build()
                        Log.d(TAG, "setSubtitleUri: track params set before prepare, textDisabled=${exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
                        exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = wasPlaying
                        Log.d(TAG, "setSubtitleUri: prepare() called, waiting for STATE_READY")
                    }
                }

                override fun clearExternalSubtitle() {
                    Log.d(TAG, "clearExternalSubtitle called")
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    selectedExternalSubtitleMimeType = null
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.isPlaying
                    val currentMediaItem = exoPlayer.currentMediaItem ?: return
                    preserveAudioSelectionForReload("clearExternalSubtitle")
                    val newMediaItem = currentMediaItem.buildUpon()
                        .setSubtitleConfigurations(emptyList())
                        .build()
                    exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = wasPlaying
                    Log.d(TAG, "clearExternalSubtitle: done, position=$currentPosition")
                }

                override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                    Log.d(TAG, "clearExternalSubtitleAndSelect: trackIndex=$trackIndex")
                    builtInRtlSession.reset()
                    subtitleSelectionJob?.cancel()
                    sidecarController.stopSidecarAddonSubtitle(clearView = true)
                    selectedExternalSubtitleMimeType = null
                    pendingSubtitleTrackIndex.clear()
                    pendingSubtitleTrackIndex.add(trackIndex)
                    attachedAddonSubtitleConfig = null
                    val currentPosition = exoPlayer.currentPosition
                    val wasPlaying = exoPlayer.isPlaying
                    val currentMediaItem = exoPlayer.currentMediaItem ?: return
                    preserveAudioSelectionForReload("clearExternalSubtitleAndSelect")
                    val newMediaItem = currentMediaItem.buildUpon()
                        .setSubtitleConfigurations(emptyList())
                        .build()
                    exoPlayer.setPlaybackMediaItem(newMediaItem, currentPosition)
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = wasPlaying
                    Log.d(TAG, "clearExternalSubtitleAndSelect: done, pending=$trackIndex position=$currentPosition")
                }

                override fun applySubtitleStyle(style: SubtitleStyleState) {
                    currentSubtitleStyle = style
                    exoPlayer.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
                    playerViewRef?.subtitleView?.setCues(subtitlePresenter.refresh())
                    playerViewRef?.applySubtitleStyle(style, pipVideoHeightPx)
                }

                override fun setSubtitleDelayMs(delayMs: Int) {
                    subtitleDelayMs = delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)
                    exoPlayer.getAssHandlerCompat()?.let {
                        it.subtitleDelayUs = subtitleDelayMs.toLong() * 1000L
                    }
                }

                override val rendersAssNatively: Boolean
                    get() = exoPlayer.getAssHandlerCompat() != null

                override val supportsAudioDelay = true

                override fun setAudioDelayMs(delayMs: Int) {
                    val delayUs = delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS).toLong() * 1000L
                    audioDelayUs.set(delayUs)
                    exoPlayer.getAssHandlerCompat()?.audioDelayUs = delayUs
                }

                override val supportsAudioAmplification = true

                override fun setAudioAmplificationDb(db: Int) {
                    audioAmplificationDb.set(db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB))
                }

                override fun isCenterMixActive(): Boolean =
                    ffmpegAudioRenderer.get()?.isCenterMixActive() == true

                override fun setCenterMixLevelDb(db: Int) {
                    val clamped = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
                    centerMixLevelDb.set(clamped)
                    ffmpegAudioRenderer.get()?.setCenterMixLevelDb(clamped)
                }

                override val supportsNightMode = true

                override fun setNightMode(mode: NightMode) {
                    nightMode.set(mode)
                }
            }),
        )
    }

    LaunchedEffect(exoPlayer) {
        while (isActive) {
            dispatchExoPlayerSnapshot()
            delay(250L)
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = useNativeController
                    layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    player = exoPlayer
                    keepScreenOn = exoPlayer.shouldKeepPlayerScreenOn(keepAwakeAllowed)
                    this.resizeMode = resizeMode.toExoResizeMode()
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    playerViewRef = this
                    sidecarController.bindSubtitleView(this.subtitleView)
                    subtitleView?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            context.findActivity()?.isInPictureInPictureMode == true
                        val size = IntSize(
                            view.width - view.paddingLeft - view.paddingRight,
                            view.height - view.paddingTop - view.paddingBottom,
                        )
                        if (!inPip && size.width > 0 && size.height > 0) playerSizeOutsidePip = size
                    }
                    syncLibassOverlay(
                        player = exoPlayer,
                        enabled = useLibass,
                        renderMode = libassRenderMode,
                        tunnelingEnabled = playerSettings.tunnelingEnabled,
                    )
                    if (subtitleStyleGuard.shouldApply(this, currentSubtitleStyle, pipVideoHeightPx)) {
                        applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                    }
                }
            },
            update = { playerView ->
                playerView.player = exoPlayer
                playerView.useController = useNativeController
                playerView.resizeMode = resizeMode.toExoResizeMode()
                playerViewRef = playerView
                sidecarController.bindSubtitleView(playerView.subtitleView)
                syncPlayerViewKeepScreenOn()
                playerView.syncLibassOverlay(
                    player = exoPlayer,
                    enabled = useLibass,
                    renderMode = libassRenderMode,
                    tunnelingEnabled = playerSettings.tunnelingEnabled,
                )
                if (subtitleStyleGuard.shouldApply(playerView, currentSubtitleStyle, pipVideoHeightPx)) {
                    playerView.applySubtitleStyle(currentSubtitleStyle, pipVideoHeightPx)
                }
                playerView.applyVideoZoom(videoZoom)
            },
        )
        StyledSubtitleOverlay(subtitlePresenter.cues, currentSubtitleStyle)
    }
}

@Composable
private fun LibmpvPlayerSurface(
    sourceUrl: String,
    /** [com.nuvio.app.features.autosync.AutoSyncSourcePolicy.mayProbe]: false = AutoSync never reads [sourceUrl]. */
    autoSyncMayProbeSource: Boolean,
    sourceAudioUrl: String?,
    sourceHeaders: Map<String, String>,
    clearKeys: String?,
    externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
    isLiveStream: Boolean,
    /** Resume target, delivered as mpv's load-time `start=` ([MpvStartPosition]), not a later seek. */
    initialPositionMs: Long?,
    initialPositionRequestKey: String?,
    onInitialPositionHandled: (key: String, handled: Boolean) -> Unit,
    modifier: Modifier,
    playWhenReady: Boolean,
    resizeMode: PlayerResizeMode,
    videoZoom: VideoZoom,
    liveBufferPlan: LiveBufferPlan?,
    /** mpv `stream-lavf-o` for this source, from [LiveLinkReconnectPolicy]; set before each `loadfile`. */
    streamLavfOptions: String,
    /** A spent-after-first-open link: never re-opened on a network switch ([PlaybackNetworkSwitchPolicy]). */
    singleUseLink: Boolean,
    /** Already resolved by [LiveVideoOutputPolicy]: gpu on the live path, else the user's renderer. */
    videoOutput: String,
    hardwareDecodingEnabled: Boolean,
    yuv420pEnabled: Boolean,
    preferredSubtitleLanguage: String?,
    /** Percent-only resume (no position known yet), used when [initialPositionMs] is absent. */
    startFraction: Float?,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSnapshot = rememberUpdatedState(onSnapshot)
    val latestOnError = rememberUpdatedState(onError)
    val latestPlayWhenReady = rememberUpdatedState(playWhenReady)
    val latestInitialPositionMs = rememberUpdatedState(initialPositionMs)
    val latestInitialPositionRequestKey = rememberUpdatedState(initialPositionRequestKey)
    val latestOnInitialPositionHandled = rememberUpdatedState(onInitialPositionHandled)
    val coroutineScope = rememberCoroutineScope()
    val playbackDiagnostics = remember { PlaybackDiagnostics() }
    val sanitizedSourceHeaders = remember(sourceHeaders) {
        sanitizePlaybackHeaders(sourceHeaders)
    }
    var playerViewRef by remember { mutableStateOf<NuvioLibmpvView?>(null) }
    val autoSyncCoordinator = rememberLibmpvAutoSyncCoordinator( // AutoSync hook
        scope = coroutineScope,
        sourceUrl = sourceUrl,
        sourceHeaders = sanitizedSourceHeaders,
        externalSubtitles = externalSubtitles,
        preferredSubtitleLanguage = preferredSubtitleLanguage,
        mayProbeSource = autoSyncMayProbeSource,
        getMpvHost = { playerViewRef },
        onSubtitleDelayChanged = { delayMs -> playerViewRef?.setSubtitleDelayMs(delayMs) },
    )
    val nowPlayingController = remember(context, playerViewRef) {
        playerViewRef?.let { view ->
            AndroidPlayerNowPlayingController(
                context = context,
                controls = AndroidPlayerNowPlayingController.PlaybackControls(
                    play = { view.setPaused(false) },
                    pause = { view.setPaused(true) },
                    seekTo = { positionMs -> view.seekToMs(positionMs) },
                    seekBy = { offsetMs -> view.seekByMs(offsetMs) },
                ),
            )
        }
    }

    DisposableEffect(nowPlayingController) {
        onDispose { nowPlayingController?.release() }
    }

    val mpvPaused = remember { AtomicBoolean(true) }
    // Upstream libmpv startup watchdog (3a1a42a94) + 403/428 agent retry (d45916e1b): shared per-view state.
    val isForeground = remember { AtomicBoolean(true) }
    val latestSourceUrl = rememberUpdatedState(sourceUrl)
    val errorLog = remember(playerViewRef) { MpvErrorLog() }
    val startupErrorReported = remember(playerViewRef) { AtomicBoolean(false) }
    val audioFocus = remember(context) {
        PlayerAudioFocus(
            context = context,
            playWhenReady = { !mpvPaused.get() },
            pause = { playerViewRef?.setPaused(true) },
            resume = { playerViewRef?.setPaused(false) },
        )
    }

    DisposableEffect(audioFocus) {
        onDispose { audioFocus.abandon() }
    }

    DisposableEffect(lifecycleOwner, nowPlayingController) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            val view = playerViewRef ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isForeground.set(true)
                    view.setPaused(!latestPlayWhenReady.value)
                }
                Lifecycle.Event.ON_STOP -> {
                    isForeground.set(false)
                    val isInPictureInPicture =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity?.isInPictureInPictureMode == true
                    val isFinishing = activity?.isFinishing == true
                    val hasActiveNowPlayingSession = nowPlayingController?.isActive == true
                    if ((!isInPictureInPicture && !hasActiveNowPlayingSession) || isFinishing) {
                        view.setPaused(true)
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(playerViewRef, nowPlayingController) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        fun dispatchSnapshot(updateKeepScreenOn: Boolean = false) {
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val snapshot = view.snapshot()
                latestOnSnapshot.value(snapshot)
                nowPlayingController?.syncPlayback(snapshot)
                if (updateKeepScreenOn) {
                    view.keepScreenOn = view.shouldKeepScreenOn()
                }
            }
        }
        val observer = object : MPV.EventObserver {
            override fun eventProperty(property: String) {
                if (property == "sub-text" || property == "sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Long) {
                if (property == "sid") view.updateStyledSubtitle()
                if (property == "cache-buffering-state") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
            }
            override fun eventProperty(property: String, value: Boolean) {
                if (property == "eof-reached" && value) {
                    Log.w(
                        PLAYER_DIAGNOSTIC_TAG,
                        "mpv_property=eof-reached value=true attempt=${playbackDiagnostics.attempt} " +
                            "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                    )
                }
                if (property == "pause") {
                    mpvPaused.set(value)
                    if (!value) coroutineScope.launch(Dispatchers.Main.immediate) { audioFocus.request() }
                }
                if (property == "eof-reached" || property == "pause" || property == "paused-for-cache" || property == "seeking") {
                    dispatchSnapshot(updateKeepScreenOn = true)
                }
            }
            override fun eventProperty(property: String, value: String) {
                if (property == "sub-text" || property == "sid") view.updateStyledSubtitle()
            }
            override fun eventProperty(property: String, value: Double) {
                if (property == "duration" || property == "time-pos" || property == "speed") {
                    dispatchSnapshot()
                }
            }
            override fun eventProperty(property: String, value: MPVNode) {
                if (property == "track-list") {
                    view.updateStyledSubtitle()
                    dispatchSnapshot()
                }
            }
            override fun event(eventId: Int, data: MPVNode) {
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        view.onFileStarted()
                        view.noteNativePlayerCrashContext(starting = true)
                        errorLog.clear()
                        startupErrorReported.set(false)
                        Log.i(
                            PLAYER_DIAGNOSTIC_TAG,
                            "mpv_event=START_FILE attempt=${playbackDiagnostics.attempt} " +
                                "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                        )
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            latestOnError.value(null)
                            val snapshot = PlayerPlaybackSnapshot()
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED,
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) {
                            view.endLiveOpenLogWindow()
                            view.onFileLoaded()
                            view.attachStartupSubtitles()
                        }
                        view.noteNativePlayerCrashContext(starting = false)
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            latestOnError.value(null)
                            val snapshot = view.snapshot()
                            Log.i(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=${if (eventId == MPV.mpvEvent.MPV_EVENT_FILE_LOADED) "FILE_LOADED" else "PLAYBACK_RESTART"} " +
                                    "attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs}",
                            )
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        view.endLiveOpenLogWindow()
                        val endReason = data.nodeString("reason")
                        val fileError = data.nodeString("file_error")
                        val endFileJson = data.toJson()
                        // Read now: a retry's START_FILE clears the log before the launched block runs.
                        val capturedLogLine = errorLog.logLine()
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            // Upstream 403/428 agent retry (VOD only; fork-guarded by UserAgentFallbackPolicy):
                            // a retried open must not publish this ended snapshot or an error.
                            if (!isLiveStream && endReason.equals("error", ignoreCase = true)) {
                                val retried = view.tryRetryWithFallbackUserAgent(
                                    httpStatus = mpvHttpStatusCode(capturedLogLine),
                                    playWhenReady = latestPlayWhenReady.value,
                                    resumePositionMs = view.snapshot().positionMs,
                                )
                                if (retried) {
                                    startupErrorReported.set(false)
                                    return@launch
                                }
                                // The startup watchdog may already have reported this open.
                                if (!startupErrorReported.compareAndSet(false, true)) return@launch
                            }
                            val snapshot = LivePlaybackStartupPolicy.endFileSnapshot(
                                view.snapshot(), data.nodeString("reason"), isLiveStream,
                            )
                            Log.w(
                                PLAYER_DIAGNOSTIC_TAG,
                                "mpv_event=END_FILE attempt=${playbackDiagnostics.attempt} " +
                                    "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)} " +
                                    "positionMs=${snapshot.positionMs} bufferedMs=${snapshot.bufferedPositionMs} " +
                                    "durationMs=${snapshot.durationMs} eof=${snapshot.isEnded} " +
                                    "data=${diagnosticPlayerMessage(endFileJson)}",
                            )
                            // A live open the provider refused with a status (456 firewall, 458/509 connection cap,
                            // 5xx): say so BEFORE the ended snapshot, so the screen classifies it (reason line, the
                            // bounded open retry) instead of reading a silent end. Without a status, live keeps its own
                            // END_FILE recovery below.
                            val liveLogLine = if (isLiveStream) errorLog.logLine() else null
                            val liveHttpCode = mpvLiveEndFileHttpStatus(
                                isLiveStream, LivePlaybackStartupPolicy.hasStarted(snapshot), endReason, liveLogLine,
                            )
                            // F-2: a refused or unresolvable host names its cause too, so it is reported the same way.
                            val liveNetworkCause = mpvLiveEndFileNamesNetworkCause(
                                isLiveStream, LivePlaybackStartupPolicy.hasStarted(snapshot), endReason, liveLogLine,
                            )
                            if (liveHttpCode != null || liveNetworkCause) {
                                latestOnError.value(
                                    mpvErrorMessage(
                                        fileError = fileError,
                                        logLine = liveLogLine,
                                        codecContext = null,
                                        fallback = getString(Res.string.player_unable_to_play_stream),
                                        httpExplanation = liveHttpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                        statusExplanation = "",
                                    ),
                                )
                            }
                            latestOnSnapshot.value(snapshot)
                            nowPlayingController?.syncPlayback(snapshot)
                            view.keepScreenOn = view.shouldKeepScreenOn()
                            // Fork: live keeps its own END_FILE recovery (endFileSnapshot -> live reconnect);
                            // VOD load failures are surfaced (upstream 6f9452616).
                            if (!isLiveStream && endReason.equals("error", ignoreCase = true)) {
                                Log.e(
                                    PLAYER_DIAGNOSTIC_TAG,
                                    "mpv_error attempt=${playbackDiagnostics.attempt} " +
                                        "fileError=${diagnosticPlayerMessage(fileError)}",
                                )
                                val logLine = capturedLogLine ?: errorLog.logLine()
                                val httpCode = mpvHttpStatusCode(logLine)
                                // mpvCodecContextLine reads mpv properties: never on Main (nuvio-mpv-anr-fix),
                                // so it runs on the view's mpv-ctl queue and the message is posted back.
                                val codecContext = if (httpCode == null) {
                                    view.readCodecContextLine(logLine.orEmpty())
                                } else {
                                    null
                                }
                                latestOnError.value(
                                    mpvErrorMessage(
                                        fileError = fileError,
                                        logLine = logLine,
                                        codecContext = codecContext,
                                        fallback = getString(Res.string.player_unable_to_play_stream),
                                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                        statusExplanation = if (httpCode == null) {
                                            mpvNonHttpExplanationText(fileError, logLine)
                                        } else {
                                            ""
                                        },
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        val logObserver = object : MPV.LogObserver {
            override fun logMessage(prefix: String, level: Int, text: String) {
                // TUVORA-ANDROID-TV-R: synchronous on mpv's event thread, so a line logged just before a native
                // abort (FFmpeg's av_assert0) is already on disk when the process dies.
                NativePlayerBlackBox.record(prefix, level, text)
                Log.w(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_log level=$level prefix=${diagnosticPlayerMessage(prefix)} " +
                        "message=${diagnosticPlayerMessage(text)}",
                )
                errorLog.onLog(prefix, level, text)
                view.noteDecodeLog(prefix, level)
            }
        }
        view.mpv.addObserver(observer)
        view.mpv.addLogObserver(logObserver)
        onDispose {
            view.mpv.removeObserver(observer)
            view.mpv.removeLogObserver(logObserver)
            NativePlayerBlackBox.clearFacts()
        }
    }

    // A Wi-Fi -> mobile data switch leaves FFmpeg's socket on the old network for good: on a real switch the
    // coordinator asks this view to re-open the source on the new one ([PlaybackNetworkSwitchPolicy]).
    DisposableEffect(playerViewRef, singleUseLink) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        val networkSwitch = AndroidPlaybackNetworkSwitch.coordinator(context)
            .register(singleUseLink = singleUseLink) { view.reconnectOnCurrentNetwork() }
        onDispose { networkSwitch.dispose() }
    }

    DisposableEffect(playerViewRef) {
        val view = playerViewRef ?: return@DisposableEffect onDispose {}
        PlayerPictureInPictureManager.registerPausePlaybackCallback {
            view.setPaused(true)
        }
        PlayerPictureInPictureManager.registerTogglePlaybackCallback {
            val snapshot = view.snapshot()
            if (snapshot.isPlaying) {
                view.setPaused(true)
            } else {
                if (snapshot.isEnded) {
                    view.seekToMs(0L)
                }
                view.setPaused(false)
            }
        }
        onDispose {
            PlayerPictureInPictureManager.registerPausePlaybackCallback(null)
            PlayerPictureInPictureManager.registerTogglePlaybackCallback(null)
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, clearKeys, externalSubtitles, streamLavfOptions) {
        val view = playerViewRef ?: return@LaunchedEffect
        startupErrorReported.set(false)
        playbackDiagnostics.attempt += 1
        playbackDiagnostics.prepareStartedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            PLAYER_DIAGNOSTIC_TAG,
            "mpv_prepare_begin attempt=${playbackDiagnostics.attempt} " +
                "source=${diagnosticPlaybackSource(sourceUrl)} audioSource=${!sourceAudioUrl.isNullOrBlank()}",
        )
        val snapshot = PlayerPlaybackSnapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
        // The resume rides the load (mpv `start=`); a post-load seek before playback is
        // initialised is rejected by mpv and restarted the title at 0:00 (B59b).
        val startOption = MpvStartPosition.loadOption(latestInitialPositionMs.value, isLiveStream, startFraction)
        view.loadSource(
            sourceUrl = sourceUrl,
            sourceAudioUrl = sourceAudioUrl,
            requestHeaders = sanitizedSourceHeaders,
            clearKeys = clearKeys,
            externalSubtitles = externalSubtitles,
            playWhenReady = latestPlayWhenReady.value,
            startOption = startOption,
            streamLavfOptions = streamLavfOptions,
        )
        // Handled only when the load carried the position; otherwise the runtime's post-load
        // seek stays the fallback (e.g. a progress-fraction resume with no position yet).
        latestInitialPositionRequestKey.value?.let { key ->
            latestOnInitialPositionHandled.value(key, startOption != null)
        }
    }

    LaunchedEffect(playerViewRef, playWhenReady) {
        val view = playerViewRef ?: return@LaunchedEffect
        view.setPaused(!latestPlayWhenReady.value)
        view.keepScreenOn = view.shouldKeepScreenOn()
        val snapshot = view.snapshot()
        latestOnSnapshot.value(snapshot)
        nowPlayingController?.syncPlayback(snapshot)
    }

    LaunchedEffect(playerViewRef, resizeMode) {
        playerViewRef?.applyResizeMode(resizeMode)
    }

    LaunchedEffect(playerViewRef, videoZoom) {
        playerViewRef?.applyVideoZoom(videoZoom)
    }

    LaunchedEffect(playerViewRef, liveBufferPlan) {
        liveBufferPlan?.let { plan -> playerViewRef?.applyLiveBuffer(plan) }
    }

    LaunchedEffect(playerViewRef, sourceUrl, sourceAudioUrl, sanitizedSourceHeaders, externalSubtitles) {
        val view = playerViewRef ?: return@LaunchedEffect
        onControllerReady(
            autoSyncCoordinator.wrap( // AutoSync hook
                view.controller(context, nowPlayingController) {
                    startupErrorReported.set(false)
                },
                view::replaceExternalSubtitle,
            ),
        )
    }

    LaunchedEffect(playerViewRef) {
        val view = playerViewRef ?: return@LaunchedEffect
        while (isActive) {
            val snapshot = view.snapshot()
            latestOnSnapshot.value(snapshot)
            nowPlayingController?.syncPlayback(snapshot)
            view.keepScreenOn = view.shouldKeepScreenOn()
            delay(250L)
        }
    }

    // Upstream libmpv startup watchdog (3a1a42a94, parity with NuvioTV): a VOD open that never loads ends with an error
    // and Retry instead of spinning. Fork: live keeps its own startup/reconnect policies (LivePlaybackStartupPolicy), and
    // the mpv facts are read from the view's property shadow, never with a blocking mpv call on Main.
    LaunchedEffect(playerViewRef, isLiveStream) {
        val view = playerViewRef ?: return@LaunchedEffect
        if (isLiveStream) return@LaunchedEffect
        var trackedAttemptId = view.currentStartupAttemptId()
        var counters = MpvStartupWatchdogPolicy.Counters()
        var lastCacheSec = 0.0
        while (isActive) {
            delay(MpvStartupWatchdogPolicy.POLL_INTERVAL_MS)
            val attemptId = view.currentStartupAttemptId()
            if (attemptId != trackedAttemptId) {
                trackedAttemptId = attemptId
                counters = MpvStartupWatchdogPolicy.Counters()
                lastCacheSec = 0.0
            }
            val currentUrl = latestSourceUrl.value
            val enabled = !view.isFileLoaded() &&
                !startupErrorReported.get() &&
                latestPlayWhenReady.value &&
                isForeground.get() &&
                currentUrl.isNotBlank()
            val waitingForSurface = !view.isSurfaceReady()
            var idleActive = false
            var cacheProgressing = false
            if (enabled && !waitingForSurface) {
                idleActive = view.isIdleActiveNow()
                if (!idleActive) {
                    val cacheSec = view.demuxerCacheDurationSecNow()
                    cacheProgressing = MpvStartupWatchdogPolicy.cacheIsProgressing(lastCacheSec, cacheSec)
                    if (cacheSec > lastCacheSec) {
                        lastCacheSec = cacheSec
                    }
                }
            }
            val limits = MpvStartupWatchdogPolicy.limitsFor(
                url = currentUrl,
                usenetSession = isLoopbackPlaybackSource(currentUrl),
            )
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = enabled,
                    waitingForSurface = waitingForSurface,
                    idleActive = idleActive,
                    cacheProgressing = cacheProgressing,
                    counters = counters,
                    limits = limits,
                ),
            )
            counters = step.counters
            if (step.action != MpvStartupWatchdogPolicy.Action.Continue &&
                startupErrorReported.compareAndSet(false, true)
            ) {
                Log.e(
                    PLAYER_DIAGNOSTIC_TAG,
                    "mpv_startup_watchdog action=${step.action} attempt=${playbackDiagnostics.attempt} " +
                        "elapsedMs=${diagnosticElapsedSince(playbackDiagnostics.prepareStartedAtMs)}",
                )
                view.abortStartupLoad()
                val logLine = errorLog.logLine()
                val httpCode = mpvHttpStatusCode(logLine)
                val message = when (step.action) {
                    MpvStartupWatchdogPolicy.Action.SurfaceTimeout ->
                        getString(Res.string.player_error_mpv_not_starting)
                    MpvStartupWatchdogPolicy.Action.IdleError -> mpvErrorMessage(
                        fileError = "loading failed",
                        logLine = logLine,
                        codecContext = null,
                        fallback = getString(Res.string.player_unable_to_play_stream),
                        httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                        statusExplanation = if (httpCode == null) {
                            mpvNonHttpExplanationText("loading failed", logLine)
                        } else {
                            ""
                        },
                    )
                    MpvStartupWatchdogPolicy.Action.StallTimeout,
                    MpvStartupWatchdogPolicy.Action.AbsoluteTimeout,
                    -> {
                        val timeoutTicks = if (step.action == MpvStartupWatchdogPolicy.Action.StallTimeout) {
                            limits.stallTicks
                        } else {
                            limits.absoluteTicks
                        }
                        val timeoutSec = ((timeoutTicks * MpvStartupWatchdogPolicy.POLL_INTERVAL_MS) / 1000L)
                            .toInt()
                            .coerceAtLeast(1)
                        val timeoutText = getString(Res.string.player_error_source_startup_timeout, timeoutSec)
                        if (logLine.isNullOrBlank()) {
                            timeoutText
                        } else {
                            mpvErrorMessage(
                                fileError = "loading failed",
                                logLine = logLine,
                                codecContext = null,
                                fallback = timeoutText,
                                httpExplanation = httpCode?.let { httpStatusExplanationText(it) }.orEmpty(),
                                statusExplanation = if (httpCode == null) timeoutText else "",
                            )
                        }
                    }
                    MpvStartupWatchdogPolicy.Action.Continue -> ""
                }
                if (message.isNotBlank()) {
                    latestOnError.value(message)
                }
            }
        }
    }

    val isLocalFileSource = remember(sourceUrl) { Uri.parse(sourceUrl).scheme in listOf("file", "content") }
    val mpvNotStartingMessage = stringResource(Res.string.player_error_mpv_not_starting)
    Box(modifier = modifier) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { viewContext ->
            NuvioLibmpvView(
                context = viewContext,
                videoOutput = if (isLocalFileSource) AndroidLibmpvVideoOutput.Gpu.mpvValue else videoOutput,
                hardwareDecodingEnabled = if (isLocalFileSource) false else hardwareDecodingEnabled,
                yuv420pEnabled = yuv420pEnabled,
            ).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                keepScreenOn = false
                initializeWhenPredecessorReleased(
                    configDir = viewContext.filesDir.path,
                    cacheDir = viewContext.cacheDir.path,
                ) { error ->
                    Log.e(TAG, "Failed to initialize libmpv", error)
                    latestOnError.value(
                        if (error is MpvCoresStuckException) mpvNotStartingMessage else error.localizedMessage ?: "libmpv unavailable",
                    )
                }
                playerViewRef = this
            }
        },
        update = { view ->
            playerViewRef = view
            view.isLiveStream = isLiveStream
            view.singleUseLink = singleUseLink
            view.playWhenReadyIntent = playWhenReady
            view.applyResizeMode(resizeMode)
            view.applyVideoZoom(videoZoom)
        },
        onRelease = { view ->
            if (playerViewRef === view) playerViewRef = null
            // Teardown on the control thread: mpv_terminate_destroy joins the demuxer,
            // which can hang on a dead network read — the BACK-during-stall ANR path.
            view.release()
        },
    )
        playerViewRef?.let { view -> StyledSubtitleOverlay(view.subtitleCues, view.subtitleStyle) }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

private class NuvioLibmpvView(
    context: Context,
    private val videoOutput: String,
    private val hardwareDecodingEnabled: Boolean,
    private val yuv420pEnabled: Boolean,
    attrs: AttributeSet? = null,
) : BaseMPVView(context, attrs), MpvAudioSyncHost {
    private var currentSourceUrl: String? = null
    private var currentSourceAudioUrl: String? = null
    private var currentRequestHeaders: Map<String, String> = emptyMap()
    private var currentClearKeys: String? = null
    private var currentExternalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle> = emptyList()
    private var currentStreamLavfOptions: String = LiveLinkReconnectPolicy.ENGINE_RECONNECT_LAVF_OPTIONS
    // Upstream 403/428 second-agent retry (d45916e1b). Fork: only for a source UserAgentFallbackPolicy allows (a plain
    // add-on / CDN stream); an IPTV, live, single-use or media-server source keeps exactly the agent it had before.
    private var originalRequestHeaders: Map<String, String> = emptyMap()
    private var fallbackUserAgentRetried: Boolean = false
    private var startedWithCachedFallbackUa: Boolean = false
    private var userAgentFallbackAllowed: Boolean = false
    /** libmpv's own agent, read once at init: what a source that keeps the engine agent sends. */
    @Volatile private var engineUserAgent: String? = null
    var singleUseLink: Boolean = false
    private val startupAttemptId = AtomicInteger(0)
    @Volatile private var surfaceAttached = false

    // Set from the composable. Live streams must rejoin the live edge when the surface returns:
    // a live stream paused in the background goes stale (the server keeps sending real time and
    // eventually drops the socket), so unpausing plays out the old buffer, stalls, and lags live.
    var isLiveStream: Boolean = false
    var playWhenReadyIntent: Boolean = true
    private var pendingLiveRejoin = false

    private val lifecycleLease = AndroidMpvInstanceGate.gate.register()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val coreInitialized = AtomicBoolean(false)
    private val controlLock = Any()
    private val pendingControls = ArrayDeque<() -> Unit>()
    private var controlsReady = false
    // Read and written only by mpv-ctl.
    private var attachedSurface: Surface? = null

    // All mpv control calls (property writes, loadfile, seeks, teardown) run here,
    // serialized in submission order. mpv_set_property/mpv_command take the same core
    // lock as reads: with a wedged live demuxer, ON_START's setPaused(false) blocked the
    // main thread >5s (reproduced ANR: pthread_cond_wait ← mpv_set_property ← setPaused
    // ← lifecycle onStateChanged). Reads are lock-free via the shadow; writes queue here.
    private val mpvCtl = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mpv-ctl-${lifecycleLease.id}")
    }
    private val released = AtomicBoolean(false)

    private fun ctl(block: () -> Unit) {
        if (released.get()) return
        synchronized(controlLock) {
            if (released.get()) return
            if (!controlsReady) {
                pendingControls.addLast(block)
                return
            }
            executeControl(block = block)
        }
    }

    private fun executeControl(allowAfterRelease: Boolean = false, block: () -> Unit) {
        runCatching {
            mpvCtl.execute {
                if (!allowAfterRelease && released.get()) return@execute
                runCatching(block).onFailure { error ->
                    Log.w(TAG, "MPV control operation failed: ${error.message}")
                }
            }
        }
    }

    fun initializeWhenPredecessorReleased(
        configDir: String,
        cacheDir: String,
        onFailure: (Throwable) -> Unit,
    ) {
        recordMpvStage("waiting_for_predecessor")
        lifecycleLease.whenReady {
            mainHandler.post {
                if (released.get()) {
                    finishWithoutNativeCore("released_before_initialization")
                    return@post
                }
                runCatching {
                    if (!AndroidMpvInstanceGate.gate.admitsNewCore()) throw MpvCoresStuckException()
                    Utils.copyAssets(context)
                    initialize(configDir, cacheDir)
                    // BaseMPVView.initialize() OVERWRITES idle with "once" AFTER initOptions()
                    // runs (mpv-android-lib BaseMPVView.kt:38-39) — under idle=once a FAILED load
                    // (dead IPTV channel) that emptied the playlist QUITS the core, silently
                    // bricking every later load on this instance (device-traced on Android TV;
                    // same wrapper here). idle is runtime-settable, last write wins: re-assert
                    // after the library's overwrite and verify.
                    mpv.setOptionString("idle", "yes")
                    engineUserAgent = runCatching { mpv.getPropertyString("user-agent") }.getOrNull()
                    val idleNow = runCatching { mpv.getPropertyString("idle") }.getOrNull()
                    if (idleNow != "yes") {
                        Log.e(TAG, "mpv idle mode is '" + idleNow + "' after re-assert; core will die on a dead channel")
                    }
                }.onSuccess {
                    coreInitialized.set(true)
                    lifecycleLease.markInitialized()
                    recordMpvStage("initialized")

                    // BaseMPVView does not replay surfaceCreated when initialize() runs after the
                    // Surface already exists. Put an idempotent attach first, ahead of every
                    // load/pause command that accumulated while this lease waited.
                    val initialSurface = holder.surface?.takeIf { it.isValid }
                    synchronized(controlLock) {
                        controlsReady = true
                        initialSurface?.let { surface ->
                            executeControl { attachSurfaceInternal(surface) }
                        }
                        while (pendingControls.isNotEmpty()) {
                            executeControl(block = pendingControls.removeFirst())
                        }
                    }
                }.onFailure { error ->
                    Log.e(TAG, "MPV initialization failed for instance ${lifecycleLease.id}", error)
                    if (mpv.isInitialized) {
                        coreInitialized.set(true)
                        lifecycleLease.markInitialized()
                    }
                    recordMpvStage("initialization_failed")
                    onFailure(error)
                    release()
                }
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        val releaseStartedAtMs = SystemClock.elapsedRealtime()
        runCatching { holder.removeCallback(this) }
        synchronized(controlLock) { pendingControls.clear() }
        recordMpvStage("release_started")

        if (!coreInitialized.get()) {
            finishWithoutNativeCore("released_without_native_core")
            return
        }

        executeControl(
            allowAfterRelease = true,
            block = {
                var destroyed = false
                try {
                    // This may wait for one already-running network operation, but it never runs
                    // on Main. network-timeout bounds that wait; keeping it on this queue avoids
                    // racing stop/detach/destroy from independent raw threads.
                    runCatching { mpv.command("stop") }
                    detachSurfaceInternal()
                    runCatching { mpv.removeObserver(propertyShadow) }
                    // mpv-android-lib 0.2: close() replaces destroy() (still on the ctl queue, never Main).
                    runCatching { mpv.close() }
                        .onSuccess { destroyed = true }
                        .onFailure { Log.w(TAG, "Failed to destroy libmpv cleanly", it) }
                } finally {
                    val waitMs = SystemClock.elapsedRealtime() - releaseStartedAtMs
                    // Teardown latency for the health counts (clean/slow/failed); thread-safe, never touches Main.
                    runCatching {
                        com.nuvio.app.core.telemetry.api.TelemetryAccess.current().recordPlayback(
                            com.nuvio.app.core.telemetry.api.PlaybackSignal.Teardown(
                                com.nuvio.app.core.telemetry.api.PlaybackEngine.LIBMPV, waitMs, failed = !destroyed,
                            ),
                        )
                    }
                    if (destroyed) {
                        coreInitialized.set(false)
                        lifecycleLease.complete()
                        recordMpvStage("destroyed", destroyWaitMs = waitMs)
                    } else {
                        // The core may still be alive, so it is not complete: after TEARDOWN_PATIENCE_MS it counts as
                        // stuck, which lets the next film start but caps how many can overlap.
                        recordMpvStage("destroy_failed", destroyWaitMs = waitMs)
                    }
                    mpvCtl.shutdown()
                }
            },
        )

        // A close that hangs must not take the next film with it: past this it finishes (or not) on its own thread.
        mainHandler.postDelayed({
            if (!lifecycleLease.isComplete()) {
                recordMpvStage(
                    stage = "destroy_abandoned",
                    destroyWaitMs = SystemClock.elapsedRealtime() - releaseStartedAtMs,
                )
                lifecycleLease.abandon()
            }
        }, SerializedMpvInstanceGate.TEARDOWN_PATIENCE_MS)
        mainHandler.postDelayed({
            if (!lifecycleLease.isComplete()) {
                recordMpvStage(
                    stage = "destroy_timeout",
                    destroyWaitMs = SystemClock.elapsedRealtime() - releaseStartedAtMs,
                )
            }
        }, MPV_DESTROY_WATCHDOG_MS)
    }

    private fun finishWithoutNativeCore(stage: String) {
        synchronized(controlLock) {
            controlsReady = false
            pendingControls.clear()
        }
        lifecycleLease.complete()
        recordMpvStage(stage)
        mpvCtl.shutdownNow()
    }

    private fun recordMpvStage(stage: String, destroyWaitMs: Long? = null) {
        val snapshot = AndroidMpvInstanceGate.gate.snapshot()
        AppExitReporter.recordMpvLifecycle(
            context = context,
            instanceId = lifecycleLease.id,
            stage = stage,
            activeInstances = snapshot.initializedInstances,
            waitingInstances = snapshot.waitingInstances,
            peakActiveInstances = snapshot.peakInitializedInstances,
            destroyWaitMs = destroyWaitMs,
        )
    }

    // Shadow of every property observeProperties() registers, updated from mpv's event
    // thread. snapshot()/extractLibmpvTracks() read these instead of mpv_get_property:
    // a synchronous read takes the mpv core lock, which stalls for seconds while a live
    // demuxer is busy or tearing down — on the main thread that's an ANR (Play vitals:
    // getPropertyBoolean → pthread_cond_wait while exiting a live stream).
    @Volatile private var obsPaused = true
    @Volatile private var obsPausedForCache = false
    // Idle until mpv says otherwise (iOS MPVPropertyShadow does the same): starting "busy" made a
    // not-yet-loaded file read as playing the moment setPaused(false) echoed into the shadow.
    @Volatile private var obsCoreIdle = true
    @Volatile private var obsIdleActive = false
    @Volatile private var obsDemuxerCacheDurationSec = 0.0
    @Volatile private var obsEofReached = false
    @Volatile private var obsSeeking = false
    @Volatile private var obsCacheBufferingState: Int? = null
    @Volatile private var obsDurationMs = 0L
    @Volatile private var obsPositionMs = 0L
    // Raw time-pos and audio clock (upstream 4d0e64cf2): obsPositionMs is derived from both by
    // mpvPlaybackPositionSec, so a 0-PTS video glitch reads the audio position instead of snapping to 0.
    @Volatile private var obsTimePosSec: Double? = null
    @Volatile private var obsAudioPtsSec: Double? = null
    @Volatile private var obsAudioDelaySec = 0.0
    @Volatile private var obsCachePositionMs = 0L
    @Volatile private var obsSpeed = 1.0
    @Volatile private var obsTrackList: MPVNode? = null
    // demuxer-cache-state.seekable-ranges, mirrored from the event thread once a live back buffer is in use.
    @Volatile private var obsSeekableRanges: List<MpvLiveCache.Range> = emptyList()
    private val cacheStateObserved = AtomicBoolean(false)
    @Volatile private var obsVideoParams: MPVNode? = null
    // Rolling estimates. Live MPEG-TS rarely declares a bitrate in the container, so
    // mpv's running measurement is the only number the stream info panel can show.
    @Volatile private var obsVideoBitrate: Double? = null
    @Volatile private var obsAudioBitrate: Double? = null

    /**
     * The last mirrored `estimated-vf-fps` value (a rate). The live-freeze tick [obsVideoFrameTicks]
     * is derived from this at READ time (in [snapshot], off the main thread's mpv core), NOT by
     * incrementing on the property-change callback: that count plateaus during healthy steady-state
     * playback exactly as on a real freeze (device-proven, review pass 3 F1/F2) and shipped a false
     * VIDEO_STALLED / spurious live reconnect. See [MpvVideoOutputSignal].
     */
    @Volatile private var obsEstimatedVfFps = 0.0

    /**
     * Monotonic "the picture is alive" counter fed to [LivePlaybackFreezePolicy] as
     * videoProgressTicks — advanced once per [snapshot] while [obsEstimatedVfFps] proves frames are
     * flowing, held when they stop. Read off the shadow on the main thread, never through mpv (the
     * ANR fix).
     *
     * CAVEAT: `estimated-vf-fps` measures the *filter chain* output, so it proves decoding rather
     * than that the VO presented the frame; a VO that stops presenting frames a healthy decoder
     * keeps producing would slip past it. The state signals (core-idle / paused-for-cache) and the
     * END_FILE error path backstop that residual case.
     */
    @Volatile private var obsVideoFrameTicks = 0L

    // VO-level counters, straight from mpv. `estimated-vf-fps` above proves decoding, not
    // presentation; these are the closest signals mpv has to "the picture reached the screen"
    // (no true presented-frames property exists). Snapshot diagnostics only for now.
    @Volatile private var obsVoDroppedFrames = 0L
    @Volatile private var obsVoDelayedFrames = 0L

    // Decode-health telemetry shadows (reporting only). Same rule as every obs* field: written on the mpv event
    // thread, read from snapshot() on Main, never an mpv call.
    @Volatile private var obsAvSyncSec: Double? = null
    @Volatile private var obsDecoderDroppedFrames = 0L
    @Volatile private var obsHwdecCurrent: String? = null
    @Volatile private var obsAudioSelected = false
    @Volatile private var obsHdr: Boolean? = null
    @Volatile private var obsAudioPtsChangedAtMs = 0L
    @Volatile private var obsMuted = false
    private val decodeAudioWarns = java.util.concurrent.atomic.AtomicInteger()
    private val decodeVideoWarns = java.util.concurrent.atomic.AtomicInteger()

    /**
     * A warn-or-worse line from mpv's `ad`/`ao` (audio decoder, audio output) or `vd` (video decoder) module,
     * counted only: the text never leaves the log observer (it can quote a URL). Called from the log observer.
     */
    fun noteDecodeLog(prefix: String, level: Int) {
        if (level > MPV.mpvLogLevel.MPV_LOG_LEVEL_WARN) return
        when (DecodeHealthPolicy.mpvLogSide(prefix)) {
            DecodeHealthPolicy.MpvLogSide.AUDIO -> decodeAudioWarns.incrementAndGet()
            DecodeHealthPolicy.MpvLogSide.VIDEO -> decodeVideoWarns.incrementAndGet()
            null -> Unit
        }
    }

    private fun decodeHealthSignals(): DecodeHealthPolicy.Signals {
        val audioPtsAt = obsAudioPtsChangedAtMs
        val advancing = obsAudioPtsSec != null &&
            android.os.SystemClock.elapsedRealtime() - audioPtsAt < DECODE_HEALTH_AUDIO_FLAT_MS
        return DecodeHealthPolicy.Signals(
            audioDecoderErrors = decodeAudioWarns.get(),
            videoDecoderErrors = decodeVideoWarns.get(),
            droppedFrames = obsVoDroppedFrames + obsDecoderDroppedFrames,
            audioAdvancing = if (obsAudioSelected) advancing else null,
            audioSelected = obsAudioSelected,
            audioMuted = obsMuted,
            avSyncMs = obsAvSyncSec?.let { (it * 1000.0).toLong() },
            videoFps = obsEstimatedVfFps.toFloat().takeIf { it > 0f } ?: 0f,
        )
    }

    /** mpv has opened the current file and read its tracks (upstream isOpening). Written on the event/ctl threads. */
    @Volatile private var fileLoaded = false

    fun onFileStarted() {
        fileLoaded = false
        startupAttemptId.incrementAndGet()
    }

    /**
     * TUVORA-ANDROID-TV-R: the `native_player` crash context, in closed codes, from values mpv already pushed to
     * the shadows (no mpv read; mpv's event thread). At a file start the shadows still describe the previous
     * file, so only the configured decoder, live/VOD and the URL's extension class are used; after FILE_LOADED
     * and PLAYBACK_RESTART the selected video track's codec and height and the decoder in use join them.
     */
    fun noteNativePlayerCrashContext(starting: Boolean) {
        val video = if (starting) {
            null
        } else {
            runCatching {
                obsTrackList?.asArray()?.toList().orEmpty()
                    .firstOrNull { it.nodeString("type") == "video" && it.nodeBoolean("selected") == true }
            }.getOrNull()
        }
        val height = if (starting) null else obsVideoParams?.nodeInt("h") ?: video?.nodeInt("demux-h")
        val configuredHwdec = if (hardwareDecodingEnabled) "auto" else "no"
        NativePlayerBlackBox.noteFacts(
            NativePlayerFacts(
                surface = NativePlayerFacts.surfaceOf(isLiveStream),
                hwdec = NativePlayerFacts.hwdecOf(if (starting) configuredHwdec else obsHwdecCurrent ?: configuredHwdec),
                videoCodec = NativePlayerFacts.videoCodecOf(video?.nodeString("codec")),
                container = NativePlayerFacts.containerOfUrl(currentSourceUrl),
                heightBucket = NativePlayerFacts.heightBucketOf(height),
            ),
        )
    }

    fun onFileLoaded() {
        fileLoaded = true
        val sourceUrl = currentSourceUrl
        // The second agent worked for this host: later opens on it start with that agent.
        if (sourceUrl != null && userAgentFallbackAllowed && fallbackUserAgentRetried &&
            !PlayerPlaybackNetworking.isBrowserUserAgent(PlayerPlaybackNetworking.effectiveUserAgent(currentRequestHeaders))
        ) {
            PlayerPlaybackNetworking.rememberFallbackUserAgentHost(sourceUrl)
        }
    }

    // Startup watchdog facts. Lock-free reads of the property shadow and volatile flags: safe from Main.
    fun currentStartupAttemptId(): Int = startupAttemptId.get()

    fun isSurfaceReady(): Boolean = surfaceAttached

    fun isFileLoaded(): Boolean = fileLoaded

    fun isIdleActiveNow(): Boolean = !released.get() && obsIdleActive

    fun demuxerCacheDurationSecNow(): Double = if (released.get()) 0.0 else obsDemuxerCacheDurationSec

    fun abortStartupLoad() {
        ctl { mpv.command("stop") }
    }

    private fun shadowPositionSec(timePosSec: Double): Double = mpvPlaybackPositionSec(
        timePosSec = timePosSec,
        audioPtsSec = obsAudioPtsSec,
        seeking = obsSeeking,
        audioDelaySec = obsAudioDelaySec,
    )

    /**
     * The codec/format context for a failed-load message (upstream 6f9452616). It reads mpv
     * properties, so it runs on the mpv-ctl queue (never on Main) and suspends the caller until
     * then. A released view or a dropped control yields null — the message is then built without it.
     */
    suspend fun readCodecContextLine(existing: String): String? {
        if (released.get()) return null
        val result = kotlinx.coroutines.CompletableDeferred<String?>()
        ctl { result.complete(runCatching { mpvCodecContextLine(mpv, existing) }.getOrNull()) }
        return kotlinx.coroutines.withTimeoutOrNull(MPV_CODEC_CONTEXT_TIMEOUT_MS) { result.await() }
    }

    private val propertyShadow = object : MPV.EventObserver {
        override fun eventProperty(property: String) {
            // MPV_FORMAT_NONE: property became unavailable — fall back to the same
            // defaults a failed synchronous read used to produce.
            when (property) {
                "pause" -> obsPaused = true
                "paused-for-cache" -> obsPausedForCache = false
                "core-idle" -> obsCoreIdle = true
                "idle-active" -> obsIdleActive = false
                "demuxer-cache-duration" -> obsDemuxerCacheDurationSec = 0.0
                "eof-reached" -> obsEofReached = false
                "seeking" -> obsSeeking = false
                "cache-buffering-state" -> obsCacheBufferingState = null
                "duration" -> obsDurationMs = 0L
                "time-pos" -> {
                    obsTimePosSec = null
                    obsPositionMs = 0L
                }
                "audio-pts" -> obsAudioPtsSec = null
                "audio-delay" -> obsAudioDelaySec = 0.0
                "demuxer-cache-time" -> obsCachePositionMs = 0L
                "speed" -> obsSpeed = 1.0
                "track-list" -> obsTrackList = null
                "video-params" -> obsVideoParams = null
                "demuxer-cache-state" -> obsSeekableRanges = emptyList()
                "video-bitrate" -> obsVideoBitrate = null
                "audio-bitrate" -> obsAudioBitrate = null
                // Unavailable means no active video output — mirror it as zero fps so the read-time
                // liveness tick (see [snapshot]) holds, i.e. a freeze the policy can see, rather than
                // reading the last healthy rate forever.
                "estimated-vf-fps" -> obsEstimatedVfFps = 0.0
                // Unavailable means no active VO — the same 0 a fresh core reports.
                "frame-drop-count" -> obsVoDroppedFrames = 0L
                "vo-delayed-frame-count" -> obsVoDelayedFrames = 0L
                "decoder-frame-drop-count" -> obsDecoderDroppedFrames = 0L
                "avsync" -> obsAvSyncSec = null
                "hwdec-current" -> obsHwdecCurrent = null
            }
        }

        override fun eventProperty(property: String, value: Long) {
            when (property) {
                "cache-buffering-state" -> obsCacheBufferingState = value.toInt()
                "frame-drop-count" -> obsVoDroppedFrames = value
                "vo-delayed-frame-count" -> obsVoDelayedFrames = value
                "decoder-frame-drop-count" -> obsDecoderDroppedFrames = value
            }
        }

        override fun eventProperty(property: String, value: Boolean) {
            when (property) {
                "pause" -> obsPaused = value
                "paused-for-cache" -> obsPausedForCache = value
                "core-idle" -> obsCoreIdle = value
                "idle-active" -> obsIdleActive = value
                "eof-reached" -> obsEofReached = value
                "seeking" -> obsSeeking = value
            }
        }

        override fun eventProperty(property: String, value: Double) {
            when (property) {
                "duration" -> obsDurationMs = value.toMillis()
                "time-pos" -> {
                    obsTimePosSec = value
                    obsPositionMs = shadowPositionSec(value).toMillis()
                }
                "audio-pts" -> {
                    val previous = obsAudioPtsSec
                    if (previous == null || kotlin.math.abs(value - previous) > 0.0005) {
                        obsAudioPtsChangedAtMs = android.os.SystemClock.elapsedRealtime()
                    }
                    obsAudioPtsSec = value
                }
                "avsync" -> obsAvSyncSec = value
                "audio-delay" -> obsAudioDelaySec = value
                "demuxer-cache-time" -> obsCachePositionMs = value.toMillis()
                "demuxer-cache-duration" -> obsDemuxerCacheDurationSec = value
                "speed" -> obsSpeed = value
                "video-bitrate" -> obsVideoBitrate = value.takeIf { it > 0.0 }
                "audio-bitrate" -> obsAudioBitrate = value.takeIf { it > 0.0 }
                // Mirror the value only; the liveness tick is advanced at read time in [snapshot].
                "estimated-vf-fps" -> obsEstimatedVfFps = value
            }
        }

        override fun eventProperty(property: String, value: String) {
            if (property == "hwdec-current") obsHwdecCurrent = value
        }

        override fun eventProperty(property: String, value: MPVNode) {
            when (property) {
                "track-list" -> {
                    obsTrackList = value
                    obsAudioSelected = runCatching {
                        value.asArray()?.toList().orEmpty().any { it.nodeString("type") == "audio" && it.nodeBoolean("selected") == true }
                    }.getOrDefault(false)
                }
                "video-params" -> {
                    obsVideoParams = value
                    obsHdr = runCatching { value.nodeString("gamma") }.getOrNull()?.let { it == "pq" || it == "hlg" }
                }
                "demuxer-cache-state" -> obsSeekableRanges = value.seekableRanges()
            }
        }

        override fun event(eventId: Int, data: MPVNode) = Unit
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // BaseMPVView writes android-surface-size straight from this callback, and
        // mpv_set_property takes the core lock — which a live demuxer holds for seconds at a
        // time. Because SurfaceView resizes synchronously inside View.layout, that turns
        // every docked <-> fullscreen transition into a main-thread stall:
        //
        //   main  pthread_cond_wait <- mpv_set_property <- MPV.setPropertyString
        //         <- SurfaceView.updateSurface <- SurfaceView.setFrame <- View.layout
        //
        // (reproduced as an ANR on the fullscreen toggle). Queue the write instead, like
        // every other mpv write in this class. mpv applies it a beat later and resizes its
        // output then; blocking layout on it bought nothing and could also strand mpv at the
        // pre-resize size, leaving the video drawn small in the corner of the new surface.
        //
        // Deliberately does NOT call super: the whole of BaseMPVView.surfaceChanged is that
        // one property write, which is what we are re-issuing off the main thread.
        ctl { mpv.setPropertyString("android-surface-size", "${width}x$height") }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val shouldStopLive = isLiveStream && currentSourceUrl != null
        if (shouldStopLive) pendingLiveRejoin = true
        // Do not call BaseMPVView: it performs blocking mpv calls synchronously on Main.
        ctl {
            if (shouldStopLive) mpv.command("stop")
            detachSurfaceInternal()
            recordMpvStage("surface_detached")
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val surface = holder.surface ?: return
        val shouldRejoinLive = pendingLiveRejoin
        pendingLiveRejoin = false
        // Attach and optional live reload are one ordered transition. A fast background/return
        // can no longer attach a new Surface before the previous detach has completed.
        ctl {
            attachSurfaceInternal(surface)
            if (shouldRejoinLive) {
                Log.i(TAG, "Rejoining live edge after background")
                loadCurrentSource(playWhenReady = playWhenReadyIntent)
            }
        }
    }

    private fun attachSurfaceInternal(surface: Surface) {
        if (!surface.isValid) return
        if (attachedSurface === surface) return
        detachSurfaceInternal()
        mpv.attachSurface(surface)
        attachedSurface = surface
        surfaceAttached = true
        mpv.setOptionString("force-window", "yes")
        mpv.setPropertyString("vo", videoOutput)
        // Logged so the applied renderer (gpu on live, else the user's choice) is visible in logcat
        // when a black screen or fence-fd leak has to be diagnosed. setPropertyString returns Unit.
        Log.i(TAG, "mpv vo applied: '$videoOutput'")
        recordMpvStage("surface_attached")
    }

    private fun detachSurfaceInternal() {
        if (attachedSurface == null) return
        runCatching { mpv.setPropertyString("vo", "null") }
        runCatching { mpv.setPropertyString("force-window", "no") }
        runCatching { mpv.detachSurface() }
        attachedSurface = null
        surfaceAttached = false
    }

    var subtitleCues by mutableStateOf(StyledSubtitleCues())
        private set
    var subtitleStyle by mutableStateOf(SubtitleStyleState.DEFAULT)
        private set
    private var appliedSubtitleStyle = SubtitleStyleState.DEFAULT
    private var styledSubtitleVisible = false
    private var appliedAssOverride: String? = null
    private var appliedAssScale = 1.0
    private var appliedAssBold: Boolean? = null
    private var appliedSubPos: Int? = null

    fun updateStyledSubtitle() {
        // Upstream ASS override/scale/bold handling, on the fork's mpv-ctl queue (never mpv.* on Main).
        ctl {
            val codec = mpv.getPropertyString("current-tracks/sub/codec").orEmpty()
            val style = appliedSubtitleStyle
            val assOverride = SubtitleRendering.assOverride(codec, style.appearance.customizeAss, style.assScale)
            if (appliedAssOverride != assOverride) {
                mpv.setPropertyString("sub-ass-override", assOverride)
                appliedAssOverride = assOverride
            }
            val scale = if (assOverride == "scale") style.assScale else 1.0
            if (appliedAssScale != scale) {
                mpv.setPropertyDouble("sub-scale", scale)
                appliedAssScale = scale
            }
            val subPos = if (assOverride == "scale") 100 else (100 - style.bottomOffset / 10).coerceIn(0, 100)
            if (appliedSubPos != subPos) {
                mpv.setPropertyInt("sub-pos", subPos)
                appliedSubPos = subPos
            }
            val assBold = style.bold.takeIf { assOverride == "force" }
            if (appliedAssBold != assBold) {
                if (assBold == null) {
                    mpv.command("change-list", "sub-ass-style-overrides", "clr", "")
                } else {
                    mpv.command("change-list", "sub-ass-style-overrides", "set", if (assBold) "Bold=1" else "Bold=0")
                }
                appliedAssBold = assBold
            }
            val styled = style.usesStyledOverlay && SubtitleRendering.supportsTextOverlay(codec)
            if (styled != styledSubtitleVisible) {
                mpv.setPropertyBoolean("sub-visibility", !styled)
                styledSubtitleVisible = styled
            }
            val text = if (styled) {
                mpv.getPropertyString("sub-text/ass") ?: mpv.getPropertyString("sub-text").orEmpty()
            } else {
                ""
            }
            val cues = parseMpvSubtitleText(text)
            post {
                if (!released.get()) {
                    subtitleCues = cues
                    subtitleStyle = style
                }
            }
        }
    }

    override fun initOptions() {
        setVo(videoOutput)
        // 0.2.x creates and initializes mpv in the MPV constructor, so options arrive after init: a profile is applied by command.
        mpv.command("apply-profile", "fast")
        mpv.setOptionString("hwdec", if (hardwareDecodingEnabled) "auto" else "no")
        if (yuv420pEnabled) {
            mpv.setOptionString("vf", "format=yuv420p")
        }
        // B116: libmpv's native layer prints every delivered log line straight to logcat (unredactable);
        // modules that format URLs ("Failed to open <url>.") stay silent. See MpvLogLevelPolicy.
        mpv.setOptionString("msg-level", MpvLogLevelPolicy.MSG_LEVEL)
        // The app supplies its own controls; avoid loading mpv's built-in Lua console and its
        // extra interpreter state (also present in the native tombstones seen in production).
        mpv.setOptionString("load-console", "no")
        // No youtube-dl/yt-dlp exists on-device, and mpv's ytdl_hook is FATAL without one: for an
        // EXTENSIONLESS live URL (common in M3U playlists — /live/play/<token>/<id>) the hook takes
        // over the load, fails to spawn the missing binary, and ends the file instead of falling
        // through to ffmpeg (device-reproduced on Android TV, 1.5.8). .ts URLs bypassed the hook,
        // which masked this on Xtream. Every URL goes straight to the ffmpeg demuxer.
        mpv.setOptionString("ytdl", "no")
        // NEVER let the core self-quit: without idle=yes a FAILED load (dead IPTV channel) empties
        // the playlist and the core exits (event: shutdown) while the app still holds it — every
        // later load into that core is silently ignored (device-traced on Android TV, 2026-08-26;
        // bites any surface that reuses one core for sequential loads, e.g. the docked Live TV
        // guide's zapping). Canonical embedded-mpv setting (mpv-android ships it).
        mpv.setOptionString("idle", "yes")
        // Bound blocking network reads (ffmpeg rw_timeout): a half-dead live socket
        // otherwise wedges the demuxer — and with it any thread waiting on the core.
        mpv.setOptionString("network-timeout", "15")
        // keep-open (set below) parks the core on the last frame at EOF, which is right for a
        // file and wrong for a live channel: an IPTV panel closing the socket mid-stream reads
        // as a clean EOF. Letting ffmpeg re-open the URL heals a transient drop before the
        // app-level reconnect (LivePlaybackFreezeTracking) has to rebuild playback.
        // The init default only: loadCurrentSource sets the value for every file, so a single-use
        // link (Stalker create_link) opens with reconnect=0 — see LiveLinkReconnectPolicy.
        mpv.setOptionString("stream-lavf-o", LiveLinkReconnectPolicy.ENGINE_RECONNECT_LAVF_OPTIONS)
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        val demuxerBytes = demuxerBytesFor(MemoryPortAccess.current().baseTier())
        mpv.setOptionString("demuxer-max-bytes", "${demuxerBytes.maxBytes}").logIfMpvError("demuxer-max-bytes")
        mpv.setOptionString("demuxer-max-back-bytes", "${demuxerBytes.maxBackBytes}").logIfMpvError("demuxer-max-back-bytes")
        Log.i(TAG, "mpv demuxer budget: fwd=${demuxerBytes.maxBytes} back=${demuxerBytes.maxBackBytes}")
        // Room above 100% for the player's amplification (+10 dB is about 316%).
        mpv.setOptionString("volume-max", "$LIBMPV_MAX_VOLUME_PERCENT").logIfMpvError("volume-max")
        mpv.setOptionString("vd-lavc-film-grain", "cpu")
        mpv.setOptionString("sub-ass-override", "no")
        mpv.setPropertyBoolean("keep-open", true)
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setPropertyBoolean("audio-fallback-to-null", true)
    }

    override fun postInitOptions() = Unit


    override fun observeProperties() {
        // Registered before the composable's observer so shadows are current when a
        // snapshot dispatch fires for the same event.
        mpv.addObserver(propertyShadow)
        val props = mapOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            // Startup watchdog (idle after a failed open, demuxer cache growth): shadow-only.
            "idle-active" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "demuxer-cache-duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "cache-buffering-state" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            // Audio clock + delay feed the 0-PTS position guard (mpvPlaybackPositionSec); shadow-only.
            "audio-pts" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "audio-delay" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "demuxer-cache-time" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "video-params" to MPV.mpvFormat.MPV_FORMAT_NODE,
            "video-bitrate" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "audio-bitrate" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            // Fires roughly per frame, like time-pos above; the shadow handler is a volatile
            // increment, so the cost is comparable to what this observer already carries.
            "estimated-vf-fps" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            // VO-level counters: change only when a frame is dropped or a vsync runs long, so
            // they are near-silent during healthy playback.
            "frame-drop-count" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "vo-delayed-frame-count" to MPV.mpvFormat.MPV_FORMAT_INT64,
            // Decode-health telemetry: decoder-side drops, the audio/video offset and the hwdec in use.
            "decoder-frame-drop-count" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "avsync" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "hwdec-current" to MPV.mpvFormat.MPV_FORMAT_STRING,
            "sid" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "sub-text" to MPV.mpvFormat.MPV_FORMAT_STRING,
        )
        props.forEach { (name, format) -> mpv.observeProperty(name, format) }
    }

    fun loadSource(
        sourceUrl: String,
        sourceAudioUrl: String?,
        requestHeaders: Map<String, String>,
        clearKeys: String?,
        externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
        playWhenReady: Boolean,
        startOption: String? = null,
        streamLavfOptions: String = LiveLinkReconnectPolicy.ENGINE_RECONNECT_LAVF_OPTIONS,
    ) {
        val sameSource =
            currentSourceUrl == sourceUrl &&
                currentSourceAudioUrl == sourceAudioUrl &&
                originalRequestHeaders == requestHeaders &&
                currentClearKeys == clearKeys &&
                currentExternalSubtitles == externalSubtitles &&
                currentStreamLavfOptions == streamLavfOptions
        currentStreamLavfOptions = streamLavfOptions
        currentSourceUrl = sourceUrl
        currentSourceAudioUrl = sourceAudioUrl
        currentClearKeys = clearKeys
        currentExternalSubtitles = externalSubtitles
        if (!sameSource) {
            originalRequestHeaders = requestHeaders
            // Live is IPTV in practice: it keeps the engine's own agent even on a host no lane has noted yet.
            userAgentFallbackAllowed = !isLiveStream &&
                PlayerPlaybackNetworking.userAgentFallbackAllowedFor(sourceUrl, requestHeaders, singleUseLink)
            resetUserAgentFallback(sourceUrl)
            initialStartOption = startOption
            val headers = currentRequestHeaders
            ctl { loadCurrentSource(playWhenReady = playWhenReady, startOption = startOption, headers = headers) }
        } else {
            obsPaused = !playWhenReady
            val headers = currentRequestHeaders
            ctl {
                applyRequestHeaders(headers)
                mpv.setPropertyBoolean("pause", !playWhenReady)
            }
        }
    }

    /** The live open is over (file loaded or ended): the `ffmpeg` module goes silent again. Any thread. */
    fun endLiveOpenLogWindow() {
        if (!isLiveStream) return
        ctl { mpv.setPropertyString("msg-level", MpvLogLevelPolicy.specFor(liveOpen = false)) }
    }

    /** The load-time start of the current source; a retry before any playback reopens there (upstream 770e68caf). */
    private var initialStartOption: String? = null

    /** A fresh open of [sourceUrl]: start with the second agent when this host already needed it. Main thread. */
    private fun resetUserAgentFallback(sourceUrl: String) {
        val effective = if (userAgentFallbackAllowed) {
            PlayerPlaybackNetworking.resolvePlaybackHeadersForUrl(sourceUrl, originalRequestHeaders)
        } else {
            originalRequestHeaders
        }
        currentRequestHeaders = effective
        startedWithCachedFallbackUa = effective != originalRequestHeaders
        fallbackUserAgentRetried = false
    }

    /**
     * Upstream's one retry of a VOD open refused with 403/428 under a browser agent (d45916e1b), or the eviction of a
     * remembered host whose second agent is now refused too. False (no retry) for any source the fork guard keeps out:
     * IPTV, live, single-use, media server, credentials. Main thread; the re-open runs on mpv-ctl.
     */
    fun tryRetryWithFallbackUserAgent(httpStatus: Int?, playWhenReady: Boolean, resumePositionMs: Long = 0L): Boolean {
        if (released.get() || !userAgentFallbackAllowed) return false
        val sourceUrl = currentSourceUrl ?: return false
        val startOption = MpvStartPosition.loadOption(resumePositionMs, isLiveStream = false) ?: initialStartOption
        if (startedWithCachedFallbackUa && httpStatus in PlayerPlaybackNetworking.UA_REJECTION_CODES) {
            PlayerPlaybackNetworking.forgetFallbackUserAgentHost(sourceUrl)
            startedWithCachedFallbackUa = false
            fallbackUserAgentRetried = true
            currentRequestHeaders = originalRequestHeaders
            Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_cache_evict httpStatus=$httpStatus")
            val headers = currentRequestHeaders
            ctl { loadCurrentSource(playWhenReady = playWhenReady, startOption = startOption, headers = headers) }
            return true
        }
        if (!PlayerPlaybackNetworking.shouldRetryWithFallbackUserAgent(
                httpStatus = httpStatus,
                headers = currentRequestHeaders,
                alreadyRetried = fallbackUserAgentRetried,
            )
        ) {
            return false
        }
        fallbackUserAgentRetried = true
        currentRequestHeaders = PlayerPlaybackNetworking.withFallbackUserAgent(currentRequestHeaders)
        Log.w(PLAYER_DIAGNOSTIC_TAG, "mpv_ua_fallback_retry httpStatus=$httpStatus")
        val headers = currentRequestHeaders
        ctl { loadCurrentSource(playWhenReady = playWhenReady, startOption = startOption, headers = headers) }
        return true
    }

    // Runs on the mpv-ctl thread only.
    private fun loadCurrentSource(
        playWhenReady: Boolean,
        startOption: String? = null,
        headers: Map<String, String> = currentRequestHeaders,
    ) {
        val sourceUrl = currentSourceUrl ?: return
        recordMpvStage("load_source")
        startupAttemptId.incrementAndGet()
        applyRequestHeaders(headers)
        obsPaused = !playWhenReady
        mpv.setPropertyBoolean("pause", !playWhenReady)
        // Upstream (original-audio-language fix): let mpv re-pick the audio track per source.
        mpv.setPropertyString("aid", "auto")
        // Per source, before loadfile: the next open reads it (mpv manual, options/<name>: "many
        // options require reloading the file for changes to take effect"). Set as a global, not a
        // loadfile per-file option, so retry()/restartFromBeginning()/live rejoin reuse it unchanged.
        mpv.setPropertyString("stream-lavf-o", currentStreamLavfOptions)
        // Upstream ClearKey: FFmpeg's DASH/MP4 demuxers get the keys; global like the headers, so set (or cleared) per file.
        mpv.setPropertyString("demuxer-lavf-o", currentClearKeys?.let(::clearKeyLavfOptions).orEmpty())
        // A refused live open ends END_FILE "loading failed" with no status; FFmpeg's "HTTP error NNN" warning is the
        // only carrier, in module "ffmpeg", which stays silent otherwise (MpvLogLevelPolicy). Ask for it for this open.
        if (isLiveStream) mpv.setPropertyString("msg-level", MpvLogLevelPolicy.specFor(liveOpen = true))
        fileLoaded = false
        // A split source's audio rides the load (MpvExternalAudio): an `audio-add` here is refused by mpv
        // while this loadfile is pending, which left trailers silent.
        val loadOptions = MpvExternalAudio.loadOptions(
            startOption,
            MpvExternalAudio.loadOption(currentSourceAudioUrl?.takeIf { it.isNotBlank() }?.toMpvSource()),
        )
        if (loadOptions != null) {
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace", "-1", loadOptions)
        } else {
            mpv.command("loadfile", sourceUrl.toMpvSource(), "replace")
        }
        currentExternalSubtitles.forEachIndexed { index, subtitle ->
            val flag = if (index == 0) "auto" else "cached"
            withSubtitleHeaderScope {
                mpv.command("sub-add", subtitle.url.toMpvSource(), flag, subtitle.name ?: subtitle.language, subtitle.language)
            }
        }
        mpv.setPropertyBoolean("pause", !playWhenReady)
    }

    fun attachStartupSubtitles() {
        ctl {
            currentExternalSubtitles.forEachIndexed { index, subtitle ->
                val flag = if (index == 0) "auto" else "cached"
                withSubtitleHeaderScope {
                    mpv.command("sub-add", subtitle.url.toMpvSource(), flag, subtitle.name ?: subtitle.language, subtitle.language)
                }
            }
        }
    }

    /**
     * B200: runs a network `sub-add` with the stream's request headers swapped out. mpv's
     * `http-header-fields` is one global option sent on every HTTP request, so an add-on subtitle host
     * would otherwise receive the stream's Cookie / Authorization / token. `sub-add` opens the file
     * synchronously, so the stream headers are restored right after (reconnects still need them).
     * Runs on the mpv-ctl thread only.
     */
    private fun withSubtitleHeaderScope(subtitleHeaders: Map<String, String>? = null, block: () -> Unit) {
        mpv.setPropertyString(
            "http-header-fields",
            serializeHeaderFields(SubtitleCredentialScope.mpvSubtitleRequestHeaders(subtitleHeaders)),
        )
        try {
            block()
        } finally {
            mpv.setPropertyString("http-header-fields", serializeHeaderFields(currentRequestHeaders))
        }
    }

    private fun String.toMpvSource(): String =
        if (!startsWith("file:", ignoreCase = true)) {
            this
        } else {
            runCatching { File(URI(this)).absolutePath }.getOrDefault(this)
        }

    fun setPaused(paused: Boolean) {
        // Optimistic shadow echo so a snapshot() issued right after reflects the intent;
        // mpv's own pause event confirms (or corrects) it moments later.
        obsPaused = paused
        ctl { mpv.setPropertyBoolean("pause", paused) }
    }

    /**
     * The default network changed ([PlaybackNetworkSwitchPolicy]): FFmpeg's socket stays on the old network (a weak
     * Wi-Fi keeps trickling and never times out), so re-open the source on the current one. A live channel rejoins
     * the edge; anything else reloads at the playhead, paused or playing as it was. Position and pause come from the
     * observed shadow; the reload is queued on mpv-ctl like every other mpv write. Never called for a single-use link.
     */
    fun reconnectOnCurrentNetwork() {
        val positionMs = obsPositionMs
        val playing = !obsPaused
        ctl {
            if (currentSourceUrl == null) return@ctl
            loadCurrentSource(
                playWhenReady = playing,
                startOption = MpvStartPosition.loadOption(positionMs, isLiveStream),
            )
        }
    }

    // Route through ctl {} (mpv-ctl queue) so seeks never touch mpv on the main thread — see the ANR fix.
    fun seekToMs(positionMs: Long) {
        ctl { mpv.command("seek", (positionMs.coerceAtLeast(0L) / 1000.0).toString(), "absolute") }
    }

    // Triaged (failure-as-empty rule): an unreadable chapter list only hides the chapter markers;
    // no screen draws it as "nothing here", so the empty fallback is intended.
    suspend fun readChapters(): List<PlayerChapter> {
        if (released.get()) return emptyList()
        val result = CompletableDeferred<List<PlayerChapter>>()
        ctl {
            result.complete(runCatching {
                val count = mpv.getPropertyInt("chapter-list/count") ?: 0
                (0 until count).mapNotNull { index ->
                    val seconds = mpv.getPropertyDouble("chapter-list/$index/time") ?: return@mapNotNull null
                    PlayerChapter((seconds * 1000.0).toLong(), mpv.getPropertyString("chapter-list/$index/title")?.trim()?.takeIf { it.isNotBlank() })
                }
            }.getOrDefault(emptyList()))
        }
        return kotlinx.coroutines.withTimeoutOrNull(3_000L) { result.await() } ?: emptyList()
    }

    // Computed purely from the observed-property shadow — must stay free of mpv calls
    // (runs on the main thread from the poll loop and event dispatches).
    fun snapshot(): PlayerPlaybackSnapshot {
        val paused = obsPaused
        val pausedForCache = obsPausedForCache
        val idle = obsCoreIdle
        val ended = obsEofReached
        val seeking = obsSeeking
        val cacheBufferingState = obsCacheBufferingState
        // Live streams: libmpv reports a finite demuxer-cache extent as "duration", which the
        // shared controls would draw as a bounded VOD scrubber (capped at the cache window).
        // Zero it to match ExoPlayer's TIME_UNSET->0 for live, so no finite timeline is built.
        val durationMs = if (isLiveStream) 0L else obsDurationMs
        val positionMs = obsPositionMs
        val cachePositionMs = obsCachePositionMs
        val isCacheBuffering = cacheBufferingState != null && cacheBufferingState in 0 until 100
        val isLoading = pausedForCache ||
            (!paused && !ended && (seeking || isCacheBuffering || (idle && durationMs <= 0L)))
        // Advance the video-liveness tick at READ time from the mirrored fps (see MpvVideoOutputSignal):
        // estimated-vf-fps stops emitting once steady, so a callback-driven count would plateau on
        // healthy playback and read as a freeze. This matches iOS/desktop, which already poll it.
        obsVideoFrameTicks = MpvVideoOutputSignal.advance(obsVideoFrameTicks, obsEstimatedVfFps, coreIdle = idle)
        return PlayerPlaybackSnapshot(
            isLoading = isLoading,
            isOpening = !fileLoaded,
            isPlaying = !paused && !isLoading && !idle && !ended,
            isEnded = ended,
            durationMs = durationMs,
            positionMs = positionMs,
            bufferedPositionMs = maxOf(positionMs, cachePositionMs),
            playbackSpeed = obsSpeed.toFloat(),
            videoProgressTicks = obsVideoFrameTicks,
            // video-params is present exactly when a video track is decoding, and it is already
            // in the shadow — so "has a picture" costs nothing extra and stays off the main thread.
            hasVideoTrack = obsVideoParams != null,
            voDroppedFrameCount = obsVoDroppedFrames,
            voDelayedFrameCount = obsVoDelayedFrames,
            decodeHealth = decodeHealthSignals(),
            // ponytail: videoWidth/videoHeight left at their 0 defaults. Upstream read them via
            // mpv.getPropertyInt here, but snapshot() runs on the main thread and must stay mpv-free
            // (the ANR fix). To restore PiP aspect ratio, observe video-params/dw,dh in the property
            // shadow (obs*) and read them off-main like the other fields.
        )
    }

    /** B279: the Compose screen's hold decision (PlaybackKeepAwakePolicy); this view's own intent is ANDed with it. */
    @Volatile private var keepAwakeAllowed = true

    /**
     * B279: hold by watch INTENT (NuvioTV ece70e57d), not isPlaying || isLoading: a live stall or reconnect reports
     * neither with no spinner, and Android then dims or enters Ambient Mode mid-channel. Released on the viewer's
     * pause (mpv `pause` is the user's pause; a cache stall is paused-for-cache, not pause) and on end.
     */
    fun shouldKeepScreenOn(): Boolean =
        keepAwakeAllowed && PlaybackKeepAwakePolicy.shouldHold(
            playIntent = true,
            userPaused = obsPaused,
            ended = obsEofReached,
            error = false,
            inBackground = false,
        )

    @Volatile private var appliedVideoZoom: VideoZoom? = null

    /** F13: cache cap + rebuffer cushion for a live channel (runtime-settable mpv options). */
    fun applyLiveBuffer(plan: LiveBufferPlan) = ctl {
        LiveBufferPolicy.mpvProperties(plan).forEach { (name, value) ->
            runCatching { mpv.setPropertyString(name, value) }
        }
    }

    /** F36: video-scale-x/y + video-pan-x/y on the control thread (never mpv on Main). */
    fun applyVideoZoom(zoom: VideoZoom) {
        val normalized = VideoZoomPolicy.normalize(zoom)
        if (appliedVideoZoom == normalized) return
        appliedVideoZoom = normalized
        ctl {
            VideoZoomPolicy.mpvProperties(normalized).forEach { (name, value) ->
                runCatching { mpv.setPropertyString(name, value) }
            }
        }
    }

    fun applyResizeMode(resizeMode: PlayerResizeMode) = ctl {
        when (resizeMode) {
            PlayerResizeMode.Fit -> {
                mpv.setPropertyDouble("panscan", 0.0)
                mpv.setPropertyString("video-aspect-override", "no")
            }
            PlayerResizeMode.Fill -> {
                mpv.setPropertyDouble("panscan", 1.0)
                mpv.setPropertyString("video-aspect-override", "no")
            }
            PlayerResizeMode.Zoom -> {
                mpv.setPropertyDouble("panscan", 0.5)
                mpv.setPropertyString("video-aspect-override", "no")
            }
        }
    }

    fun seekByMs(offsetMs: Long) {
        ctl { mpv.command("seek", (offsetMs / 1000.0).toString(), "relative") }
    }

    /**
     * Stream facts for the info panel, read off the observed-property shadow only — never
     * the mpv core, so this is safe on the main thread (a synchronous mpv_get_property
     * takes the core lock, which a wedged live demuxer holds for seconds).
     *
     * Total by contract: any node access can throw if mpv publishes an unexpected shape,
     * and this is called straight from the UI event that opens the panel.
     */
    fun readStreamInfo(): PlayerStreamInfo = runCatching {
        val tracks = obsTrackList?.asArray()?.toList().orEmpty()
        fun selected(type: String) = tracks.firstOrNull {
            it.nodeString("type") == type && it.nodeBoolean("selected") == true
        }
        val video = selected("video")
        val audio = selected("audio")
        PlayerStreamInfo(
            videoCodec = StreamCodecNames.display(video?.nodeString("codec")),
            videoWidth = obsVideoParams?.nodeInt("w") ?: video?.nodeInt("demux-w"),
            videoHeight = obsVideoParams?.nodeInt("h") ?: video?.nodeInt("demux-h"),
            videoFrameRate = video?.nodeDouble("demux-fps")?.toFloat()?.takeIf { it > 0f },
            // Bits per second, same unit as ExoPlayer's Format.bitrate. Measured first,
            // then the container's average, then the HLS variant's declared rate — the
            // only one many Xtream live channels expose.
            videoBitrate = (
                obsVideoBitrate
                    ?: video?.nodeDouble("demux-bitrate")
                    ?: video?.nodeDouble("hls-bitrate")
                )?.takeIf { it > 0.0 }?.toInt(),
            audioCodec = StreamCodecNames.display(audio?.nodeString("codec")),
            audioChannelCount = audio?.nodeInt("demux-channel-count")
                ?: audio?.nodeInt("audio-channels"),
            audioSampleRate = audio?.nodeInt("demux-samplerate"),
            audioBitrate = (obsAudioBitrate ?: audio?.nodeDouble("demux-bitrate"))
                ?.takeIf { it > 0.0 }?.toInt(),
            playerEngine = ENGINE_LABEL_LIBMPV,
            hdr = obsHdr,
            decodeMode = obsHwdecCurrent?.let { if (it.isBlank()) null else if (it == "no") "sw" else "hw" },
        )
    }.getOrElse {
        Log.w(TAG, "Failed to read libmpv stream info: ${it.message}")
        PlayerStreamInfo(playerEngine = ENGINE_LABEL_LIBMPV)
    }

    fun controller(
        context: Context,
        nowPlayingController: AndroidPlayerNowPlayingController?,
        onRetry: () -> Unit = {},
    ): PlayerEngineController =
        object : PlayerEngineController {
            override val playbackEngine = AndroidPlaybackEngine.Libmpv

            override fun play() = setPaused(false)

            override fun pause() = setPaused(true)

            override fun setKeepAwakeAllowed(allowed: Boolean) {
                keepAwakeAllowed = allowed
                post { keepScreenOn = shouldKeepScreenOn() }
            }

            override fun seekTo(positionMs: Long) = this@NuvioLibmpvView.seekToMs(positionMs)

            override fun seekBy(offsetMs: Long) = this@NuvioLibmpvView.seekByMs(offsetMs)

            override suspend fun getChapters(): List<PlayerChapter> = this@NuvioLibmpvView.readChapters()

            override fun retry() {
                onRetry()
                currentSourceUrl?.let(::resetUserAgentFallback)
                val headers = currentRequestHeaders
                ctl { loadCurrentSource(playWhenReady = true, headers = headers) }
            }

            // mpv drops a seek issued before playback initialises, so reload at 0 instead.
            override fun restartFromBeginning() {
                ctl { loadCurrentSource(playWhenReady = true, startOption = "start=0") }
            }

            /**
             * `video-reload` reinitialises the video track off the demuxer that is already
             * connected, so a wedged decoder is reset without asking the provider for a new
             * link. Queued through [ctl] like every other mpv write — never on Main.
             */
            override fun resetVideoPipeline(): Boolean {
                ctl { mpv.command("video-reload") }
                return true
            }

            // Live pause / rewind: the engine's own demuxer cache is the buffer. Writes queue on mpv-ctl like
            // every other mpv write; the window is read off the property shadow, never from mpv on Main.
            override val supportsLiveBackBuffer: Boolean = true

            override fun setLiveCacheBudget(maxBytes: Long, maxBackBytes: Long, cacheSecs: Long) {
                ctl {
                    // Observing demuxer-cache-state costs a node conversion per change: only once a live
                    // back buffer is actually in use.
                    if (cacheStateObserved.compareAndSet(false, true)) {
                        mpv.observeProperty("demuxer-cache-state", MPV.mpvFormat.MPV_FORMAT_NODE)
                    }
                    MpvLiveCache.properties(maxBytes, maxBackBytes, cacheSecs).forEach { (name, value) ->
                        mpv.setPropertyString(name, value)
                    }
                    Log.i(TAG, "mpv live cache: fwd=$maxBytes back=$maxBackBytes secs=$cacheSecs")
                }
            }

            override fun liveSeekWindow(): LiveSeekWindow? =
                MpvLiveCache.window(obsSeekableRanges, obsPositionMs)

            override fun getStreamInfo(): PlayerStreamInfo = readStreamInfo()

            // Upstream's HDR / bit-depth fields feed the player badges; read from the property shadow
            // (never mpv.* on main).
            override suspend fun getMediaInfo(): PlayerMediaInfo {
                val base = readStreamInfo().toMediaInfo()
                // Triaged: an unreadable HDR flag only drops the badge — empty is the intended fallback.
                val hdr = runCatching {
                    val dolbyVision = obsTrackList?.asArray()?.toList().orEmpty().any {
                        it.nodeString("type") == "video" && it.nodeBoolean("selected") == true &&
                            !it.nodeString("dolby-vision-profile").isNullOrBlank()
                    }
                    buildList {
                        if (dolbyVision) add("DV")
                        when (obsVideoParams?.nodeString("gamma")) {
                            "pq" -> add("HDR10")
                            "hlg" -> add("HLG")
                        }
                    }
                }.getOrDefault(emptyList())
                val pixelFormat = runCatching { obsVideoParams?.nodeString("pixelformat") }.getOrNull().orEmpty()
                val bitDepth = when {
                    pixelFormat.contains("12") -> 12
                    pixelFormat.contains("10") -> 10
                    else -> null
                }
                return base.copy(hdr = hdr, bitDepth = bitDepth)
            }

            override fun setPlaybackSpeed(speed: Float) {
                ctl { mpv.setPropertyDouble("speed", speed.coerceIn(0.25f, 4f).toDouble()) }
            }

            override fun updateNowPlayingMetadata(info: PlayerNowPlayingInfo) {
                nowPlayingController?.updateMetadata(info)
            }

            override fun clearNowPlayingInfo() {
                nowPlayingController?.clear()
            }

            override fun setMuted(muted: Boolean) {
                obsMuted = muted
                ctl { mpv.setPropertyBoolean("mute", muted) }
            }

            override fun getAudioTracks(): List<AudioTrack> =
                extractLibmpvTracks(context, type = "audio").mapIndexed { index, track ->
                    AudioTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                    )
                }

            override fun getSubtitleTracks(): List<SubtitleTrack> =
                extractLibmpvTracks(context, type = "sub").mapIndexed { index, track ->
                    SubtitleTrack(
                        index = index,
                        id = track.id.toString(),
                        label = track.label,
                        language = track.language,
                        isSelected = track.isSelected,
                        isForced = track.isForced,
                        formatBadge = track.formatBadge,
                    )
                }

            override fun selectAudioTrack(index: Int) {
                if (index < 0) {
                    ctl { mpv.setPropertyString("aid", "no") }
                } else {
                    extractLibmpvTracks(context, type = "audio").getOrNull(index)?.let { track ->
                        ctl { mpv.setPropertyInt("aid", track.id) }
                    }
                }
            }

            override fun applyAudioLanguagePreferences(languages: List<String>) {
                ctl {
                    mpv.setPropertyString("alang", languages.joinToString(","))
                    mpv.getPropertyString("aid")?.takeIf { it.toIntOrNull() != null }?.let { currentId ->
                        mpv.setPropertyString("aid", currentId)
                    }
                    mpv.setPropertyString("aid", "auto")
                }
            }

            override fun selectSubtitleTrack(index: Int) {
                if (index < 0) {
                    ctl { mpv.setPropertyString("sid", "no") }
                } else {
                    extractLibmpvTracks(context, type = "sub").getOrNull(index)?.let { track ->
                        ctl { mpv.setPropertyInt("sid", track.id) }
                    }
                }
            }

            override fun setSubtitleUri(url: String) {
                ctl { withSubtitleHeaderScope { mpv.command("sub-add", url, "select") } }
            }

            override fun clearExternalSubtitle() {
                ctl { mpv.setPropertyString("sid", "no") }
            }

            override fun clearExternalSubtitleAndSelect(trackIndex: Int) {
                selectSubtitleTrack(trackIndex)
            }

            override fun applySubtitlePreferences(
                preferredLanguage: String,
                secondaryPreferredLanguage: String?,
                useForcedSubtitles: Boolean,
                autoSelectionApplied: Boolean,
                hasActiveSubtitle: Boolean,
                useCustomSubtitles: Boolean,
            ) = ctl {
                if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
                    return@ctl
                }
                val languages = listOfNotNull(
                    preferredLanguage.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                    secondaryPreferredLanguage?.takeIf { language ->
                        language.isNotBlank() &&
                            !language.equals(SubtitleLanguageOption.NONE, ignoreCase = true) &&
                            !language.equals(SubtitleLanguageOption.FORCED, ignoreCase = true)
                    },
                )
                if (languages.isEmpty()) {
                    mpv.setPropertyString("sid", "no")
                    return@ctl
                }
                runCatching {
                    mpv.setPropertyString("slang", languages.joinToString(","))
                }
            }

            override fun applySubtitleStyle(style: SubtitleStyleState) = ctl {
                appliedSubtitleStyle = style
                mpv.setPropertyString("sub-color", style.textColor.toMpvColor())
                mpv.setPropertyString("sub-bold", if (style.bold) "yes" else "no")
                mpv.setPropertyInt("sub-font-size", style.toMpvSubtitleFontSize())
                // UX61/F47: box, outline and side padding from the shared mapping (background-box, not
                // opaque-box, so the "dim" alpha is honoured; the box also shows with the outline on).
                SubtitleStyleMpvMapping.properties(
                    backgroundColorHex = style.backgroundColor.toMpvColor(),
                    backgroundAlpha = style.backgroundColor.alpha,
                    outlineColorHex = style.outlineColor.toMpvColor(),
                    outlineSize = style.toMpvSubtitleOutlineSize().toDouble(),
                    sideMarginPercent = style.sideMarginPercent,
                ).forEach { (name, value) -> runCatching { mpv.setPropertyString(name, value) } }
                mpv.setPropertyBoolean("sub-filter-sdh", style.stripSdh)
                mpv.setPropertyBoolean("sub-filter-sdh-harder", style.stripSdh)
                // sub-ass-override / sub-scale / sub-pos / ASS bold are owned by updateStyledSubtitle()
                // (upstream ASS styling, cached per value), so they are not written here.
                updateStyledSubtitle()
            }

            override fun setSubtitleDelayMs(delayMs: Int) {
                ctl {
                    mpv.setPropertyDouble(
                        "sub-delay",
                        delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAssStyleCustomization = true

            override val rendersAssNatively = true

            override val supportsAudioDelay = true

            override fun setAudioDelayMs(delayMs: Int) {
                ctl {
                    mpv.setPropertyDouble(
                        "audio-delay",
                        delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS) / 1000.0,
                    )
                }
            }

            override val supportsAudioAmplification = true

            override fun setAudioAmplificationDb(db: Int) {
                ctl {
                    mpv.setPropertyDouble("volume", 100.0 * audioAmplificationGain(db))
                }
            }
        }

    /**
     * Loads the local subtitle file at [path] in place of the external track loaded from
     * [replacedUrl], under that track's label and language. Earlier AutoSync copies are dropped too.
     * Runs on the mpv-ctl queue (never mpv.* on main).
     */
    fun replaceExternalSubtitle(replacedUrl: String, path: String) {
        ctl {
            fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

            val replacedSource = replacedUrl.toMpvSource()
            val earlierCopyPrefix = "${path.substringBeforeLast('/')}/$LIBMPV_AUTOSYNC_FILE_PREFIX"
            val replaced = externalSubtitleTracks()
                .lastOrNull { node -> node.nodeString("external-filename") == replacedSource }
            val title = replaced?.let { node ->
                node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
            }
            val language = replaced?.nodeString("lang")
            when {
                title != null && language != null -> mpv.command("sub-add", path, "cached", title, language)
                title != null -> mpv.command("sub-add", path, "cached", title)
                else -> mpv.command("sub-add", path, "cached")
            }
            externalSubtitleTracks()
                .filter { node ->
                    val filename = node.nodeString("external-filename") ?: return@filter false
                    filename != path &&
                        (filename == replacedSource || filename.startsWith(earlierCopyPrefix))
                }
                .mapNotNull { node -> node.nodeInt("id") }
                .forEach { id -> mpv.command("sub-remove", id.toString()) }
        }
    }

    // --- Upstream audio subtitle sync host (MpvAudioSyncHost), on the fork's threading model ---
    // Reads come from the property shadow (main-safe); mpv writes run on the mpv-ctl queue. The
    // suspend calls wait for their queued block, bounded, so a released or wedged core never hangs
    // the caller (upstream ran these on its own mpvDispatcher).

    override fun currentPlaybackSnapshot(): PlayerPlaybackSnapshot = snapshot()

    override fun selectedAudioLanguage(): String? =
        extractLibmpvTracks(context, type = "audio").firstOrNull { it.isSelected }?.language

    fun setSubtitleDelayMs(delayMs: Int) {
        ctl {
            mpv.setPropertyDouble(
                "sub-delay",
                delayMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS) / 1000.0,
            )
        }
    }

    private suspend fun <T> ctlResult(block: () -> T?): T? {
        if (released.get()) return null
        val result = CompletableDeferred<T?>()
        ctl { result.complete(runCatching(block).getOrNull()) }
        return withTimeoutOrNull(MPV_CTL_RESULT_TIMEOUT_MS) { result.await() }
    }

    /**
     * Adds [path] (a retimed copy of a subtitle) as a new external track and selects it, then
     * removes [replaceTrackId], an earlier copy, so repeated retiming doesn't pile up tracks.
     * Returns the new track's id, or null when it could not be added.
     */
    override suspend fun replaceAudioSyncSubtitle(
        replacedUrl: String?,
        path: String,
        title: String?,
        language: String?,
        replaceTrackId: Int?,
    ): Int? {
        if (path.isBlank()) return null
        return ctlResult {
            runCatching {
                fun externalSubtitleTracks() = mpv.getPropertyNode("track-list")?.asArray()?.toList().orEmpty()
                    .filter { node -> node.nodeString("type") == "sub" && node.nodeBoolean("external") == true }

                val wasPaused = mpv.getPropertyBoolean("pause") ?: false
                val replacedSource = replacedUrl?.toMpvSource()
                val replaced = replacedSource?.let { source ->
                    externalSubtitleTracks()
                        .lastOrNull { node -> node.nodeString("external-filename") == source }
                }
                val safeTitle = title?.takeIf { it.isNotBlank() }
                    ?: replaced?.let { node ->
                        node.nodeString("title") ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    }
                val safeLanguage = language?.takeIf { it.isNotBlank() } ?: replaced?.nodeString("lang")
                when {
                    safeTitle != null && safeLanguage != null ->
                        mpv.command("sub-add", path, "select", safeTitle, safeLanguage)
                    safeTitle != null -> mpv.command("sub-add", path, "select", safeTitle)
                    else -> mpv.command("sub-add", path, "select")
                }
                mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                val added = mpv.getPropertyString("sid")?.toIntOrNull()
                if (replaceTrackId != null && replaceTrackId != added) {
                    runCatching { mpv.command("sub-remove", replaceTrackId.toString()) }
                }
                // Drop the original URL track so libmpv's track-list doesn't show a duplicate entry.
                if (replacedSource != null) {
                    externalSubtitleTracks()
                        .filter { node ->
                            val id = node.nodeInt("id") ?: return@filter false
                            val filename = node.nodeString("external-filename") ?: return@filter false
                            id != added && filename == replacedSource
                        }
                        .mapNotNull { node -> node.nodeInt("id") }
                        .forEach { id -> runCatching { mpv.command("sub-remove", id.toString()) } }
                }
                if (!wasPaused) mpv.setPropertyBoolean("pause", false)
                updateStyledSubtitle()
                added
            }.getOrElse {
                Log.w(TAG, "Failed to replace audio-synced external subtitle: ${it.message}")
                null
            }
        }
    }

    override suspend fun restoreOriginalAudioSyncSubtitle(
        trackId: Int,
        originalUrl: String?,
        title: String?,
        language: String?,
    ) {
        ctlResult {
            runCatching {
                if (originalUrl != null && mpv.getPropertyString("sid")?.toIntOrNull() == trackId) {
                    val safeTitle = title?.takeIf { it.isNotBlank() }
                    val safeLanguage = language?.takeIf { it.isNotBlank() }
                    val source = originalUrl.toMpvSource()
                    when {
                        safeTitle != null && safeLanguage != null ->
                            mpv.command("sub-add", source, "select", safeTitle, safeLanguage)
                        safeTitle != null -> mpv.command("sub-add", source, "select", safeTitle)
                        else -> mpv.command("sub-add", source, "select")
                    }
                    mpv.setPropertyBoolean("sub-visibility", !styledSubtitleVisible)
                }
                mpv.command("sub-remove", trackId.toString())
                updateStyledSubtitle()
            }.onFailure {
                Log.w(TAG, "Failed to restore original external subtitle: ${it.message}")
            }
        }
    }

    private fun applyRequestHeaders(headers: Map<String, String>) {
        // Upstream gives every source a browser agent when it names none (extractMpvUserAgentAndHeaders). Fork: only a
        // source the UA guard allows; an IPTV / live / single-use / media-server source sends exactly what it did
        // before the sync: its own header, else libmpv's agent (restored, since `user-agent` outlives the file).
        val userAgent = if (userAgentFallbackAllowed) {
            extractMpvUserAgentAndHeaders(headers).first
        } else {
            headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value?.trim()
                ?.takeIf { it.isNotEmpty() } ?: engineUserAgent
        }
        if (!userAgent.isNullOrBlank()) {
            mpv.setPropertyString("user-agent", userAgent)
        }
        mpv.setPropertyString("http-header-fields", serializeHeaderFields(headers))
    }

    // Upstream d45916e1b: a backslash is mpv's list escape too, so it is escaped before the commas.
    private fun serializeHeaderFields(headers: Map<String, String>): String = headers
        .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        .map { (key, value) -> "${key}: $value".replace("\\", "\\\\").replace(",", "\\,") }
        .joinToString(",")

    private fun extractLibmpvTracks(context: Context, type: String): List<LibmpvTrack> {
        val nodes = obsTrackList?.asArray()?.toList().orEmpty()
        return nodes
            .filter { node -> node.nodeString("type") == type }
            .mapIndexedNotNull { index, node ->
                val id = node.nodeInt("id") ?: return@mapIndexedNotNull null
                val codec = node.nodeString("codec")
                val isSubtitle = type == "sub"
                val rawLabel = node.nodeString("title")
                    ?: node.nodeString("external-filename")?.substringAfterLast('/')
                    ?: codec.takeUnless { isSubtitle }
                val language = node.nodeString("lang") ?: normalizeLanguageCode(rawLabel)
                val languageLabel = language.takeIf { isSubtitle }?.let(::languageLabelResForCode)
                val label = rawLabel?.takeIf { it.isNotBlank() }
                    ?: languageLabel?.let { runBlocking { getString(it) } }
                    ?: runBlocking { getString(Res.string.compose_player_track_number, index + 1) }
                LibmpvTrack(
                    id = id,
                    label = label,
                    language = language,
                    isSelected = node.nodeBoolean("selected") ?: false,
                    isForced = inferForcedSubtitleTrack(
                        label = label,
                        language = language,
                        trackId = id.toString(),
                        hasForcedSelectionFlag = node.nodeBoolean("forced") ?: false,
                    ),
                    formatBadge = if (isSubtitle) subtitleFormatBadgeForCodec(codec) else null,
                )
            }
    }
}

private const val MPV_DESTROY_WATCHDOG_MS = 20_000L

/** Bound on waiting for a queued mpv-ctl block that returns a value (audio-sync subtitle swaps). */
private const val MPV_CTL_RESULT_TIMEOUT_MS = 5_000L

/** The audio clock is "flat" (decode-health) once `audio-pts` has not moved for this long. */
private const val DECODE_HEALTH_AUDIO_FLAT_MS = 2_000L

private data class LibmpvTrack(
    val id: Int,
    val label: String,
    val language: String?,
    val isSelected: Boolean,
    val isForced: Boolean,
    val formatBadge: SubtitleFormatBadge?,
)

/**
 * TS extractor flags for IPTV streams, including raw live MPEG-TS.
 *
 * IPTV live `.ts` streams frequently lack Access Unit Delimiters and IDR keyframes at the join
 * point — you connect mid-GOP, because the stream has been running for hours. Left to its defaults
 * ExoPlayer waits for a keyframe that never arrives and buffers forever without reaching READY.
 * That symptom is the entire reason mobile used to force libmpv for live, and forcing libmpv is
 * what dragged live through libplacebo (one leaked sync-file fd per frame, EMFILE in ~22 minutes)
 * and a flat 96MB mpv demuxer cache sized on API level rather than device memory.
 *
 * [DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS] tells the extractor to find frame
 * boundaries itself; [DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES] lets it start on
 * a non-IDR frame. NuvioTV sets exactly these two and dropped its own live force-libmpv as a
 * result; StreamVault (media3-only, no mpv at all) sets them plus MODE_SINGLE_PMT.
 *
 * The pre-existing HDMV DTS flag is retained — some providers' audio depends on it.
 * Pinned by LiveTsExtractorFlagsTest, because removing a flag here breaks live SILENTLY: no crash,
 * no error, just an infinite spinner.
 */
internal const val LIVE_TS_EXTRACTOR_FLAGS: Int =
    DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS or
        DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
        DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM

/** Demuxer cache budget: the forward window plus the seek-back window, in bytes. */
internal data class MpvDemuxerBytes(val maxBytes: Long, val maxBackBytes: Long)

/**
 * mpv demuxer cache per memory tier. Pure so the numbers are testable.
 *
 * Replaces an API-level gate inherited from mpv-android (64MiB ≥ O_MR1, else 32) that gave a
 * 2GB phone the same 96MiB native allocation as an S24 Ultra. Tier subsumes the API gate:
 * pre-27 hardware is LOW-tier hardware. Same locked numbers as NuvioTV's `demuxerBytesFor`;
 * MID/HIGH keep the field-proven 64+32MiB split. The back buffer is the first thing cut
 * because mpv fills it to its cap on network streams ("it will simply use as much memory
 * this option allows" — options.rst, v0.41.0) and docked live never seeks into it — rewind
 * is catch-up, a separate stream. Research: research/mpv-demuxer-cache-tiering.md.
 */
internal fun demuxerBytesFor(tier: MemoryTier): MpvDemuxerBytes = when (tier) {
    MemoryTier.LOW -> MpvDemuxerBytes(
        maxBytes = 48L * 1024L * 1024L,
        maxBackBytes = 16L * 1024L * 1024L,
    )
    MemoryTier.MID, MemoryTier.HIGH -> MpvDemuxerBytes(
        maxBytes = 64L * 1024L * 1024L,
        maxBackBytes = 32L * 1024L * 1024L,
    )
}

/**
 * ExoPlayer's media buffer is plain byte[] on the Java heap. A flat 100MB target was ~40% of
 * the 256MB growth limit most phones grant this app (no largeHeap), and the field showed the
 * consequence: OutOfMemoryError at the growth limit on flagships and low_memory_kills on
 * everything else, minutes into a stream. Budget a quarter of the real heap instead, and less
 * on LOW-tier devices — the shared [MemoryTier] selector (isLowRamDevice OR memoryClass ≤ 192)
 * rather than the raw flag, so low-memory-class devices that never set it are covered too.
 */
private fun playerTargetBufferBytes(): Int = playerTargetBufferBytes(
    tier = MemoryPortAccess.current().baseTier(),
    maxHeapBytes = Runtime.getRuntime().maxMemory(),
)

internal fun playerTargetBufferBytes(tier: MemoryTier, maxHeapBytes: Long): Int {
    if (tier == MemoryTier.LOW) return 24 * 1024 * 1024
    return (maxHeapBytes / 4)
        .coerceIn(24L * 1024 * 1024, 64L * 1024 * 1024)
        .toInt()
}

/**
 * Upstream (d45916e1b): splits `User-Agent` out of [headers] so libmpv receives it via its dedicated `user-agent`
 * property (defaulting to [PlayerPlaybackNetworking.DEFAULT_USER_AGENT]) and never duplicates it inside
 * `http-header-fields`. Fork: used only for sources the UA guard allows (see NuvioLibmpvView.applyRequestHeaders).
 */
internal fun extractMpvUserAgentAndHeaders(
    headers: Map<String, String>,
): Pair<String, Map<String, String>> {
    var userAgent: String? = null
    val otherHeaders = LinkedHashMap<String, String>(headers.size)
    headers.forEach { (rawKey, rawValue) ->
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) return@forEach
        if (key.equals("User-Agent", ignoreCase = true)) {
            userAgent = value
        } else {
            otherHeaders[key] = value
        }
    }
    return (userAgent ?: PlayerPlaybackNetworking.DEFAULT_USER_AGENT) to otherHeaders
}

private const val LIBMPV_MAX_VOLUME_PERCENT = 400

/** Bound on the off-main codec-context read for an error message; past it the message ships without it. */
private const val MPV_CODEC_CONTEXT_TIMEOUT_MS = 1_500L

private fun Int.logIfMpvError(option: String) {
    if (this < 0) Log.w(TAG, "libmpv option failed: $option status=$this")
}

private fun Double?.toMillis(): Long =
    this?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() } ?: 0L

private fun MPVNode.nodeString(key: String): String? =
    runCatching { this[key]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }

private fun MPVNode.nodeInt(key: String): Int? =
    runCatching { this[key]?.asInt()?.toInt() }.getOrNull()

private fun MPVNode.nodeBoolean(key: String): Boolean? =
    runCatching { this[key]?.asBoolean() }.getOrNull()

private fun MPVNode.nodeDouble(key: String): Double? =
    runCatching { this[key]?.asDouble() }.getOrNull()

/** `demuxer-cache-state.seekable-ranges` as plain ranges (seconds), so no MPVNode outlives the event callback. */
// Triaged: an unparsable cache state means no seekable window yet; empty is the intended fallback.
private fun MPVNode.seekableRanges(): List<MpvLiveCache.Range> = runCatching {
    this["seekable-ranges"]?.asArray()?.toList().orEmpty().mapNotNull { node ->
        val start = node.nodeDouble("start")
        val end = node.nodeDouble("end")
        if (start != null && end != null) MpvLiveCache.Range(start, end) else null
    }
}.getOrDefault(emptyList())

private fun androidx.compose.ui.graphics.Color.toMpvColor(): String {
    val argb = toArgb()
    val alpha = (argb ushr 24) and 0xff
    val red = (argb shr 16) and 0xff
    val green = (argb shr 8) and 0xff
    val blue = argb and 0xff
    return "#%02X%02X%02X%02X".format(alpha, red, green, blue)
}

private fun SubtitleStyleState.toMpvSubtitleFontSize(): Int =
    (fontSizeSp * MPV_SUBTITLE_FONT_SIZE_SCALE).toInt().coerceIn(
        MPV_SUBTITLE_FONT_SIZE_MIN,
        MPV_SUBTITLE_FONT_SIZE_MAX,
    )

private fun SubtitleStyleState.toMpvSubtitleOutlineSize(): Int =
    if (!outlineEnabled) 0 else (outlineWidth * MPV_SUBTITLE_OUTLINE_SIZE_SCALE).toInt().coerceAtLeast(1)

private const val MPV_SUBTITLE_FONT_SIZE_SCALE = 55.0 / 18.0
private const val MPV_SUBTITLE_FONT_SIZE_MIN = 36
private const val MPV_SUBTITLE_FONT_SIZE_MAX = 183
private const val MPV_SUBTITLE_OUTLINE_SIZE_SCALE = 1.5

private fun ExoPlayer.snapshot(decodeHealth: ExoDecodeHealth? = null): PlayerPlaybackSnapshot {
    val (videoWidth, videoHeight) = videoDimensions()
    val isLoading = playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING
    return PlayerPlaybackSnapshot(
        isLoading = isLoading,
        // Tracks are known once the source is opened and its container read.
        isOpening = isLoading && currentTracks.isEmpty,
        isPlaying = isPlaying,
        isEnded = playbackState == Player.STATE_ENDED,
        durationMs = duration.coerceAtLeast(0L),
        positionMs = currentPosition.coerceAtLeast(0L),
        bufferedPositionMs = bufferedPosition.coerceAtLeast(0L),
        playbackSpeed = playbackParameters.speed,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        // The renderer's own count of frames it put on screen — the one playback signal audio
        // cannot keep alive, and the direct analogue of libvlc's `i_displayed_pictures`.
        videoProgressTicks = videoDecoderCounters?.renderedOutputBufferCount?.toLong() ?: 0L,
        hasVideoTrack = videoFormat != null,
        decodeHealth = decodeHealth?.signals(this),
    )
}

private fun ExoPlayer.videoDimensions(): Pair<Int, Int> {
    val format = videoFormat ?: return videoSize.width to videoSize.height
    val hasCrop = format.decodedWidth != Format.NO_VALUE &&
        format.decodedHeight != Format.NO_VALUE &&
        (format.decodedWidth > format.width || format.decodedHeight > format.height)
    val baseWidth = if (hasCrop) format.width else (format.width.takeIf { it > 0 } ?: videoSize.width)
    val baseHeight = if (hasCrop) format.height else (format.height.takeIf { it > 0 } ?: videoSize.height)
    val ratio = format.pixelWidthHeightRatio
    return if (ratio != 1f) (baseWidth * ratio).roundToInt() to baseHeight else baseWidth to baseHeight
}

/** B279: watch intent (PlaybackKeepAwakePolicy), so an IDLE re-prepare between reconnect attempts keeps the hold. */
private fun ExoPlayer.shouldKeepPlayerScreenOn(allowed: Boolean = true): Boolean =
    allowed && PlaybackKeepAwakePolicy.shouldHold(
        playIntent = true,
        userPaused = !playWhenReady,
        ended = playbackState == Player.STATE_ENDED,
        error = playerError != null,
        inBackground = false,
    )

private data class TrackSelectionSnapshot(
    val trackType: Int,
    val index: Int,
    val id: String?,
    val language: String?,
    val label: String?,
    val sampleMimeType: String?,
    val codecs: String?,
    val channelCount: Int,
    val roleFlags: Int,
)

private fun ExoPlayer.captureSelectedTrack(trackType: Int): TrackSelectionSnapshot? {
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        if (group.isSelected) {
            val format = group.mediaTrackGroup.getFormat(0)
            return TrackSelectionSnapshot(
                trackType = trackType,
                index = idx,
                id = format.id,
                language = format.language,
                label = format.label,
                sampleMimeType = format.sampleMimeType,
                codecs = format.codecs,
                channelCount = format.channelCount,
                roleFlags = format.roleFlags,
            )
        }
        idx++
    }
    return null
}

private fun ExoPlayer.restoreTrackSelection(selection: TrackSelectionSnapshot): Boolean {
    selection.id?.takeIf { it.isNotBlank() }?.let { id ->
        val restored = selectTrackByPredicate(selection.trackType, "id=$id") { _, format ->
            format.id == id
        }
        if (restored) {
            return true
        }
    }

    selection.label?.takeIf { it.isNotBlank() }?.let { label ->
        val restored = selectTrackByPredicate(selection.trackType, "label=$label") { _, format ->
            format.label.equals(label, ignoreCase = true) &&
                (selection.language.isNullOrBlank() ||
                    format.language.equals(selection.language, ignoreCase = true))
        }
        if (restored) {
            return true
        }
    }

    val technicalMatchIndexes = mutableListOf<Int>()
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != selection.trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (
            !selection.language.isNullOrBlank() &&
            format.language.equals(selection.language, ignoreCase = true) &&
            format.sampleMimeType == selection.sampleMimeType &&
            format.codecs == selection.codecs &&
            format.channelCount == selection.channelCount &&
            format.roleFlags == selection.roleFlags
        ) {
            technicalMatchIndexes.add(idx)
        }
        idx++
    }
    if (technicalMatchIndexes.size == 1) {
        return selectTrackByIndex(selection.trackType, technicalMatchIndexes.first())
    }

    return selectTrackByIndex(selection.trackType, selection.index)
}

/**
 * The server refused the URL itself rather than the content being unplayable: 401/403 (token
 * expired, session taken over by another device, stream no longer authorised) or 410 (gone).
 *
 * These must NOT trigger the libmpv failover — libmpv would be handed the same dead link — and
 * must reach the screen so the expired-link recovery can mint a fresh one.
 */
private fun PlaybackException.isLinkAuthFailure(): Boolean {
    var current: Throwable? = cause
    while (current != null) {
        if (current is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            return current.responseCode == 401 || current.responseCode == 403 || current.responseCode == 410
        }
        current = current.cause
    }
    return false
}

/**
 * A short, host-free suffix naming the cause the engine's own text drops ("Source error" says nothing
 * about a 403): `(HTTP 403)` for a refused link, `(network error)` for a connection that never got an
 * answer. The Live TV error pill reads it to say why a channel did not play (UX191); it carries only a
 * status code, never a URL or header.
 */
private fun PlaybackException.failureHint(): String {
    var current: Throwable? = cause
    while (current != null) {
        if (current is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            return " (HTTP ${current.responseCode})"
        }
        current = current.cause
    }
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> " (network error)"
        else -> ""
    }
}

private fun PlaybackException.isDecoderFailure(): Boolean =
    errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    )

private fun PlayerResizeMode.toExoResizeMode(): Int =
    when (this) {
        PlayerResizeMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PlayerResizeMode.Fill -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        PlayerResizeMode.Zoom -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

private fun PlayerView.syncLibassOverlay(
    player: ExoPlayer,
    enabled: Boolean,
    renderMode: String = "VIDEO_EFFECT",
    tunnelingEnabled: Boolean = false,
) {
    // Atlas pipeline always draws through AssSubtitleSurfaceView in the top-level overlay container.
    val containerId = R.id.libass_overlay_container_gl
    val overlayContainer = findViewById<android.widget.FrameLayout>(containerId) ?: return
    // Overlay is needed only in OVERLAY render mode or tunneled playback.
    // VIDEO_EFFECT draws subtitles directly onto each video frame - no overlay needed.
    val needsOverlay = enabled && (renderMode == "OVERLAY" || tunnelingEnabled)
    val boundPlayer = getTag(R.id.libass_overlay_bound_player) as? ExoPlayer
    val hasOverlayChild = overlayContainer.hasAssOverlayChild()

    if (!needsOverlay) {
        if (hasOverlayChild) {
            overlayContainer.removeAssOverlayChildren()
        }
        if (boundPlayer != null) {
            boundPlayer.getAssHandlerCompat()?.videoFrameCallback = null
            setTag(R.id.libass_overlay_bound_player, null)
        }
        return
    }

    val assHandler = player.getAssHandlerCompat() ?: return
    if (boundPlayer === player && hasOverlayChild) {
        return
    }

    overlayContainer.removeAssOverlayChildren()
    val assSubtitleView = AssSubtitleSurfaceView(overlayContainer.context, assHandler)
    // Wire video frame callback to drive subtitle rendering.
    // The primary path (VideoFrameMetadataListener) provides vsync-pinned timing.
    // When it doesn't fire (tunneled playback), AssPositionRenderer in the
    // RenderersFactory provides position-based fallback on every render loop.
    assHandler.videoFrameCallback = { presentationTimeUs, releaseTimeNs ->
        assSubtitleView.requestRender(presentationTimeUs, releaseTimeNs)
    }
    overlayContainer.addView(
        assSubtitleView,
        android.widget.FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    )
    setTag(R.id.libass_overlay_bound_player, player)
    post { syncLibassOverlayGeometry() }
}
private fun android.widget.FrameLayout.hasAssOverlayChild(): Boolean {
    for (index in 0 until childCount) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            return true
        }
    }
    return false
}

private fun android.widget.FrameLayout.removeAssOverlayChildren() {
    for (index in childCount - 1 downTo 0) {
        if (getChildAt(index) is AssSubtitleSurfaceView) {
            removeViewAt(index)
        }
    }
}

/**
 * F36 on ExoPlayer: scale/translate the video SurfaceView. Since Android N a SurfaceView honours its
 * view transform (AOSP SurfaceView class docs), so no TextureView is needed. The surface is scaled,
 * not the content frame, because the SubtitleView lives in that frame and must not zoom with the
 * picture; the frame stops clipping so a widened 4:3 picture can grow into the letterbox bars, and
 * the PlayerView (screen bounds) still clips. Re-applied on layout: the pan is a fraction of the size.
 */
private fun PlayerView.applyVideoZoom(zoom: VideoZoom) {
    val surface = videoSurfaceView ?: return
    val normalized = VideoZoomPolicy.normalize(zoom)
    (surface.parent as? android.view.ViewGroup)?.clipChildren = normalized == VideoZoom.IDENTITY
    val listener = zoomListeners.getOrPut(surface) {
        ZoomLayoutListener().also(surface::addOnLayoutChangeListener)
    }
    listener.zoom = normalized
    listener.apply(surface)
}

/** Keeps the zoom transform in step with the surface size; state lives here, not in view tags. */
private class ZoomLayoutListener : android.view.View.OnLayoutChangeListener {
    var zoom: VideoZoom = VideoZoom.IDENTITY

    fun apply(view: android.view.View) {
        val t = VideoZoomPolicy.surfaceTransform(zoom, view.width, view.height)
        if (view.width > 0) view.pivotX = view.width / 2f
        if (view.height > 0) view.pivotY = view.height / 2f
        view.scaleX = t.scaleX
        view.scaleY = t.scaleY
        view.translationX = t.translationX
        view.translationY = t.translationY
    }

    override fun onLayoutChange(
        v: android.view.View, left: Int, top: Int, right: Int, bottom: Int,
        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
    ) = apply(v)
}

/** F47 side padding on ExoPlayer's SubtitleView, kept in step with its width. */
private class SubtitleMarginListener : android.view.View.OnLayoutChangeListener {
    var percent: Int = 0

    fun apply(view: android.view.View) {
        val pad = SubtitleSideMargin.paddingPx(view.width, percent)
        if (view.paddingLeft != pad || view.paddingRight != pad) {
            view.setPadding(pad, view.paddingTop, pad, view.paddingBottom)
        }
    }

    override fun onLayoutChange(
        v: android.view.View, left: Int, top: Int, right: Int, bottom: Int,
        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
    ) {
        // Padding changes re-layout; only react to a width change, posted to avoid a layout loop.
        if (right - left != oldRight - oldLeft) v.post { apply(v) }
    }
}

// Main-thread only (View callbacks); weak keys so a released PlayerView is not kept alive.
private val zoomListeners = java.util.WeakHashMap<android.view.View, ZoomLayoutListener>()
private val subtitleMarginListeners = java.util.WeakHashMap<android.view.View, SubtitleMarginListener>()

private fun SubtitleView.applySideMargin(sideMarginPercent: Int) {
    val listener = subtitleMarginListeners.getOrPut(this) {
        SubtitleMarginListener().also(::addOnLayoutChangeListener)
    }
    listener.percent = sideMarginPercent
    listener.apply(this)
}

private fun PlayerView.releaseLibassOverlay() {
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.removeAssOverlayChildren()
    setTag(R.id.libass_overlay_bound_player, null)
}

private const val PIP_FALLBACK_SUBTITLE_SCALE = 0.4f

/** Height of a fitted video inside [viewSize], or null if either size is unknown. */
private fun displayedVideoHeightPx(viewSize: IntSize, videoSize: VideoSize): Float? {
    if (viewSize.width <= 0 || viewSize.height <= 0 || videoSize.width <= 0 || videoSize.height <= 0) return null
    val videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
    return minOf(viewSize.height.toFloat(), viewSize.width / videoAspect)
}

/**
 * Remembers the last subtitle style applied to a [PlayerView] so the style is not set again on
 * every snapshot.
 */
private class SubtitleStyleGuard {
    private var view: PlayerView? = null
    private var style: SubtitleStyleState? = null
    private var pipVideoHeightPx: Float? = null

    fun shouldApply(view: PlayerView, style: SubtitleStyleState, pipVideoHeightPx: Float?): Boolean {
        if (this.view === view && this.style == style && this.pipVideoHeightPx == pipVideoHeightPx) {
            return false
        }
        this.view = view
        this.style = style
        this.pipVideoHeightPx = pipVideoHeightPx
        return true
    }
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */

private fun transformedChildBoundsInParent(child: View): android.graphics.RectF? {
    if (child.width <= 0 || child.height <= 0) return null
    return android.graphics.RectF(0f, 0f, child.width.toFloat(), child.height.toFloat()).also { bounds ->
        child.matrix.mapRect(bounds)
        bounds.offset(child.left.toFloat(), child.top.toFloat())
    }
}

private data class LibassOverlayMargins(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int
)

private fun libassOverlayMargins(
    overlayWidth: Int,
    overlayHeight: Int,
    videoBounds: android.graphics.RectF
): LibassOverlayMargins? {
    if (
        overlayWidth <= 0 || overlayHeight <= 0 ||
        !videoBounds.left.isFinite() || !videoBounds.top.isFinite() ||
        !videoBounds.right.isFinite() || !videoBounds.bottom.isFinite() ||
        videoBounds.width() <= 0f || videoBounds.height() <= 0f
    ) {
        return null
    }
    return LibassOverlayMargins(
        top = videoBounds.top.roundToInt(),
        bottom = (overlayHeight - videoBounds.bottom).roundToInt(),
        left = videoBounds.left.roundToInt(),
        right = (overlayWidth - videoBounds.right).roundToInt()
    )
}

/**
 * Computes the distance from the libass overlay frame to the visible video rectangle
 * using the actual transformed bounds of exo_content_frame, then applies them to
 * AssHandler. Only runs when the overlay SurfaceView exists (OVERLAY render mode).
 */
private fun PlayerView.syncLibassOverlayGeometry() {
    val overlay = findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
    val assOverlayView = overlay?.findAssOverlayChild()
    val contentFrame = findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
    val exoPlayer = player as? ExoPlayer
    val assHandler = exoPlayer?.getAssHandlerCompat()

    if (assOverlayView == null || assHandler == null || contentFrame == null) return

    val overlayWidth = overlay?.width ?: 0
    val overlayHeight = overlay?.height ?: 0
    val videoBounds = transformedChildBoundsInParent(contentFrame) ?: return
    val margins = libassOverlayMargins(overlayWidth, overlayHeight, videoBounds) ?: return

    assHandler.setMargins(margins.top, margins.bottom, margins.left, margins.right)
    assHandler.setUseMargins(false)
    assOverlayView.invalidateSubtitles()
}

private fun android.widget.FrameLayout.findAssOverlayChild(): AssSubtitleSurfaceView? {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child is AssSubtitleSurfaceView) {
            return child
        }
    }
    return null
}

/**
 * [pipVideoHeightPx] is null outside PiP. In PiP it is the video height outside PiP (0 if unknown),
 * so subtitles shrink and grow with the video exactly as it is shown full screen.
 */
private fun PlayerView.applySubtitleStyle(style: SubtitleStyleState, pipVideoHeightPx: Float? = null) {
    subtitleView?.applySideMargin(style.sideMarginPercent)
    (player as? ExoPlayer)?.getAssHandlerCompat()?.applyAssFontScaleCompat(style.assScale.toFloat())
    findViewById<android.widget.FrameLayout>(R.id.libass_overlay_container_gl)
        ?.findAssOverlayChild()
        ?.invalidateSubtitles()
    subtitleView?.apply {
        val baseBottomPaddingFraction = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION * 2f / 3f
        val offsetFraction = (style.bottomOffset / 1000f).coerceIn(0f, 0.2f)
        val bottomPaddingFraction = (baseBottomPaddingFraction + offsetFraction).coerceIn(0f, 0.4f)

        setApplyEmbeddedStyles(false)
        setApplyEmbeddedFontSizes(false)
        setBottomPaddingFraction(bottomPaddingFraction)
        setStyle(
            // F47: the background is drawn as ONE box per cue (window colour, inner horizontal
            // padding built in + SubtitleBoxPadding), like libmpv's background-box — not as tight
            // per-line strips. Media3 draws it with square corners; it has no corner radius.
            CaptionStyleCompat(
                style.textColor.toArgb(),
                android.graphics.Color.TRANSPARENT,
                style.backgroundColor.toArgb(),
                if (style.outlineEnabled) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                style.outlineColor.toArgb(),
                if (style.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT,
            )
        )
        val fontSizeSp = style.fontSizeSp.toFloat()
        when {
            pipVideoHeightPx == null -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp)
            // The PiP window matches the video, so a fraction of its height follows window resizes.
            pipVideoHeightPx > 0f -> setFractionalTextSize(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSizeSp, resources.displayMetrics) /
                    pipVideoHeightPx,
            )
            // Full-screen size unknown: fall back to a fixed PiP scale.
            else -> setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp * PIP_FALLBACK_SUBTITLE_SCALE)
        }
    }
}

/**
 * A downloaded file is read from disk, so it needs a much smaller buffer than a stream.
 * `content:` URIs that do not come from a download provider point at local files too.
 */
private fun MediaItem.isLocalFileSource(): Boolean {
    val uri = localConfiguration?.uri ?: return false
    return when (uri.scheme?.lowercase()) {
        "file" -> true
        "content" -> !uri.authority.orEmpty().contains("downloads", ignoreCase = true)
        else -> false
    }
}

/**
 * Cheap fingerprint of the player's audio groups and their selection. The full track list is
 * only rebuilt when this signature changes, so the runtime tick does not allocate a new list.
 */
private fun ExoPlayer.audioTrackSignature(): String {
    val signature = StringBuilder()
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        signature.append(group.length).append(':')
            .append(group.isSelected).append(':')
        val trackCount = group.mediaTrackGroup.length
        if (trackCount > 0) {
            val format = group.mediaTrackGroup.getFormat(0)
            signature.append(format.id).append(':').append(format.language)
        }
        signature.append(';')
    }
    return signature.toString()
}

/** Caches the audio track list and rebuilds it only when the track signature changes. */
private class AudioTrackCache {
    private var signature: String? = null
    private var tracks: List<AudioTrack> = emptyList()

    fun tracks(player: ExoPlayer, context: Context): List<AudioTrack> {
        val currentSignature = player.audioTrackSignature()
        if (currentSignature != signature) {
            signature = currentSignature
            tracks = player.extractAudioTracks(context)
        }
        return tracks
    }
}

private fun ExoPlayer.extractAudioTracks(context: Context): List<AudioTrack> {
    val tracks = mutableListOf<AudioTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val label = trackNameProvider.getTrackName(format).takeIf { it.isNotBlank() }
            ?: runBlocking { getString(Res.string.compose_player_track_number, idx + 1) }
        tracks.add(
            AudioTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = label,
                language = format.language,
                isSelected = group.isSelected,
            )
        )
        idx++
    }
    return tracks
}

private fun ExoPlayer.applySubtitleTrackPreferences(
    preferredLanguage: String,
    useForcedSubtitles: Boolean,
    autoSelectionApplied: Boolean,
    hasActiveSubtitle: Boolean,
    useCustomSubtitles: Boolean,
) {
    if ((hasActiveSubtitle || useCustomSubtitles) && autoSelectionApplied) {
        return
    }

    val builder = trackSelectionParameters.buildUpon()
    val resolvedPreferred = exoPreferredTextLanguage(preferredLanguage)

    if (resolvedPreferred == null) {
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        builder.setPreferredTextLanguage(null)
    } else {
        val userDisabledSubtitles = autoSelectionApplied && !hasActiveSubtitle
        val shouldSuppressExoAutoSelect = useForcedSubtitles && !autoSelectionApplied
        if (!userDisabledSubtitles && !shouldSuppressExoAutoSelect) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        }
        if (!shouldSuppressExoAutoSelect) {
            builder.setPreferredTextLanguage(resolvedPreferred)
        }
    }

    val currentFlags = trackSelectionParameters.ignoredTextSelectionFlags
    val newFlags = if (!useForcedSubtitles) {
        currentFlags or C.SELECTION_FLAG_FORCED
    } else {
        currentFlags and C.SELECTION_FLAG_FORCED.inv()
    }
    builder.setIgnoredTextSelectionFlags(newFlags)
    trackSelectionParameters = builder.build()
}

private fun exoPreferredTextLanguage(preferredLanguage: String): String? {
    val normalized = normalizeLanguageCode(preferredLanguage) ?: return null
    return when (normalized) {
        SubtitleLanguageOption.NONE,
        SubtitleLanguageOption.FORCED,
        -> null
        SubtitleLanguageOption.DEVICE ->
            DeviceLanguagePreferences.preferredLanguageCodes().firstOrNull()
        else -> normalized
    }
}

private fun ExoPlayer.extractSubtitleTracks(context: Context): List<SubtitleTrack> {
    val tracks = mutableListOf<SubtitleTrack>()
    val trackNameProvider = CustomDefaultTrackNameProvider(context.resources)
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        val format = group.mediaTrackGroup.getFormat(0)
        val hasForcedSelectionFlag = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
        tracks.add(
            SubtitleTrack(
                index = idx,
                id = format.id ?: idx.toString(),
                label = trackNameProvider.getSubtitleTrackName(format),
                language = format.language,
                isSelected = group.isSelected,
                isForced = inferForcedSubtitleTrack(
                    label = format.label,
                    language = format.language,
                    trackId = format.id,
                    hasForcedSelectionFlag = hasForcedSelectionFlag,
                ),
                formatBadge = format.subtitleFormatBadge(),
            )
        )
        idx++
    }
    return tracks
}

private fun Format.subtitleFormatBadge(): SubtitleFormatBadge? {
    if (isAssSubtitleFormat()) return SubtitleFormatBadge.ASS
    val mimeTypes = listOfNotNull(sampleMimeType) +
        codecs?.split(',')?.map { it.trim().lowercase() }.orEmpty()
    return when {
        MimeTypes.APPLICATION_PGS in mimeTypes -> SubtitleFormatBadge.PGS
        MimeTypes.APPLICATION_VOBSUB in mimeTypes -> SubtitleFormatBadge.VOBSUB
        MimeTypes.APPLICATION_DVBSUBS in mimeTypes -> SubtitleFormatBadge.DVB
        else -> null
    }
}

private fun ExoPlayer.selectTrackByIndex(trackType: Int, targetIndex: Int): Boolean {
    return selectTrackByPredicate(trackType, "index=$targetIndex") { idx, _ ->
        idx == targetIndex
    }
}

private fun ExoPlayer.selectTrackByPredicate(
    trackType: Int,
    targetDescription: String,
    predicate: (index: Int, format: Format) -> Boolean,
): Boolean {
    val typeName = if (trackType == C.TRACK_TYPE_AUDIO) "AUDIO" else "TEXT"
    Log.d(TAG, "selectTrack: type=$typeName target=$targetDescription")
    var idx = 0
    for (group in currentTracks.groups) {
        if (group.type != trackType) continue
        val format = group.mediaTrackGroup.getFormat(0)
        if (!predicate(idx, format)) {
            idx++
            continue
        }
        Log.d(TAG, "selectTrack: found group at idx=$idx, format.id=${format.id}, lang=${format.language}, label=${format.label}")
        trackSelectionParameters = trackSelectionParameters
            .buildUpon()
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, listOf(0))
            )
            .build()
        Log.d(TAG, "selectTrack: override applied")
        return true
    }
    Log.w(TAG, "selectTrack: no group found for type=$typeName target=$targetDescription (total groups scanned=$idx)")
    return false
}

private fun ExoPlayer.logCurrentTracks(context: String) {
    Log.d(TAG, "--- logCurrentTracks ($context) ---")
    Log.d(TAG, "  textDisabled=${trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)}")
    for (group in currentTracks.groups) {
        val typeName = when (group.type) {
            C.TRACK_TYPE_AUDIO -> "AUDIO"
            C.TRACK_TYPE_TEXT -> "TEXT"
            C.TRACK_TYPE_VIDEO -> "VIDEO"
            else -> "OTHER(${group.type})"
        }
        if (group.type != C.TRACK_TYPE_TEXT && group.type != C.TRACK_TYPE_AUDIO) continue
        val format = group.mediaTrackGroup.getFormat(0)
        Log.d(TAG, "  group type=$typeName id=${format.id} lang=${format.language} label=${format.label} selected=${group.isSelected} supported=${group.isSupported}")
    }
    Log.d(TAG, "--- end logCurrentTracks ---")
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun PlayerView.videoBoundsFraction(aspectRatio: Float): RectF? {
    val subtitleView = this.subtitleView ?: return null
    val viewWidth = subtitleView.width.toFloat()
    val viewHeight = subtitleView.height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f) return null

    if (aspectRatio > 0f) {
        val parentRatio = viewWidth / viewHeight
        return if (parentRatio > aspectRatio) {
            val fitW = viewHeight * aspectRatio
            val leftPx = (viewWidth - fitW) / 2f
            RectF(leftPx / viewWidth, 0f, (leftPx + fitW) / viewWidth, 1f)
        } else {
            val fitH = viewWidth / aspectRatio
            val topPx = (viewHeight - fitH) / 2f
            RectF(0f, topPx / viewHeight, 1f, (topPx + fitH) / viewHeight)
        }
    }

    val contentFrame = getTag(androidx.media3.ui.R.id.exo_content_frame) as? AspectRatioFrameLayout
        ?: findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
            ?.also { setTag(androidx.media3.ui.R.id.exo_content_frame, it) }
        ?: return null
    val frameWidth = contentFrame.width.toFloat()
    val frameHeight = contentFrame.height.toFloat()
    if (frameWidth <= 0f || frameHeight <= 0f) return null
    if (frameWidth > viewWidth || frameHeight > viewHeight) return null
    val left = contentFrame.x / viewWidth
    val top = contentFrame.y / viewHeight
    return RectF(
        left,
        top,
        left + frameWidth / viewWidth,
        top + frameHeight / viewHeight,
    )
}

/**
 * Layout the app's FFmpeg audio decoder mixes surround audio down to. [normalize] lowers the mix
 * so it cannot clip, at the cost of overall volume.
 */
private data class FfmpegAudioDownmix(
    val channels: AudioOutputChannels,
    val normalize: Boolean,
)

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderersFactory(
    context: Context,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
    private val audioAmplificationDbProvider: () -> Int,
    private val nightModeProvider: () -> NightMode,
    private val audioDownmix: FfmpegAudioDownmix?,
    private val preferAppAudioDecoder: Boolean,
    private val centerMixLevelDbProvider: () -> Int,
    private val onFfmpegAudioRenderer: (FfmpegAudioRenderer?) -> Unit,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val rtlSession: PlayerSubtitleRtlFix.Session,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val baseAudioSink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(
                arrayOf(
                    GainAudioProcessor(audioAmplificationDbProvider),
                    NightModeAudioProcessor(nightModeProvider),
                ),
            )
            .build()
        return AudioSyncTaps.wrapAudioSink(baseAudioSink)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            if (preferAppAudioDecoder) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            DolbyFreeMediaCodecSelector(mediaCodecSelector),
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val ffmpegRenderer = out.subList(startIndex, out.size).filterIsInstance<FfmpegAudioRenderer>().firstOrNull()
        ffmpegRenderer?.run {
            if (audioDownmix != null) {
                setAudioOutputChannels(audioDownmix.channels.ffmpegLayoutName, audioDownmix.channels.channelCount)
                setDownmixNormalizationEnabled(audioDownmix.normalize)
            } else {
                setAudioOutputChannels(null, 0)
                setDownmixNormalizationEnabled(false)
            }
            setCenterMixLevelDb(centerMixLevelDbProvider())
        }
        onFfmpegAudioRenderer(ffmpegRenderer)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: android.os.Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val normalizingOutput = CueNormalizingTextOutput(
            delegate = output,
            shouldNormalizeCuePositionProvider = shouldNormalizeCuePositionProvider,
            shouldStripSdhProvider = shouldStripSdhProvider,
            rtlSession = rtlSession,
            presentCues = presentCues,
            videoBoundsFractionProvider = videoBoundsFractionProvider,
        )
        val startIndex = out.size
        super.buildTextRenderers(context, normalizingOutput, outputLooper, extensionRendererMode, out)
        for (index in startIndex until out.size) {
            out[index] = SubtitleOffsetRenderer(
                baseRenderer = out[index],
                subtitleDelayUsProvider = subtitleDelayUsProvider,
                audioDelayUsProvider = audioDelayUsProvider,
            )
        }
    }
}

/**
 * Hides the crashing platform Dolby decoders (e.g. `c2.dolby.eac3.decoder.eac3`) from the
 * MediaCodec audio renderer so the bundled ffmpeg extension renderer handles AC-3/E-AC-3
 * (including E-AC-3 JOC) from the very first prepare attempt instead of failing once and retrying.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyFreeMediaCodecSelector(
    private val delegate: MediaCodecSelector,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val decoderInfos = delegate.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        if (mimeType != MimeTypes.AUDIO_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3 &&
            mimeType != MimeTypes.AUDIO_E_AC3_JOC
        ) {
            return decoderInfos
        }
        return decoderInfos.filterNot { it.name.contains("dolby", ignoreCase = true) }
    }
}

private fun selectedTextTrackKey(tracks: androidx.media3.common.Tracks): String? {
    var textIdx = 0
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_TEXT) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) {
                val format = group.getTrackFormat(i)
                return "$textIdx:${format.id.orEmpty()}:${format.language.orEmpty()}:${format.label.orEmpty()}:${format.sampleMimeType.orEmpty()}"
            }
            textIdx++
        }
    }
    return null
}

private class CueNormalizingTextOutput(
    private val delegate: TextOutput,
    private val shouldNormalizeCuePositionProvider: () -> Boolean,
    private val shouldStripSdhProvider: () -> Boolean,
    private val rtlSession: PlayerSubtitleRtlFix.Session,
    private val presentCues: (List<Cue>) -> List<Cue>,
    private val videoBoundsFractionProvider: () -> RectF?,
) : TextOutput {
    override fun onCues(cueGroup: CueGroup) {
        val processed = cueGroup.cues.mapNotNull(::processCue)
        delegate.onCues(CueGroup(presentCues(processed), cueGroup.presentationTimeUs))
    }

    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        delegate.onCues(presentCues(cues.mapNotNull(::processCue)))
    }

    private fun processCue(cue: Cue): Cue? {
        var processed = cue
        if (shouldStripSdhProvider()) {
            val text = processed.text?.toString() ?: return processed
            val filtered = SubtitleSdhFilter.filter(text) ?: return null
            if (filtered != text) {
                processed = processed.buildUpon().setText(filtered).build()
            }
        }
        processed = rtlSession.fixCue(processed)
        if (shouldNormalizeCuePositionProvider()) {
            processed = normalizeCuePosition(processed)
        }
        if (processed.bitmap != null) {
            val bounds = videoBoundsFractionProvider()
            if (bounds != null && bounds.width() > 0f && bounds.height() > 0f) {
                val isIdentity = bounds.left == 0f && bounds.top == 0f
                    && bounds.width() == 1f && bounds.height() == 1f
                if (!isIdentity) {
                    processed = remapBitmapCueToVideoBounds(processed, bounds)
                }
            }
        }
        return processed
    }

    private fun remapBitmapCueToVideoBounds(cue: Cue, bounds: RectF): Cue {
        val builder = cue.buildUpon()
        if (cue.position != Cue.DIMEN_UNSET) {
            builder.setPosition(bounds.left + cue.position * bounds.width())
        }
        if (cue.size != Cue.DIMEN_UNSET) {
            builder.setSize(cue.size * bounds.width())
        }
        if (cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line != Cue.DIMEN_UNSET) {
            builder.setLine(bounds.top + cue.line * bounds.height(), Cue.LINE_TYPE_FRACTION)
        }
        if (cue.bitmapHeight != Cue.DIMEN_UNSET) {
            builder.setBitmapHeight(cue.bitmapHeight * bounds.height())
        }
        return builder.build()
    }

    private fun normalizeCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class SubtitleOffsetRenderer(
    baseRenderer: Renderer,
    private val subtitleDelayUsProvider: () -> Long,
    private val audioDelayUsProvider: () -> Long,
) : ForwardingRenderer(baseRenderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        // The audio delay moves video ahead of the audio clock; subtitles follow the video.
        val adjustedPositionUs = (positionUs + audioDelayUsProvider() - subtitleDelayUsProvider()).coerceAtLeast(0L)
        super.render(adjustedPositionUs, elapsedRealtimeUs)
    }
}

private fun diagnosticElapsedSince(startedAtMs: Long): Long =
    if (startedAtMs <= 0L) -1L else (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L)

private fun diagnosticPlaybackSource(value: String): String = runCatching {
    val uri = Uri.parse(value)
    val host = uri.host.orEmpty()
    val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
    "scheme=${uri.scheme ?: "none"},host=${host.ifBlank { "none" }},port=${uri.port},loopback=$isLoopback"
}.getOrDefault("unparseable")

private fun isLoopbackPlaybackSource(value: String): Boolean = runCatching {
    when (Uri.parse(value).host.orEmpty().lowercase()) {
        "127.0.0.1", "localhost", "::1" -> true
        else -> false
    }
}.getOrDefault(false)

// B116: mpv/ExoPlayer messages and error chains embed request URLs (credentials included).
private fun diagnosticPlayerMessage(value: String?): String =
    value?.let(LogRedaction::text)?.replace('\n', ' ')?.replace('\r', ' ')?.take(160) ?: "none"

private fun diagnosticThrowableChain(value: Throwable): String =
    generateSequence(value) { it.cause }
        .take(6)
        .joinToString(" -> ") { error ->
            "${error.javaClass.simpleName}:${diagnosticPlayerMessage(error.message)}"
        }
        .let(::diagnosticPlayerMessage)

internal class SubtitleRequestHeaderDataSourceFactory(
    // Carries the stream's default request headers — used for the stream and its segments.
    private val streamUpstreamFactory: DataSource.Factory,
    // Clean client with NO stream default headers — used for sideloaded subtitle fetches so a
    // foreign subtitle host never inherits the stream's credentials.
    private val subtitleUpstreamFactory: DataSource.Factory,
    private val streamUrl: String?,
    private val streamHeaders: Map<String, String>,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        SubtitleRequestHeaderDataSource(
            streamUpstream = streamUpstreamFactory.createDataSource(),
            subtitleUpstream = subtitleUpstreamFactory.createDataSource(),
            streamUrl = streamUrl,
            streamHeaders = streamHeaders,
            externalSubtitles = externalSubtitles,
        )
}

internal class SubtitleRequestHeaderDataSource(
    private val streamUpstream: DataSource,
    private val subtitleUpstream: DataSource,
    private val streamUrl: String?,
    private val streamHeaders: Map<String, String>,
    private val externalSubtitles: List<com.nuvio.app.features.streams.StreamSubtitle>,
) : DataSource {
    private var opened: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        // Called before open(); we don't yet know which upstream serves the request.
        streamUpstream.addTransferListener(transferListener)
        subtitleUpstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        val subtitle = externalSubtitles.find { it.url == url }
        if (subtitle == null) {
            // Stream / segment / key request: unchanged — full stream default headers apply.
            opened = streamUpstream
            return streamUpstream.open(dataSpec)
        }
        // Sideloaded subtitle: forward only the stream credentials the policy permits for this
        // subtitle's host (never to a foreign host, never on an https->http downgrade), plus the
        // subtitle's own headers. The clean upstream carries no stream default request properties.
        val scopedHeaders = LinkedHashMap<String, String>()
        scopedHeaders.putAll(
            SubtitleCredentialScope.forwardableStreamHeaders(streamUrl, url, streamHeaders)
        )
        subtitle.headers?.forEach { (key, value) -> scopedHeaders[key] = value }
        opened = subtitleUpstream
        return subtitleUpstream.open(dataSpec.buildUpon().setHttpRequestHeaders(scopedHeaders).build())
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        (opened ?: streamUpstream).read(buffer, offset, length)

    override fun getUri(): Uri? = opened?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        opened?.responseHeaders ?: emptyMap()

    override fun close() {
        opened?.close()
        opened = null
    }
}

private fun exoVideoCodec(video: Format?): String? {
    if (video == null) return null
    val mime = video.sampleMimeType
    // For Dolby Vision the mime is always video/dolby-vision regardless of the base codec.
    // Resolve the actual base codec from the codecs string prefix.
    if (mime == MimeTypes.VIDEO_DOLBY_VISION) {
        val c = video.codecs.orEmpty().lowercase()
        return when {
            c.startsWith("dvhe") || c.startsWith("dvh1") -> "HEVC"
            c.startsWith("dvav") || c.startsWith("dva1") -> "AVC"
            c.startsWith("dav1") -> "AV1"
            else -> "HEVC" // safe default for unknown DV profiles
        }
    }
    return CustomDefaultTrackNameProvider.resolveCodecName(mime, video.codecs)
}

private fun Format.hdrFormats(): List<String> = buildList {
    val lowerCodecs = codecs.orEmpty().lowercase()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        || lowerCodecs.contains("dvhe") || lowerCodecs.contains("dvh1")
        || lowerCodecs.contains("dvav")
        || lowerCodecs.contains("dav1") || lowerCodecs.contains("dva1")
    ) {
        add("DV")
    }
    when (colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> add("HDR10")
        C.COLOR_TRANSFER_HLG -> add("HLG")
    }
}

private val DTS_HD_MA_LABEL = Regex("""\b(ma|master audio)\b""")

private fun exoAudioProfiles(audio: Format?): List<String> {
    if (audio == null) return emptyList()
    val mime = audio.sampleMimeType.orEmpty().lowercase()
    val codecs = audio.codecs.orEmpty().lowercase()
    val label = audio.label.orEmpty().lowercase()
    val combined = "$codecs $label"
    return buildList {
        if (combined.contains("atmos")) add("Atmos")
        if (combined.contains("dts:x") || combined.contains("dtsx")
            || mime == MimeTypes.AUDIO_DTS_X) add("DTS:X")
        val isDtsHd = combined.contains("dts-hd") || combined.contains("dtshd")
            || codecs.startsWith("dtsh") || codecs.startsWith("dtsl")
        if (codecs.startsWith("dtsl") || (isDtsHd && DTS_HD_MA_LABEL.containsMatchIn(combined))) add("DTS-HD MA")
        else if (isDtsHd) add("DTS-HD")
    }
}

private fun Format.exoBitDepth(): Int? {
    colorInfo?.lumaBitdepth?.takeIf { it > 0 }?.let { return it }
    val c = codecs.orEmpty().lowercase()
    return when {
        c.startsWith("hev1.2.") || c.startsWith("hvc1.2.") -> 10
        c.contains("dvhe") || c.contains("dvh1") -> 10 // DV profile 5/7/8: 10-bit HEVC
        c.startsWith("dav1") -> 10 // DV profile 10: 10-bit AV1
        // dvav/dva1 (DV profile 9) is 8-bit AVC — no fallback needed
        else -> null
    }
}

/**
 * A single-use link gets no Media3 load retry ([SingleUseLoadErrorHandlingPolicy]); others keep the default, except
 * that a page instead of media is never re-asked ([NotMediaFatalLoadErrorHandlingPolicy], 12-18).
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun DefaultMediaSourceFactory.withLinkRetry(allowLoadRetry: Boolean): DefaultMediaSourceFactory =
    setLoadErrorHandlingPolicy(if (allowLoadRetry) NotMediaFatalLoadErrorHandlingPolicy else SingleUseLoadErrorHandlingPolicy)

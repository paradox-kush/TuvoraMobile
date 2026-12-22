package com.nuvio.app.features.livetv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioSheetActionButton
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.rememberEffectiveLoadStatus
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.features.livetv.pause.EnginePort
import com.nuvio.app.features.livetv.pause.LiveLink
import com.nuvio.app.features.livetv.pause.LivePauseChannel
import com.nuvio.app.features.livetv.pause.LivePauseState
import com.nuvio.app.features.livetv.pause.LivePauseUiText
import com.nuvio.app.features.livetv.pause.LivePauseSurface
import com.nuvio.app.features.livetv.pause.livePauseCapabilities
import com.nuvio.app.features.livetv.pause.rememberLivePauseController
import com.nuvio.app.features.iptv.CatchUpDialectWalk
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.CatchUpContinuationPolicy
import com.nuvio.app.features.iptv.CatchUpPlayback
import com.nuvio.app.features.iptv.M3uReplayContinuation
import com.nuvio.app.features.iptv.M3uReplayOpen
import com.nuvio.app.features.iptv.M3uReplayWalk
import com.nuvio.app.features.iptv.ReplayLadder
import com.nuvio.app.features.iptv.stalker.StalkerReplayFailure
import com.nuvio.app.features.iptv.stalker.StalkerReplayOutcome
import com.nuvio.app.features.iptv.CatchUpStartupBudget
import com.nuvio.app.features.iptv.CatchUpStartupPolicy
import com.nuvio.app.features.iptv.ReplayOpenFence
import com.nuvio.app.features.common.lifecycle.Disposable
import com.nuvio.app.features.common.lifecycle.rememberEffectScope
import com.nuvio.app.features.iptv.GuideDataRefreshPolicy
import com.nuvio.app.features.iptv.TileEpgQueue
import com.nuvio.app.features.iptv.XtreamCatchUp
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.core.analytics.Breadcrumbs
import com.nuvio.app.core.analytics.LivePlaybackFreezeReporter
import com.nuvio.app.core.analytics.LivePlaybackReconnector
import com.nuvio.app.core.analytics.LiveStallIndicator
import androidx.compose.ui.unit.IntSize
import com.nuvio.app.features.player.LiveFormatStepPolicy
import com.nuvio.app.features.player.EnterImmersivePlayerMode
import com.nuvio.app.features.player.HidePlayerSystemBars
import com.nuvio.app.features.player.ManagePlayerPictureInPicture
import com.nuvio.app.features.player.keepawake.PlaybackKeepAwakePolicy
import com.nuvio.app.features.player.LIVE_FREEZE_SURFACE_DOCKED
import com.nuvio.app.features.player.LivePlaybackStartupPolicy
import com.nuvio.app.features.player.LiveReconnectStatusLine
import com.nuvio.app.features.player.LiveReplayLaunch
import com.nuvio.app.features.player.decodeHealthShape
import com.nuvio.app.features.player.newDecodeHealthReporter
import com.nuvio.app.features.player.onLiveSnapshot
import com.nuvio.app.features.player.onLiveSnapshotStopped
import com.nuvio.app.features.player.PlatformPlayerSurface
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.ChannelAudioDelayStore
import com.nuvio.app.features.player.LivePlaybackSpeedPolicy
import com.nuvio.app.features.player.rememberAudioOutputKey
import com.nuvio.app.features.player.formatPlaybackSpeedLabel
import com.nuvio.app.features.player.PlayerMediaInfo
import com.nuvio.app.features.player.StreamInfoOverlay
import com.nuvio.app.features.player.rememberIsInPictureInPicture
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.player.PlayerResizeMode
import com.nuvio.app.features.player.VideoZoom
import com.nuvio.app.features.player.PlayerTrackPreferenceStorage
import com.nuvio.app.features.player.PlayerPreferencePolicy
import com.nuvio.app.features.player.PictureChoice
import com.nuvio.app.features.player.PersistedPlayerTrackPreference
import com.nuvio.app.features.trakt.TraktPlatformClock
import com.nuvio.app.features.iptv.stalker.StalkerOpenFailureGate
import com.nuvio.app.features.iptv.stalker.StalkerStreamFallback
import com.nuvio.app.features.iptv.stalker.StalkerStreamIdentityPolicy
import com.nuvio.app.features.player.LiveRemintSpacingPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_iptv_hub_error_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_error_title
import nuvio.composeapp.generated.resources.compose_player_speed
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.compose_livetv_search_channels_and_shows
import nuvio.composeapp.generated.resources.compose_livetv_search_no_match
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.compose_iptv_hub_epg_next
import nuvio.composeapp.generated.resources.compose_livetv_catchup_badge
import nuvio.composeapp.generated.resources.compose_livetv_catchup_ended
import nuvio.composeapp.generated.resources.compose_livetv_catchup_no_answer
import nuvio.composeapp.generated.resources.compose_livetv_catchup_open_failed
import nuvio.composeapp.generated.resources.compose_livetv_replay_opening
import nuvio.composeapp.generated.resources.compose_livetv_catchup_stalker_fault
import nuvio.composeapp.generated.resources.compose_livetv_catchup_stalker_limit
import nuvio.composeapp.generated.resources.compose_livetv_catchup_stalker_nothing
import nuvio.composeapp.generated.resources.compose_livetv_catchup_stalker_playback
import nuvio.composeapp.generated.resources.compose_livetv_catchup_stalled
import nuvio.composeapp.generated.resources.compose_livetv_catchup_no_recording
import nuvio.composeapp.generated.resources.compose_livetv_catchup_no_scrub
import nuvio.composeapp.generated.resources.compose_livetv_catchup_session_limit
import nuvio.composeapp.generated.resources.compose_livetv_catchup_start_over
import nuvio.composeapp.generated.resources.compose_livetv_catchup_watch_live
import nuvio.composeapp.generated.resources.compose_livetv_catchup_watch
import com.nuvio.app.core.telemetry.api.ReportCategoryInference
import com.nuvio.app.core.telemetry.api.ReportContext
import com.nuvio.app.core.telemetry.api.ReportSurface
import com.nuvio.app.core.telemetry.ui.rememberReportSender
import nuvio.composeapp.generated.resources.report_send
import nuvio.composeapp.generated.resources.compose_livetv_error_tap_retry
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_connections
import nuvio.composeapp.generated.resources.player_error_stream_provider_firewall
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_link
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_network
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_not_started
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_provider_no_data
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_connection_held
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_provider_down
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_refused
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_unsupported
import nuvio.composeapp.generated.resources.compose_livetv_exit_fullscreen
import nuvio.composeapp.generated.resources.compose_livetv_fullscreen
import nuvio.composeapp.generated.resources.cd_stream_info
import nuvio.composeapp.generated.resources.compose_livetv_live_badge
import nuvio.composeapp.generated.resources.compose_livetv_connecting_badge
import nuvio.composeapp.generated.resources.compose_livetv_error_reason_offline
import nuvio.composeapp.generated.resources.compose_livetv_no_programme_info
import nuvio.composeapp.generated.resources.compose_livetv_play_pause
import org.jetbrains.compose.resources.stringResource

/** The one player on this screen; multiview gives each tile its own id (state, capture and cache dir are keyed by it). */
private const val LIVE_TV_PAUSE_INSTANCE = "live-tv-main"

/** Share of the window height the docked player takes when the window is wider than it is tall. */
private const val DOCKED_PLAYER_HEIGHT_FRACTION = 0.58f

/**
 * Dedicated Live TV experience. Portrait shows a docked 16:9 player over an EPG timeline guide;
 * landscape (via rotation or the fullscreen button) fills the screen with the video. Channel taps
 * in the guide switch playback in place — no re-navigation.
 */
@Composable
fun LiveTvScreen(
    initialContentId: String,
    initialTitle: String,
    initialLogo: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** UX36: the long-press menu's Favourite — the same library toggle the IPTV hub uses. */
    onFavoriteChannel: (String) -> Unit = {},
    /** Set when the launch replays one programme (a Sports Centre replay): the screen begins the
     *  catch-up walk from these bounds instead of tuning the channel live. */
    initialReplay: LiveReplayLaunch? = null,
    /** The programme sheet's "View recordings" (navigates to the Recordings page). */
    onOpenRecordings: () -> Unit = {},
) {
    val colors = MaterialTheme.nuvio.colors

    var currentContentId by remember { mutableStateOf(initialContentId) }
    val qualityLearner = remember { StreamQualityTuneLearner() }
    var currentTitle by remember { mutableStateOf(initialTitle) }
    var currentLogo by remember { mutableStateOf(initialLogo) }
    // F1/F2: the guide row the viewer tuned. [currentContentId] is the copy PLAYING: a failover moves it to a backup copy
    // while the row (highlight, zap, sources) stays the viewer's channel.
    var rowContentId by remember { mutableStateOf(initialContentId) }
    val failover = remember { SourceFailoverSession().apply { start(initialContentId, emptyList()) } }
    var channelCopies by remember { mutableStateOf<List<LiveChannelCopy>>(emptyList()) }
    var showSources by remember { mutableStateOf(false) }
    // A playback error the one automatic re-resolve did not take (spent for this tune): terminal, so F2 may fail over.
    var playbackErrorSpent by remember { mutableStateOf(false) }

    // Publish the channel in the player to the game screen's Watch block ("watching" vs "browsing").
    // And to the playing-channels holder sports alerts read (set / clear exactly this id: never another player's).
    DisposableEffect(currentContentId, currentTitle) {
        LiveNowWatching.set(currentContentId, currentTitle)
        com.nuvio.app.core.contracts.PlayingChannelsAccess.current().set(currentContentId)
        onDispose {
            LiveNowWatching.clear(currentContentId)
            com.nuvio.app.core.contracts.PlayingChannelsAccess.current().clear(currentContentId)
        }
    }

    var source by remember { mutableStateOf<LiveChannelSource?>(null) }
    // The channel [source] was resolved FOR. After a zap, [currentContentId] moves on at once while the previous channel's
    // engine keeps reporting until the resolve effect swaps the source: those snapshots are that channel's, not the new
    // tune's (LivePlaybackStartupPolicy.isStale), and counting them armed the freeze watcher / latched "started" for it.
    var sourceContentId by remember { mutableStateOf<String?>(null) }
    var resolveError by remember { mutableStateOf(false) }
    // F2: each live open attempt (a tune, a failover switch, a re-mint) gets a number, so the failover acts once per
    // failed attempt and a backup that fails at once still moves on (SourceFailoverSession.onTerminalFailure).
    var liveAttempt by remember { mutableStateOf(0) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    // The reconnect ladder ran out (several reconnects in a row never rendered a frame). Kept apart
    // from playbackError so the one-shot automatic re-resolve below does not re-open the ladder.
    var reconnectGaveUp by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf(PlayerPlaybackSnapshot()) }
    // Day-2 heads-up (DR-57): watch time counts only while the picture moves, never while opening or reconnecting.
    LaunchedEffect(snapshot.isPlaying) { com.nuvio.app.core.contracts.LivePictureAccess.current().set(snapshot.isPlaying) }
    DisposableEffect(Unit) { onDispose { com.nuvio.app.core.contracts.LivePictureAccess.current().set(false) } }
    var userPausedPlain by remember { mutableStateOf(false) }
    var controller by remember { mutableStateOf<PlayerEngineController?>(null) }
    // Live TV hosts its own player surface rather than going through PlayerScreen, so the
    // stream-info overlay (Info in the fullscreen controls) is wired up here too — this is the
    // surface users actually ask "what resolution is this channel?" about.
    var streamMediaInfo by remember { mutableStateOf(PlayerMediaInfo()) }
    var showStreamInfo by remember { mutableStateOf(false) }
    var retryTick by remember { mutableStateOf(0) }
    // B259: when the last connection to the provider failed or was let go (TraktPlatformClock ms; null = none since
    // the current source resolved). A single-use (Stalker) re-mint inside LiveRemintSpacingPolicy's window meets the
    // provider still holding that connection, so automatic re-mints wait it out; the viewer's Retry never waits.
    var connectionEndedAtMs by remember { mutableStateOf<Long?>(null) }
    // The viewer's Retry landed inside that window: if this attempt fails to start, the reason line says so.
    var retriedInsideConnectionWindow by remember { mutableStateOf(false) }
    // The automatic re-mint waiting out the window (cancelled by a zap, the viewer's Retry or a manual retune).
    var pendingRemint by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // S7c / B298: the channel's format step (LiveFormatStepPolicy) — an unreadable `.m3u8` is opened once at its `.ts`
    // form on a fresh link before the reconnect ladder. Per channel: a zap starts it over (keyed remember).
    var formatStep by remember(currentContentId) { mutableStateOf<LiveFormatStepPolicy.Step?>(null) }
    var formatTried by remember(currentContentId) { mutableStateOf(emptySet<LiveFormatStepPolicy.Step>()) }

    // Live channels can wedge with no error at all, which no existing report path can see.
    // Survives channel switches (this composable stays alive), so the reporter is re-armed
    // per channel below rather than recreated.
    val freezeReporter = remember { LivePlaybackFreezeReporter() }
    val decodeHealthReporter = remember { newDecodeHealthReporter() }
    val freezeReconnector = remember { LivePlaybackReconnector(freezeReporter) }
    // F-3: who owns the source. A delayed live reconnect asks THIS (a live object), never `isCatchUp` captured by the
    // composition that scheduled it: that copy stayed false after a replay started, and the reconnect released the replay.
    val sourceOwnership = remember { LiveSourceOwnership() }
    // "Reconnecting… (attempt N of M)" + why; owned by the reconnector, this screen only reads it.
    val reconnectStatus by freezeReconnector.status.collectAsState()
    // B315/UX396: whether the picture is moving, stalled past the indicator deadline, or not yet started (LiveStallWatch).
    val liveStall by freezeReconnector.stall.collectAsState()
    // The one automatic re-resolve after a playback error, per tune (never per URL: see the guard).
    val autoRefreshGuard = remember { LiveTvAutoRefreshGuard() }
    // B259 follow-up: a live Stalker tune opens NEUTRAL (the pre-1.20.3 request); a portal-host stream refused before its
    // first frame is re-minted once with the other header profile (StalkerStreamIdentityPolicy). A zap is a new tune.
    val stalkerFallback = remember(currentContentId) {
        StalkerStreamFallback(LiveTvData.playlistIdOf(currentContentId))
    }
    // A zap is a new tune: neither recovery budget carries over from the previous channel.
    LaunchedEffect(currentContentId) {
        freezeReconnector.onChannelChanged()
        sourceOwnership.onChannelChanged()
        autoRefreshGuard.reset()
        pendingRemint?.cancel()
        pendingRemint = null
        connectionEndedAtMs = null
        retriedInsideConnectionWindow = false
    }
    // The stall deadline's backstop (bounded-load rule 3): while the picture is stalled no engine sample may arrive
    // (a re-mint waiting out its backoff has no engine at all), so the incident clock is ticked here and still ends in
    // Failed + Retry. Runs only while stalled and composed; it makes no request.
    // STARTED, not RESUMED: picture-in-picture is watching, the background is not (6CGW8YVP).
    val stallLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(currentContentId, liveStall, stallLifecycleOwner) {
        if (liveStall != LiveStallIndicator.STALLED) return@LaunchedEffect
        stallLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(1_000L)
                if (freezeReconnector.onStallTick(TraktPlatformClock.nowEpochMs())) {
                    pendingRemint?.cancel()
                    pendingRemint = null
                    reconnectGaveUp = true
                }
            }
        }
    }
    // Keyed on the channel: fires on a channel switch and on leaving the screen, which are the
    // two ways a viewer escapes a frozen picture.
    DisposableEffect(currentContentId) {
        onDispose {
            freezeReporter.onLiveSnapshotStopped(snapshot)
            Breadcrumbs.playbackStopped()
        }
    }
    // Reset per channel: an in-place channel switch is a new playback start.
    val playbackStartRecorded = remember(currentContentId) { mutableStateOf(false) }
    // Time to first frame: from this channel being asked for to the app's own first-frame signal (a count, never an event).
    val ttffMark = remember(currentContentId) { kotlin.time.TimeSource.Monotonic.markNow() }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Info in the docked overlay and in the fullscreen controls: read the engine's live facts, then show the overlay.
    fun openStreamInfo() {
        scope.launch {
            streamMediaInfo = controller?.getMediaInfo() ?: PlayerMediaInfo()
            showStreamInfo = true
        }
    }
    // Recordings: null where this build has none, and every recording affordance below then stays out of the way.
    val recordings = com.nuvio.app.features.recordings.api.LocalRecordings.current
    val recordingController = remember(recordings) {
        recordings?.let {
            // The throwing read: Record series must tell an unreadable guide from one with no airings (DS M1).
            ProgrammeRecordingController(it, scope, TraktPlatformClock::nowEpochMs, historyProgrammes = LiveTvData::historyProgrammesOrThrow)
        }
    }
    // The REC badge set is derived ONCE here (channel -> start times); a guide cell does a set lookup, never a state collect.
    val recordedStarts by remember(recordings) {
        recordings?.state
            ?.map(com.nuvio.app.features.recordings.api.RecordingGuideKeys::startsByChannel)
            ?.distinctUntilChanged()
            ?: flowOf(emptyMap())
    }.collectAsStateWithLifecycle(emptyMap())
    // Series rules pick up airings the stored guide gained (local reads only, once per visit).
    LaunchedEffect(recordingController) { recordingController?.refreshSeriesRules() }
    var channels by remember { mutableStateOf<List<LiveGuideChannel>>(emptyList()) }
    // The channel column's load (BoundedLoad only, R7). A lineup that cannot be read ends Failed with Retry, never an
    // empty guide; a re-run that fails keeps the lineup already on screen (LiveGuideColumnPolicy).
    var guideLoad by remember { mutableStateOf<LoadStatus>(LoadStatus.Idle) }
    var guideAttempt by remember { mutableIntStateOf(0) }
    // F01: the guide's channel search. It narrows only what the grid lists; zapping keeps the full lineup.
    var guideQuery by remember { mutableStateOf("") }
    // F32 + F3: the viewer's sort modes and quick filters (synced overlay "sort" row). The sort is applied
    // where the lineup is built (LiveTvData.guideChannels re-runs on every overlay change); the filters
    // narrow only what the grid lists, like the search below — zapping keeps the whole lineup.
    val listPrefs by remember {
        com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.uiState.map { it.listPrefs }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(com.nuvio.app.features.iptv.overlay.LiveListPrefs.DEFAULT)
    val favouriteLiveIds by remember { LiveTvData.favouriteLiveIds }.collectAsStateWithLifecycle(emptySet())
    // null = this playlist has no stored guide, so "Has guide" is not offered (unknown never empties the list).
    var guideCovered by remember { mutableStateOf<Set<String>?>(null) }
    val listGuideGeneration by LiveTvData.guideDataGeneration.collectAsStateWithLifecycle()
    LaunchedEffect(initialContentId, listGuideGeneration) {
        guideCovered = LiveTvData.guideCoveredContentIds(initialContentId)
    }
    var showListOptions by remember { mutableStateOf(false) }
    val activeListFilters = remember(listPrefs, guideCovered != null) {
        com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.activeFilters(listPrefs.filters, guideKnown = guideCovered != null)
    }
    val filteredChannels = remember(channels, activeListFilters, favouriteLiveIds, guideCovered) {
        com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.filter(
            channels,
            activeListFilters.toSet(),
            isFavourite = { it.contentId in favouriteLiveIds },
            hasGuide = { guideCovered?.contains(it.contentId) == true },
            hasCatchUp = { it.hasArchive },
            guideKnown = guideCovered != null,
        )
    }
    val shownChannels = remember(filteredChannels, guideQuery) {
        if (guideQuery.isBlank()) filteredChannels
        else com.nuvio.app.features.iptv.IptvChannelSearchPolicy.search(filteredChannels, guideQuery) { it.name }
    }
    // F5 "Shows in the guide": the same box also searches the stored guide for programmes.
    val showSearch = remember(recordingController) {
        GuideShowSearchController(scope, { q ->
            LiveTvData.searchGuideProgrammes(
                channels, q, TraktPlatformClock.nowEpochMs(),
                canRecord = recordingController != null, canRemind = true,
            )
        })
    }
    val showSearchState by showSearch.state.collectAsStateWithLifecycle()
    LaunchedEffect(guideQuery) { showSearch.onQuery(guideQuery) }
    LaunchedEffect(channels) { if (channels.isNotEmpty()) showSearch.refresh() }
    // The tab the viewer picked; null = the default for what matched ([defaultGuideSearchTab]).
    var pickedSearchTab by remember(guideQuery.isBlank()) { mutableStateOf<GuideSearchTab?>(null) }
    val reminders by com.nuvio.app.features.notifications.ProgrammeReminders.reminders.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { com.nuvio.app.features.notifications.ProgrammeReminders.ensureLoaded() }
    val reminderIds = remember(reminders) { reminders.map { it.id }.toSet() }
    val remindersBlocked by com.nuvio.app.features.notifications.ProgrammeReminders.notificationsBlocked.collectAsStateWithLifecycle()
    // Personalization overlay: reload the guide when a hide/pin/reorder edit lands (native toggle or synced from the web).
    val overlaySnapshot by com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.uiState.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.ensureLoaded()
        com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.pullFromServer()
    }
    val programmes = remember { mutableStateMapOf<String, List<XtreamProgram>>() }
    val requestedProgrammes = remember { mutableSetOf<String>() }
    // The grid's last settled window of rows — what GuideDataRefreshPolicy re-asks when new guide
    // data lands while this screen is open.
    var lastGuideWindow by remember { mutableStateOf<List<String>>(emptyList()) }

    /**
     * The (channel, window) pairs whose stored history has been drawn.
     *
     * The two loaders finish in whatever order the network allows, so this is what stops a late
     * now-and-next result replacing the history already on screen — see [GuideWindowSource].
     */
    val historyShownWindows = remember { mutableSetOf<String>() }
    // UX275: per (channel, window) what the PAST read and the focused channel's history fetch answered, so a failure
    // draws "Couldn't load this channel's schedule" + Retry and never "No EPG" (DR-18). Statuses come from BoundedLoad.
    val historyReads = remember { mutableStateMapOf<String, LoadStatus>() }
    val historyFetches = remember { mutableStateMapOf<String, LoadStatus>() }

    var nowMs by remember { mutableStateOf(TraktPlatformClock.nowEpochMs()) }
    // Where the guide's five-hour window sits. Starts live; travels back through the archive.
    var guideAnchorMs by remember { mutableStateOf(GuideTimeTravel.anchorForNow(nowMs)) }
    // Lifecycle-bound (B274 follow-up): ticks only while the screen is RESUMED, reads the clock at once on every
    // resume (never stale after another app), cannot stack across navigations. No network call in the body.
    val clockLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(clockLifecycleOwner) {
        clockLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val next = TraktPlatformClock.nowEpochMs()
                // The live window follows the clock; a window the viewer travelled to stays put.
                guideAnchorMs = GuideTimeTravel.onClockTick(guideAnchorMs, nowMs, next)
                nowMs = next
                delay(GuideClockPolicy.delayToNextTickMs(next))
            }
        }
    }

    // --- Catch-up state ------------------------------------------------------------------
    // One walk per screen: it single-flights per account and supersedes its own stale attempts,
    // so re-creating it per replay would throw away exactly the guards it exists for.
    val dialectWalk = remember { CatchUpDialectWalk(LiveTvData.winnerMemory()) }
    // The M3U playlists' counterpart: their own link, the alternatives, and the form remembered per playlist.
    val m3uWalk = remember { M3uReplayWalk(LiveTvData.winnerStore()) }
    // Opens run detached under a deadline: only the latest one may publish a session.
    val openFence = remember { ReplayOpenFence() }
    // The replay's ask outlives its first frame (restart needs it); it is released when the replay ends or
    // the screen leaves, through this scope.
    val replayEffects = rememberEffectScope()
    var replayRelease by remember { mutableStateOf<Disposable?>(null) }
    var catchUp by remember { mutableStateOf<CatchUpSession?>(null) }
    // Bumped by Retry during a replay: re-resolves the current attempt's source (the live resolve stands down then).
    var catchUpRetryTick by remember { mutableStateOf(0) }
    // The replay's first-frame budget (15 s per link, 45 s / 3 timeouts in all). One per replay: the count
    // lives here, not on the URL, so the walk's ever-changing links and a re-arm after a pause cannot reset it.
    var startupBudget by remember { mutableStateOf(CatchUpStartupBudget()) }
    // The budget ran out with no frame: a terminal Failed (explanatory pill + Retry), never "Starting stream".
    var replayStartupFailed by remember { mutableStateOf(false) }
    // A replay that played and then stopped moving for ReplayStallPolicy.STALL_MS: a terminal Failed + Retry (F-3).
    var replayStalled by remember { mutableStateOf(false) }
    val replayStall = remember { ReplayStallPolicy() }
    // Set when opening a replay failed or timed out: the error pill's Retry runs it again.
    var replayRetry by remember { mutableStateOf<(() -> Unit)?>(null) }
    // Why a Stalker replay did not play (the portal's own refusal, or no answer): picks the pill's words.
    var replayFailure by remember { mutableStateOf<StalkerReplayFailure?>(null) }
    // UX277: the attempt to open a replay, published through BoundedLoad (R7) so the player area says "Opening replay…"
    // instead of showing nothing while a fresh link is minted. The effective status ends the wait at its own deadline.
    var replayOpen by remember { mutableStateOf<LoadStatus>(LoadStatus.Idle) }
    val replayOpenEffective = rememberEffectiveLoadStatus(replayOpen)
    // The open's retry, kept apart from [replayRetry] so an attempt that never returned still has a Retry at its deadline.
    var replayOpenRetry by remember { mutableStateOf<(() -> Unit)?>(null) }
    var replayOpenTitle by remember { mutableStateOf("") }
    // One Stalker create_link in flight at a time: a double press mints one single-use link, not two.
    val stalkerMintGate = remember { ReplayMintGate() }
    // The guide row after the one a continuing (M3U) replay is playing: what its title moves to.
    var replayNext by remember { mutableStateOf<M3uReplayContinuation.Row?>(null) }
    var sheetTarget by remember { mutableStateOf<ProgrammeSheetTarget?>(null) }
    // UX36: the channel a long-press menu (Favourite / Hide) is open for.
    var channelMenu by remember { mutableStateOf<LiveGuideChannel?>(null) }
    var catchUpNotice by remember { mutableStateOf<CatchUpNotice?>(null) }
    val isCatchUp = catchUp != null
    // F-3: mirror the replay state into sourceOwnership (declared with the reconnector above) on every applied composition.
    SideEffect { sourceOwnership.onReplayOnScreen(isCatchUp) }

    /**
     * Is a replay on screen RIGHT NOW — for callbacks that outlive the composition that made them.
     *
     * [isCatchUp] is this pass's snapshot. A handler captured before the replay started (the
     * guide's channel click, the player's snapshot listener) still holds `false`, so asking it
     * mid-replay answers "this is live" and the live-only branch runs: the channel identity moves
     * while the archive session stays, and the viewer watches one channel's recording under
     * another channel's name. Reading the STATE instead is always current, because `remember`
     * hands back the same holder every composition.
     */
    fun replayOnScreen(): Boolean = catchUp != null

    // A launch that carries a replay must not tune the channel live first: on a
    // max_connections=1 account that live tune would spend the viewer's single connection on a
    // stream the replay immediately replaces. The live resolve stands down until the walk has
    // begun (or refused, in which case the launch falls back to a plain live tune).
    var pendingInitialReplay by remember { mutableStateOf(initialReplay != null) }
    /** Leaves the replay and returns the screen to the live channel it belongs to. */
    fun exitCatchUp() {
        openFence.next()
        replayRelease?.dispose()
        replayRelease = null
        catchUp = null
        replayRetry = null
        replayFailure = null
        replayOpen = LoadStatus.Idle
        replayOpenRetry = null
        replayStartupFailed = false
        replayStalled = false
        source = null
        playbackError = null
        retryTick = 0
    }

    /**
     * Opens a replay through [startReplay] - the one path for the guide AND the launch, so the walk is picked by
     * the channel's playlist type either way. [applyChannel] moves the screen onto the channel once a session exists.
     */
    suspend fun openReplay(contentId: String, programmeTitle: String, startMs: Long, endMs: Long, applyChannel: () -> Unit) {
        // Checked before anything is torn down: the press that is already minting owns the screen's state.
        if (stalkerMintGate.isBusy && LiveTvData.isStalkerPortal(contentId)) return
        replayRetry = null
        replayFailure = null
        replayStartupFailed = false
        replayStalled = false
        startupBudget = CatchUpStartupBudget()
        val ticket = openFence.next()
        replayOpenTitle = programmeTitle
        replayOpenRetry = { scope.launch { openReplay(contentId, programmeTitle, startMs, endMs, applyChannel) } }
        replayOpen = ReplayOpenPolicy.begin()
        replayRelease?.dispose()
        replayRelease = null
        val nowMs = TraktPlatformClock.nowEpochMs()
        val result = startReplay(
            isM3uPlaylist = LiveTvData.isM3uPlaylist(contentId),
            sourceType = LiveTvData.sourceTypeOf(contentId),
            contentId = contentId,
            programmeTitle = programmeTitle,
            startMs = startMs,
            endMs = endMs,
            nowMs = nowMs,
            m3uWalk = m3uWalk,
            dialectWalk = dialectWalk,
            isStalker = LiveTvData.isStalkerPortal(contentId),
            stalkerLink = { LiveTvData.stalkerArchiveLink(contentId, startMs) },
            mintGate = stalkerMintGate,
            m3uRequest = { LiveTvData.m3uReplayRequest(contentId, startMs, endMs, nowMs) },
            xtreamRequest = { LiveTvData.catchUpRequest(contentId, startMs, endMs) },
            scope = replayEffects,
            admit = { openFence.isCurrent(ticket) },
        )
        // A newer open, a Back or a zap overtook this one: a late result publishes nothing.
        if (!openFence.isCurrent(ticket)) return
        replayOpen = ReplayOpenPolicy.endedBy(result)
        when (result) {
            is ReplayStart.Failed -> replayRetry = { scope.launch { openReplay(contentId, programmeTitle, startMs, endMs, applyChannel) } }
            // A Stalker portal's own words, with Retry = a FRESH create_link (never the spent URL).
            is ReplayStart.Refused -> {
                replayFailure = result.failure
                replayRetry = { scope.launch { openReplay(contentId, programmeTitle, startMs, endMs, applyChannel) } }
            }
            ReplayStart.InFlight -> Unit
            ReplayStart.NoRecording -> {
                catchUpNotice = CatchUpNotice.NO_RECORDING
                // A Retry on a spent Stalker session that now has nothing to play: leave it rather than sit black.
                if (catchUp?.singleUse == true) exitCatchUp()
            }
            is ReplayStart.Started -> {
                replayRelease = result.session.release
                applyChannel()
                catchUpNotice = null
                catchUp = result.session
            }
        }
    }

    LaunchedEffect(Unit) {
        val replay = initialReplay ?: return@LaunchedEffect
        openReplay(initialContentId, replay.programmeTitle, replay.programmeStartMs, replay.programmeEndMs) {}
        pendingInitialReplay = false
    }

    // Resolve (or re-resolve on channel switch / retry) the playable source. A RETRY forces a
    // fresh Stalker create_link: with static-cmd playback the plain re-resolve would rebuild the
    // very URL that just failed (retryTick resets on channel switch, so a switch is never a mint).
    //
    // A replay owns its own resolution below — this effect must not overwrite the archive URL with
    // the live one, so it stands down whenever a catch-up session is active or arriving.
    LaunchedEffect(currentContentId, retryTick, isCatchUp, pendingInitialReplay) {
        if (isCatchUp || pendingInitialReplay) return@LaunchedEffect
        source = null
        sourceContentId = null
        // A zap must not keep the previous channel's frames: they would read as this attempt having started.
        snapshot = PlayerPlaybackSnapshot()
        resolveError = false
        playbackError = null
        playbackErrorSpent = false
        reconnectGaveUp = false
        liveAttempt++
        // Bounded (BoundedLoad): a portal that never answers create_link ends as the error pill + Retry,
        // not a spinner over a black player.
        val resolved = BoundedLoad.run(
            surface = LoadSurface.LIVE_RESOLVE,
            isEmpty = { it == null },
            report = mapOf("source_type" to LiveTvData.sourceTypeOf(currentContentId)),
        ) {
            LiveTvData.resolveSource(
                currentContentId, currentTitle, currentLogo,
                forceMint = retryTick > 0,
                stalkerProfile = stalkerFallback.profile,
            )
        }.valueOrNull()
        if (resolved == null) resolveError = true else {
            stalkerFallback.onOpened(resolved.profileFallback)
            // B275: the failure report names this source's Stalker identity / link / host categories (empty clears).
            com.nuvio.app.core.telemetry.api.PlaybackFailureContext.setLive(resolved.failureFacts)
            source = formatStep?.let { step ->
                resolved.copy(url = LiveFormatStepPolicy.apply(step, resolved.url, resolved.singleUseLink))
            } ?: resolved
            sourceContentId = currentContentId
            connectionEndedAtMs = null
        }
    }

    // Each attempt the dialect walk hands back becomes a real playback try — never an out-of-band
    // probe, which on a max_connections=1 account kicks the viewer's own live stream.
    LaunchedEffect(catchUp?.attempt?.token, catchUpRetryTick) {
        val session = catchUp ?: return@LaunchedEffect
        source = null
        resolveError = false
        playbackError = null
        reconnectGaveUp = false
        // Bounded like the live resolve: a DNS lookup that never answers ends as the error pill + Retry.
        val resolved = BoundedLoad.run(
            surface = LoadSurface.LIVE_RESOLVE,
            report = mapOf("source_type" to LiveTvData.sourceTypeOf(session.contentId), "kind" to "catchup_source"),
        ) { LiveTvData.catchUpSource(session.contentId, session.attempt.url, session.singleUse) }.valueOrNull()
        if (resolved == null) resolveError = true else source = resolved
    }
    // F-3: a replay took the screen. The live channel's pending reconnect / re-mint is cancelled (and fenced by
    // sourceOwnership should it wake anyway), and its "Reconnecting… (attempt N of M)" ladder does not follow the
    // viewer into the replay, nor back to live afterwards: leaving the replay is a fresh tune.
    LaunchedEffect(isCatchUp) {
        if (!isCatchUp) return@LaunchedEffect
        pendingRemint?.cancel()
        pendingRemint = null
        freezeReconnector.onChannelChanged()
    }
    // A continuing replay watches the shows that follow: look up the one after the programme on screen.
    LaunchedEffect(catchUp?.contentId, catchUp?.endMs, catchUp?.continues) {
        val session = catchUp
        replayNext = if (session != null && session.continues) {
            runCatching { LiveTvData.replayRowAt(session.contentId, session.endMs) }.getOrNull()
        } else {
            null
        }
    }
    // Always re-resolve on retry: live links carry expiring tokens (Stalker create_link is
    // single-use/short-TTL), so controller.retry() would just replay the dead URL.
    // USER retry only: reset the panel breaker first (WP6) so the re-resolve is never met with a
    // fast-fail — the AUTOMATIC one-shot re-resolve below must not reset.
    // reResolve is also the freeze watcher's automatic reconnect, so it never touches the recovery
    // budgets; only [onRetry] (the viewer's Retry) starts them over.
    val reResolve: () -> Unit = {
        pendingRemint?.cancel()
        pendingRemint = null
        LiveTvData.resetPanelGuard(currentContentId)
        reconnectGaveUp = false
        source = null
        controller = null
        snapshot = PlayerPlaybackSnapshot()
        retryTick++
    }
    // B259: an AUTOMATIC re-mint (the one-shot re-resolve after an error, the freeze reconnect). For a single-use link
    // inside the provider's one-connection window it lets go of the dead connection now and mints once the window has
    // passed (LiveRemintSpacingPolicy); otherwise it mints at once. Only spaces attempts: the budgets still decide.
    // [switchingProfile]: the header-profile fallback's re-mint, which never waits (StalkerStreamIdentityPolicy.remintDelayMs).
    fun spacedAutomaticReMint(switchingProfile: Boolean = false, mint: () -> Unit) {
        val now = TraktPlatformClock.nowEpochMs()
        val waitMs = StalkerStreamIdentityPolicy.remintDelayMs(
            switchingProfile, source?.singleUseLink == true, connectionEndedAtMs ?: now, now,
        )
        retriedInsideConnectionWindow = false
        if (waitMs <= 0L) { mint(); return }
        val ticket = sourceOwnership.scheduleLiveReconnect(currentContentId)
        controller = null
        snapshot = PlayerPlaybackSnapshot()
        source = null
        playbackError = null
        pendingRemint?.cancel()
        pendingRemint = scope.launch {
            delay(waitMs)
            pendingRemint = null
            // A zap, a replay or a Retry since then owns the screen: this re-mint no longer applies (F-3).
            if (sourceOwnership.mayFire(ticket, currentContentId)) mint()
        }
    }
    // B259 follow-up: the attempt's StalkerOpenFailureGate decided the first open failed on a portal-host Stalker
    // stream that may switch: re-mint NOW (a create_link lives 5 s) with the tune's other profile, no error pill.
    // An automatic re-mint: the panel guard (a viewer-only reset) is left alone.
    fun switchStalkerProfile() {
        if (isCatchUp) return
        connectionEndedAtMs = TraktPlatformClock.nowEpochMs()
        spacedAutomaticReMint(switchingProfile = true) {
            controller = null
            snapshot = PlayerPlaybackSnapshot()
            source = null
            retryTick++
        }
    }
    // The channel's first open failed with a reason a retry can fix (5xx, unreachable; LiveOpenRetryPolicy): let go of
    // the attempt and re-open after the reconnector's backoff. The "Reconnecting… (attempt N of M)" line shows meanwhile;
    // a zap, a replay or the viewer's Retry cancels it, and the ladder's cap ends it in the error + Retry.
    fun retryOpenAfter(delayMs: Long) {
        val ticket = sourceOwnership.scheduleLiveReconnect(currentContentId)
        connectionEndedAtMs = TraktPlatformClock.nowEpochMs()
        controller = null
        snapshot = PlayerPlaybackSnapshot()
        source = null
        playbackError = null
        pendingRemint?.cancel()
        pendingRemint = scope.launch {
            delay(delayMs)
            pendingRemint = null
            // F-3: checked against the screen as it is NOW. A replay started during the backoff owns the source.
            if (sourceOwnership.mayFire(ticket, currentContentId)) spacedAutomaticReMint(mint = reResolve)
        }
    }
    // S7c / B298: a first open that failed on the format (or ended with no text) tries the `.ts` form once, on a
    // FRESH link (an automatic re-mint: a spent single-use link is never re-requested). True when it took the step.
    fun tryFormatStep(message: String?, openFailedWithoutText: Boolean): Boolean {
        if (isCatchUp) return false
        val formatFailure = message != null &&
            LiveTvFailureReasonPolicy.classify(null, message) == LiveTvFailureReasonPolicy.Reason.UNSUPPORTED
        val step = LiveFormatStepPolicy.next(
            source?.url, source?.singleUseLink == true, formatFailure, openFailedWithoutText, formatTried,
        ) ?: return false
        formatTried = formatTried + step
        formatStep = step
        connectionEndedAtMs = TraktPlatformClock.nowEpochMs()
        spacedAutomaticReMint(mint = reResolve)
        return true
    }
    val onRetry: () -> Unit = {
        // The viewer's Retry starts the channel over at the link as the provider gives it.
        formatStep = null
        formatTried = emptySet()
        // The viewer asked for it now: never delayed, but remembered for the reason line if it lands in the window.
        retriedInsideConnectionWindow = LiveRemintSpacingPolicy.userRetryInsideWindow(
            source?.singleUseLink == true, connectionEndedAtMs, TraktPlatformClock.nowEpochMs(),
        )
        pendingRemint?.cancel()
        pendingRemint = null
        freezeReconnector.onUserRetry()
        sourceOwnership.onUserRetry()
        autoRefreshGuard.reset()
        stalkerFallback.reset()
        // F2: the viewer's Retry starts the backup walk over from the copy on screen.
        failover.start(currentContentId, channelCopies.map { it.asFailoverSource() })
        val reopen = replayRetry ?: replayOpenRetry.takeIf { replayOpenEffective is LoadStatus.Failed }
        val session = catchUp
        when (ReplayRetryPolicy.stepFor(hasPendingReopen = reopen != null, session = session?.let { ReplayRetryPolicy.Session(it.singleUse) })) {
            // A replay that never opened: ask for it again.
            ReplayRetryPolicy.Step.REOPEN_PENDING -> { replayRetry = null; reopen?.invoke() }
            // A single-use replay (Stalker archive): its URL was spent by the first open, so Retry mints a FRESH
            // create_link under BoundedLoad, whether the failure was a playback error or a failed DNS resolve.
            ReplayRetryPolicy.Step.MINT_FRESH -> {
                session?.let { spent ->
                    scope.launch { openReplay(spent.contentId, spent.programmeTitle, spent.startMs, spent.endMs) {} }
                }
            }
            // A reusable replay on screen: re-resolve ITS source (the live resolve is standing down).
            ReplayRetryPolicy.Step.RE_RESOLVE_REPLAY -> session?.let { current ->
                controller = null
                snapshot = PlayerPlaybackSnapshot()
                playbackError = null
                startupBudget.reset()
                replayStartupFailed = false
                replayStalled = false
                catchUp = current.copy(proven = false)
                catchUpRetryTick++
            } ?: Unit
            ReplayRetryPolicy.Step.RE_RESOLVE_LIVE -> reResolve()
        }
    }

    // One AUTOMATIC fresh re-resolve per tune: a mid-watch 401 (token expired, or the portal
    // session was rotated by another device on the same MAC) recovers invisibly; a second failure
    // on the freshly minted link means the channel/account is the problem — surface the error pill
    // instead of hammering the portal. Counted per tune, not per URL: each create_link is a new
    // URL, so the old URL-keyed guard minted again on every failure (LiveTvAutoRefreshGuard).
    //
    // Never during a replay: there the dialect walk owns failure, and a re-resolve would rebuild
    // the LIVE url for a viewer who asked for a recording.
    LaunchedEffect(playbackError) {
        if (isCatchUp) return@LaunchedEffect
        if (source?.url == null) return@LaunchedEffect
        if (playbackError == null) return@LaunchedEffect
        // B259: the stream's connection ended with this error: the provider's one-connection window starts now.
        connectionEndedAtMs = TraktPlatformClock.nowEpochMs()
        if (autoRefreshGuard.admit(snapshot.positionMs)) spacedAutomaticReMint { retryTick++ } else playbackErrorSpent = true
    }

    // Defence in depth for CatchUpPlayback.sessionSurvivesChannel: whatever moved the channel — a
    // guide click, the sheet's "Watch live", a caller added later — a session that no longer
    // belongs to the channel on screen is dropped HERE. Both replay entry points set the channel
    // before the session, so a legitimate replay never trips this.
    LaunchedEffect(currentContentId, catchUp) {
        val session = catchUp ?: return@LaunchedEffect
        if (!CatchUpPlayback.sessionSurvivesChannel(session.contentId, currentContentId)) exitCatchUp()
    }

    /**
     * A Stalker replay's link failed to play (an error, or no frame in time). It is spent: nothing is walked,
     * re-opened or probed. The screen ends the wait with the pill and Retry, and Retry mints a FRESH create_link.
     */
    fun failSingleUseReplay(session: CatchUpSession, startupTimedOut: Boolean) {
        snapshot = snapshot.copy(isLoading = false, isPlaying = false)
        controller = null
        source = null
        // Latched so the first-frame deadline does not re-arm on the spent session while the retry mints.
        catchUp = session.copy(proven = true)
        replayFailure = StalkerReplayOutcome.ofSession(startupTimedOut)
        replayStartupFailed = startupTimedOut
        replayRetry = {
            // No hand-rolled loading flag (R7): the fresh mint runs under BoundedLoad inside openReplay.
            scope.launch { openReplay(session.contentId, session.programmeTitle, session.startMs, session.endMs) {} }
        }
    }

    /**
     * Reports the outcome of the current attempt to the walk and follows its answer.
     *
     * TRANSPORT advances the ladder, DECODE stops it, exhaustion ends it with nothing pinned — a
     * dead stream_id or a panel briefly down must not poison the learned winner.
     */
    fun onCatchUpFailure(message: String?) {
        val session = catchUp ?: return
        if (session.proven) return
        if (CatchUpPlayback.isSessionLimit(message)) {
            catchUpNotice = CatchUpNotice.SESSION_LIMIT
            exitCatchUp()
            return
        }
        if (session.singleUse) { failSingleUseReplay(session, startupTimedOut = false); return }
        val failure = CatchUpPlayback.failureKind(message)
        val walked = session.ladder?.onFailure(session.attempt.token, failure) ?: CatchUpDialectWalk.Step.Stale
        when (val step = walked) {
            is CatchUpDialectWalk.Step.Next -> catchUp = session.copy(attempt = step.attempt)
            CatchUpDialectWalk.Step.Stale -> Unit   // a superseded walk's late answer — ignore
            else -> {
                catchUpNotice = CatchUpNotice.NO_RECORDING
                exitCatchUp()
            }
        }
    }

    /**
     * The current link produced no frame in time. The walk is told it was a transport failure and
     * offers the next candidate; when the budget is spent, or the ladder is exhausted, the replay ends
     * as a terminal Failed with Retry (a hung link is the provider's, so it is not "no recording").
     */
    fun onCatchUpStartupTimeout() {
        val session = catchUp ?: return
        if (session.proven) return
        if (session.singleUse) { failSingleUseReplay(session, startupTimedOut = true); return }
        val advance = startupBudget.onTimeout() == CatchUpStartupPolicy.Decision.ADVANCE
        val kind = CatchUpDialectWalk.FailureKind.TRANSPORT
        val step = if (!advance) null else session.ladder?.onFailure(session.attempt.token, kind)
        when (step) {
            is CatchUpDialectWalk.Step.Next -> catchUp = session.copy(attempt = step.attempt)
            CatchUpDialectWalk.Step.Stale -> Unit
            else -> {
                snapshot = snapshot.copy(isLoading = false, isPlaying = false)
                controller = null
                replayStartupFailed = true
            }
        }
    }

    /** Opens a replay: the walk picks the first URL to try, and the sheet (if any) closes. */
    fun startCatchUp(channel: LiveGuideChannel, programme: XtreamProgram) {
        sheetTarget = null
        scope.launch {
            openReplay(channel.contentId, programme.title, programme.startMs, programme.endMs) {
                currentContentId = channel.contentId
                currentTitle = channel.name
                currentLogo = channel.logo
            }
        }
    }

    /** The OK rule, split by state — the artifact's decision 2. */
    fun onProgrammeAction(
        channel: LiveGuideChannel,
        programme: XtreamProgram,
        action: XtreamCatchUp.ProgrammeAction,
    ) {
        when (action) {
            // Finished and replayable: one press plays it, TiviMate-style. There is only one
            // destination, so a sheet would be a dialog asking "yes?".
            XtreamCatchUp.ProgrammeAction.REPLAY -> startCatchUp(channel, programme)
            // Airing on an archive channel: "restart this" and "join it live" are both reasonable
            // and neither is obviously default, so this is the ONE state that gets two buttons.
            XtreamCatchUp.ProgrammeAction.START_OVER -> sheetTarget = ProgrammeSheetTarget(channel, programme, action)
            else -> Unit
        }
    }

    // Guide channel column (once, from the launch channel's account).
    LaunchedEffect(initialContentId, overlaySnapshot, guideAttempt) {
        val playlistId = com.nuvio.app.features.iptv.XtreamItemRegistry.parseId(initialContentId)?.accountId.orEmpty()
        if (channels.isEmpty()) guideLoad = BoundedLoad.begin(com.nuvio.app.features.iptv.LoadSurface.HUB_CATEGORIES)
        val outcome = BoundedLoad.run(
            com.nuvio.app.features.iptv.LoadSurface.HUB_CATEGORIES,
            // An M3U/Stalker lineup still importing keeps the deadline open while rows arrive.
            progress = com.nuvio.app.features.iptv.IptvImportProgress.of(playlistId),
            onProgress = { if (channels.isEmpty()) guideLoad = it },
            report = mapOf("row" to "livetv_guide_channels"),
        ) { LiveTvData.guideChannels(initialContentId) }
        outcome.valueOrNull()?.let { channels = it }
        guideLoad = outcome.status
    }

    // Load programmes for any channel that asks (lazy, cached, de-duped).
    //
    // De-duped per (channel, window): the old key was the channel alone, which was right when the
    // guide only ever showed now-forward, and would mean nothing ever reloads once it can travel.
    val loadWindow: suspend (String) -> Unit = { contentId ->
        val fromMs = guideAnchorMs
        val toMs = GuideTimeTravel.windowEndMs(guideAnchorMs)
        val windowKey = "$contentId@$guideAnchorMs"
        val travellingNow = GuideTimeTravel.isTravelling(guideAnchorMs, nowMs)
        val history = if (travellingNow) {
            // A past window tells a failed read from an empty one (UX275); the live window keeps its now-and-next fallback.
            val read = readStoredGuide { LiveTvData.historyProgrammesOrThrow(contentId, fromMs, toMs) }
            historyReads[windowKey] = GuideHistoryStripPolicy.readStatus(read)
            (read as? StoredGuideRead.Ok)?.programmes ?: emptyList()
        } else {
            LiveTvData.historyProgrammes(contentId, fromMs, toMs)
        }
        when (
            GuideWindowSource.forWindow(
                hasStoredHistory = history.isNotEmpty(),
                historyAlreadyShown = windowKey in historyShownWindows,
                travelling = GuideTimeTravel.isTravelling(guideAnchorMs, nowMs),
            )
        ) {
            GuideWindowSource.Source.HISTORY -> {
                historyShownWindows.add(windowKey)
                programmes[contentId] = history
            }
            // The panel's now-and-next: the live window's first paint, and what every non-Xtream
            // playlist has. Refused once history has landed for this window — see GuideWindowSource.
            GuideWindowSource.Source.NOW_NEXT -> {
                val list = LiveTvData.programmes(contentId)
                if (list.isNotEmpty() && windowKey !in historyShownWindows) programmes[contentId] = list
            }
            GuideWindowSource.Source.NONE -> programmes.remove(contentId)
        }
    }
    /**
     * Fetch now/next for a SETTLED window of channels ([GuideEpgPrefetchPolicy]).
     *
     * Two guards, because neither alone was enough:
     *  - `requestedProgrammes` stamps once per (channel, window), so a settle overlapping the
     *    previous one costs nothing.
     *  - [TileEpgQueue] is the same bounded, newest-first backlog the hub tiles run on, so even a
     *    settle storm can never put more than two requests on the panel at once. An evicted entry
     *    releases its stamp, so a revisit fetches it after all.
     *
     * [contentIds] arrives in resolve order and the queue is newest-first, so it is enqueued
     * REVERSED — the row that should resolve soonest has to end up at the FRONT of the backlog.
     */
    val onNeedProgrammes: (List<String>) -> Unit = { contentIds ->
        val anchorMs = guideAnchorMs
        for (contentId in contentIds.asReversed()) {
            val windowKey = "$contentId@$anchorMs"
            if (requestedProgrammes.add(windowKey)) {
                TileEpgQueue.enqueue(
                    key = "guide:$windowKey",
                    onEvicted = { requestedProgrammes.remove(windowKey) },
                ) {
                    // The queue owns ADMISSION only; the work itself runs on the composition
                    // scope so the guide's bookkeeping (`historyShownWindows`, `programmes`)
                    // stays confined to one dispatcher — Kotlin/Native does not forgive a racy
                    // plain set. Joining keeps the queue's two-worker ceiling meaningful, and a
                    // launch on a cancelled scope joins instantly, so leaving never wedges it.
                    scope.launch { loadWindow(contentId) }.join()
                    // Did any rung answer for this row? Drives the queue's per-channel cooldown,
                    // so a channel the panel has no guide for stops being re-asked every settle.
                    programmes[contentId]?.isNotEmpty() == true
                }
            }
        }
    }
    // New guide data landed while the guide was open (typically: the playlist's XMLTV ingest
    // finished after the rows had already asked and been stamped empty). Re-ask the focused
    // channel and the visible rows that answered empty — see GuideDataRefreshPolicy.
    val guideDataGeneration by LiveTvData.guideDataGeneration.collectAsStateWithLifecycle()
    val seenGuideDataGeneration = remember { guideDataGeneration }
    LaunchedEffect(guideDataGeneration) {
        if (!GuideDataRefreshPolicy.changedSince(seenGuideDataGeneration, guideDataGeneration)) return@LaunchedEffect
        val plan = GuideDataRefreshPolicy.plan(
            requestedStamps = requestedProgrammes.toSet(),
            hasProgrammes = { !programmes[it].isNullOrEmpty() },
            visible = lastGuideWindow,
            current = currentContentId,
            anchorMs = guideAnchorMs,
        )
        requestedProgrammes.removeAll(plan.dropStamps)
        onNeedProgrammes(plan.reask)
    }
    // The FOCUSED channel — and only it — gets its full history pulled. A page of rows each
    // fetching its own table is exactly how a guide turns 2 MB into 40 MB on a 1 GB box.
    //
    // Keyed on the ANCHOR too, so travelling re-attempts a history fetch that failed. A fetch is
    // swallowed on failure and never stamped, so the channel would otherwise show an empty past
    // for the life of the screen — one transient panel error (or an open circuit breaker at the
    // moment of entry) and the feature looks unimplemented. A fetch that DID land is stamped, so
    // this costs a DB read per travel step and no network at all (CatchUpEpgPolicy.shouldFetch).
    // A panel that keeps refusing the call is not re-asked per channel or per step: three failures in a row
    // open a ten-minute per-playlist cooldown (GuideHistoryRefusalPolicy). Leaving this effect cancels the
    // fetch, so at most one runs from here at a time.
    LaunchedEffect(currentContentId, guideAnchorMs) {
        onNeedProgrammes(listOf(currentContentId))
        val windowKey = "$currentContentId@$guideAnchorMs"
        historyFetches[windowKey] = BoundedLoad.begin(com.nuvio.app.features.iptv.LoadSurface.GUIDE_HISTORY)
        try {
            historyFetches[windowKey] = LiveTvData.ensureHistory(currentContentId)
        } finally {
            // Focus moved mid-fetch: this attempt ended with no answer, so it must not read as a deadline failure later.
            if (historyFetches[windowKey] is LoadStatus.Loading) historyFetches.remove(windowKey)
        }
        requestedProgrammes.remove(windowKey)
        loadWindow(currentContentId)
    }

    /** UX275: the Retry chip on a failed past row. Asks through the refusal cooldown once, then re-reads the window. */
    val retryHistory: (LiveGuideChannel) -> Unit = { channel ->
        val windowKey = "${channel.contentId}@$guideAnchorMs"
        historyReads.remove(windowKey)
        scope.launch {
            historyFetches[windowKey] = BoundedLoad.begin(com.nuvio.app.features.iptv.LoadSurface.GUIDE_HISTORY)
            try {
                historyFetches[windowKey] = LiveTvData.ensureHistory(channel.contentId, userRetry = true)
            } finally {
                if (historyFetches[windowKey] is LoadStatus.Loading) historyFetches.remove(windowKey)
            }
            loadWindow(channel.contentId)
        }
    }

    fun switchTo(channel: LiveGuideChannel) {
        // A replay is never zapped away by the live path: the tap is deliberate, so it lands, but
        // the archive session is torn down first rather than leaving a replay URL wearing another
        // channel's identity. See CatchUpPlayback.allowsChannelChange.
        if (!CatchUpPlayback.allowsChannelChange(replayOnScreen())) exitCatchUp()
        if (channel.contentId == currentContentId && channel.contentId == rowContentId) return
        // F2: a zap is the viewer's tune: a fresh backup walk for the new channel (its copies load below).
        if (channel.contentId != rowContentId) channelCopies = emptyList()
        rowContentId = channel.contentId
        failover.start(channel.contentId, channelCopies.map { it.asFailoverSource() })
        currentContentId = channel.contentId
        currentTitle = channel.name
        currentLogo = channel.logo
        retryTick = 0   // a fresh channel is a first tune, not a retry — its resolve must not mint
    }

    /** F1: the viewer picked one copy from the sources sheet: tune it, and restart the backup walk from it. */
    fun pickSource(copy: LiveChannelCopy) {
        if (!CatchUpPlayback.allowsChannelChange(replayOnScreen())) exitCatchUp()
        failover.start(copy.contentId, channelCopies.map { it.asFailoverSource() })
        if (copy.contentId == currentContentId) return
        currentContentId = copy.contentId
        retryTick = 0
    }

    // F1/F2: every copy of the tuned row (its own alternates, then other playlists' matches), read once per row.
    // Not a poll: it re-runs only when the row or the lineup changes.
    LaunchedEffect(rowContentId, channels) {
        val row = channels.firstOrNull { it.contentId == rowContentId } ?: return@LaunchedEffect
        val copies = LiveTvData.channelCopies(row)
        channelCopies = copies
        failover.addSources(copies.map { it.asFailoverSource() })
    }

    /** F5: an airing's button in "Shows in the guide". */
    fun onShowAction(airing: GuideProgrammeSearchPolicy.Airing, action: GuideProgrammeSearchPolicy.Action) {
        val channel = channels.firstOrNull { it.contentId == airing.channel.contentId } ?: return
        val programme = XtreamProgram(
            title = airing.title, description = "", startMs = airing.startMs, endMs = airing.endMs, nowPlaying = false,
        )
        when (action) {
            GuideProgrammeSearchPolicy.Action.WATCH -> switchTo(channel)
            GuideProgrammeSearchPolicy.Action.REPLAY -> startCatchUp(channel, programme)
            // The programme sheet already owns Record / Record series and their confirmations.
            GuideProgrammeSearchPolicy.Action.RECORD ->
                sheetTarget = ProgrammeSheetTarget(channel, programme, XtreamCatchUp.ProgrammeAction.NONE)
            GuideProgrammeSearchPolicy.Action.REMIND -> scope.launch {
                com.nuvio.app.features.notifications.ProgrammeReminders.toggle(
                    com.nuvio.app.features.notifications.ProgrammeReminder(
                        channelContentId = channel.contentId, channelName = channel.name,
                        title = airing.title, startMs = airing.startMs, endMs = airing.endMs,
                    ),
                )
            }
        }
    }

    // F28 + B123: the live picture (aspect + manual zoom), lane F's model keyed by CHANNEL — each
    // channel opens with its own remembered picture; live never rewrites the global aspect.
    var livePicture by remember(currentContentId) {
        val settings = PlayerSettingsRepository.uiState.value
        mutableStateOf(
            LiveFullscreenControlsPolicy.initialPicture(
                rememberEnabled = settings.rememberPlayerPreferences,
                stored = PlayerTrackPreferenceStorage.load(currentContentId),
                globalResizeMode = settings.resizeMode,
            ),
        )
    }
    fun changePicture(next: PictureChoice) {
        livePicture = next
        val remember = PlayerSettingsRepository.uiState.value.rememberPlayerPreferences
        if (!PlayerPreferencePolicy.persistsSeriesChoice(remember, currentContentId)) return
        val current = PlayerTrackPreferenceStorage.load(currentContentId) ?: PersistedPlayerTrackPreference()
        PlayerTrackPreferenceStorage.save(
            currentContentId,
            PlayerPreferencePolicy.withPicture(current, next.resizeMode, next.zoom),
        )
    }
    fun zapBy(delta: Int) {
        val targetId = LiveFullscreenControlsPolicy.neighbour(channels.map { it.contentId }, rowContentId, delta) ?: return
        channels.firstOrNull { it.contentId == targetId }?.let(::switchTo)
    }

    // ---- Orientation / fullscreen state ----
    val physicalLandscape by rememberPhysicalLandscape()
    var manualOrientation by remember { mutableStateOf<Boolean?>(null) } // true=landscape,false=portrait,null=follow
    // Exiting fullscreen only needs a temporary portrait pin: once the phone physically catches
    // up, hand control back to the sensor so rotate-to-fullscreen keeps working. Entering
    // fullscreen is intentionally different. A tap on Fullscreen is explicit user intent, so keep
    // landscape locked until Back/Exit instead of letting a small device movement silently return
    // the viewer to the docked guide.
    LaunchedEffect(physicalLandscape, manualOrientation) {
        val manual = manualOrientation
        val physical = physicalLandscape
        if (manual == false && physical == false) {
            manualOrientation = null
        }
    }
    val orientationMode = when (manualOrientation) {
        true -> LiveOrientationMode.ForceLandscape
        false -> LiveOrientationMode.ForcePortrait
        null -> LiveOrientationMode.Sensor
    }
    ApplyLiveOrientation(orientationMode)

    val replayShown = catchUp
    val nowNext = remember(programmes[currentContentId], nowMs, replayShown?.startMs, replayShown?.endMs) {
        if (replayShown != null) {
            GuideNowNextPolicy.selectForReplay(
                programmes[currentContentId].orEmpty(), replayShown.startMs, replayShown.endMs, replayShown.programmeTitle,
            )
        } else {
            nowNextOf(programmes[currentContentId], nowMs)
        }
    }

    // S1b: the Sports game this channel is showing now (confident matches only, NowShowingGamePolicy) -> the Game control.
    // Re-asked when the channel, its programme or the minute changes; the port itself never fetches on a timer.
    val liveGamePanel = remember { com.nuvio.app.core.contracts.LiveGamePanelAccess.current() }
    val gameProgramme = nowNext.now?.takeIf { catchUp == null }
    var nowShowingGame by remember(currentContentId) { mutableStateOf<String?>(null) }
    LaunchedEffect(liveGamePanel, currentTitle, gameProgramme?.title, gameProgramme?.startMs, nowMs / 60_000L, catchUp == null) {
        if (liveGamePanel == null || catchUp != null) { nowShowingGame = null; return@LaunchedEffect }
        liveGamePanel.nowShowing(
            currentTitle,
            gameProgramme?.let { com.nuvio.app.core.contracts.LiveProgrammeNow(it.title, it.description, it.startMs, it.endMs) },
            nowMs,
        ).collect { nowShowingGame = it }
    }
    var gamePanelKey by remember { mutableStateOf<String?>(null) }
    val openGame: (() -> Unit)? = nowShowingGame?.let { key -> { gamePanelKey = key } }

    // --- Live pause / rewind (one controller per player instance; the screen only renders its state) ------
    val pause = rememberLivePauseController(
        instanceId = LIVE_TV_PAUSE_INSTANCE,
        // Live (and Retry): the ordinary channel open, which also mints a fresh single-use link.
        onRetune = reResolve,
        // A long pause on a channel with a provider archive resumes from the archive at the pause instant.
        onOpenCatchUp = { startMs, endMs ->
            scope.launch {
                val request = LiveTvData.catchUpRequest(currentContentId, startMs, endMs)
                val session = beginLaunchReplay(
                    walk = dialectWalk,
                    request = request,
                    contentId = currentContentId,
                    programmeTitle = nowNext.now?.title ?: currentTitle,
                    startMs = startMs,
                    endMs = endMs,
                    nowMs = TraktPlatformClock.nowEpochMs(),
                )
                if (session == null) {
                    catchUpNotice = CatchUpNotice.NO_RECORDING
                    controller?.play()   // no archive after all: carry on with the live picture that was paused
                } else {
                    catchUpNotice = null
                    catchUp = session
                }
            }
        },
        // The same live-resolve path the screen uses, forced to mint (the capture never re-opens a spent link).
        mint = {
            val minted = LiveTvData.resolveSource(
                currentContentId, currentTitle, currentLogo, forceMint = true, stalkerProfile = stalkerFallback.profile,
            )
                ?: error("no link for $currentContentId")
            LiveLink(minted.url, LiveTvData.withStreamUserAgent(currentContentId, minted.headers))
        },
    )
    val pauseState by pause.state.collectAsState()
    val pauseSurface by pause.surface.collectAsState()
    // A zap or a replay ends the session; a freshly resolved live source (re)opens it.
    LaunchedEffect(currentContentId, isCatchUp) { pause.reset() }
    LaunchedEffect(source, isCatchUp) {
        val live = source ?: return@LaunchedEffect
        if (isCatchUp) return@LaunchedEffect
        pause.onLiveSourceOpened(
            contentId = currentContentId,
            channel = LivePauseChannel(
                isLive = true,
                isCatchUpPlayback = false,
                hasProviderArchive = channels.firstOrNull { it.contentId == currentContentId }?.let { it.catchUpDays > 0 } ?: false,
            ),
            link = LiveLink(live.url, LiveTvData.withStreamUserAgent(currentContentId, live.headers)),
            singleUseLink = live.singleUseLink,
        )
    }
    LaunchedEffect(channels, currentContentId) {
        channels.firstOrNull { it.contentId == currentContentId }?.let { pause.onArchiveKnown(it.catchUpDays > 0) }
    }
    // What the player surface holds: the live source, nothing (the connection is released while the buffer starts),
    // or the local growing playlist.
    val surfaceSource: LiveChannelSource? = when (val held = pauseSurface) {
        LivePauseSurface.Live -> source
        LivePauseSurface.Released -> null
        is LivePauseSurface.Local -> LiveChannelSource(url = held.playlistUrl)
    }
    val shiftedPause = pauseState as? LivePauseState.Shifted
    val onPlayPause: () -> Unit = {
        if (pause.handlesPlayPause) pause.togglePlayPause(snapshot.isPlaying)
        else {
            userPausedPlain = snapshot.isPlaying
            if (snapshot.isPlaying) controller?.pause() else controller?.play()
        }
    }
    LaunchedEffect(snapshot.isPlaying, source) { if (snapshot.isPlaying) userPausedPlain = false }
    // The viewer paused on purpose: held until the engine plays again (any resume, zap or retry clears it).
    val liveUserPaused = when (pauseState) {
        is LivePauseState.Shifted -> (pauseState as LivePauseState.Shifted).paused
        else -> userPausedPlain
    }
    val pausePlaying = when (pauseState) {
        is LivePauseState.Shifted -> !(pauseState as LivePauseState.Shifted).paused
        is LivePauseState.Preparing, is LivePauseState.Failed -> false
        LivePauseState.Off -> snapshot.isPlaying
    }

    // F58: speed only behind the live edge — a time-shift or a catch-up replay — and back to 1x on the way
    // to the edge (Go live, a zap, leaving the replay, or a fast speed catching up). LivePlaybackSpeedPolicy.
    var liveSpeed by remember { mutableStateOf(LivePlaybackSpeedPolicy.NORMAL) }
    val speedAllowed = LivePlaybackSpeedPolicy.allowsSpeed(isLive = true, isCatchUp = isCatchUp, isTimeShifted = shiftedPause != null)
    val speedHeadroomMs: Long? = shiftedPause?.behindLiveMs ?: catchUp?.let { session ->
        LivePlaybackSpeedPolicy.replayHeadroomMs(
            streamStartMs = session.streamStartMs,
            windowEndMs = session.windowEndMs,
            positionMs = snapshot.positionMs,
            nowMs = TraktPlatformClock.nowEpochMs(),
            edgeGuardMs = CatchUpPlayback.LIVE_EDGE_GUARD_MS,
        )
    }
    val effectiveSpeed = LivePlaybackSpeedPolicy.effectiveSpeed(liveSpeed, speedAllowed, speedHeadroomMs)
    LaunchedEffect(controller, effectiveSpeed) {
        if (effectiveSpeed != liveSpeed) liveSpeed = effectiveSpeed
        controller?.setPlaybackSpeed(effectiveSpeed)
    }
    val onSpeedClick: (() -> Unit)? = if (speedAllowed) ({ liveSpeed = LivePlaybackSpeedPolicy.next(liveSpeed) }) else null

    // F4a: the channel's own audio offset, re-applied whenever the channel or the engine changes. A replay
    // shares its channel's offset (ChannelAudioDelayPolicy).
    val audioDelayChannelId = catchUp?.contentId ?: currentContentId
    val audioOutputKey = rememberAudioOutputKey(
        enabled = PlayerSettingsRepository.uiState.collectAsState().value.rememberAudioDelayPerDevice,
    )
    var liveAudioDelayMs by remember { mutableStateOf(0) }
    LaunchedEffect(audioDelayChannelId, audioOutputKey) {
        liveAudioDelayMs = ChannelAudioDelayStore.initialDelayMs(audioDelayChannelId, audioOutputKey)
    }
    LaunchedEffect(controller, liveAudioDelayMs) {
        controller?.takeIf { it.supportsAudioDelay }?.setAudioDelayMs(liveAudioDelayMs)
    }
    val onAudioDelayChanged: (Int) -> Unit = { requested ->
        liveAudioDelayMs = ChannelAudioDelayStore.change(
            channelId = audioDelayChannelId,
            delayMs = requested,
            engineSupportsDelay = controller?.supportsAudioDelay == true,
        )
    }

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(colors.surface),
    ) {
        // Rotation drives fullscreen where the window follows the device. Desktop windows are
        // landscape at every size, so there fullscreen is whatever the user last asked for —
        // otherwise the guide below would never get a chance to render.
        var toggledFullscreen by remember { mutableStateOf(false) }
        val wideWindow = maxWidth > maxHeight
        // B184: a large screen (iPad, tablet) cannot be made to rotate on request, so fullscreen is a manual mode there.
        val largeScreen = LiveTvFullscreenPolicy.isLargeScreen(minOf(maxWidth, maxHeight).value)
        val manualFullscreen = LiveTvFullscreenPolicy.isManual(LiveTvFullscreenFollowsWindowAspect, largeScreen)
        val fullscreen = LiveTvFullscreenPolicy.fullscreen(
            followsAspect = LiveTvFullscreenFollowsWindowAspect,
            isLargeScreen = largeScreen,
            wideWindow = wideWindow,
            manualFullscreen = toggledFullscreen,
        )
        val dockedPlayerHeight = maxHeight * DOCKED_PLAYER_HEIGHT_FRACTION
        // One deadline per resolved source attempt, cancelled on switch/Retry/screen exit.
        // Startup failures have their own latch so they never enter the token-refresh loop.
        // The channel whose source is on screen right now; an engine snapshot is only meaningful while it is the channel
        // being tuned (see LivePlaybackStartupPolicy.isStale). A replay owns its own source and is never judged by it.
        val attemptContentId = sourceContentId
        val startupPolicy = remember(source, retryTick, isCatchUp) {
            // Armed = this channel already played; a re-resolve now is the freeze watcher's reconnect.
            LivePlaybackStartupPolicy(
                recoveringPlayedChannel = LivePlaybackStartupPolicy.recoversPlayedChannel(
                    armed = freezeReporter.isArmed,
                    armedContentId = freezeReporter.armedContentId,
                    contentId = currentContentId,
                ),
            )
        }
        var startupFailed by remember(startupPolicy) { mutableStateOf(false) }
        // UX191: the engine's text for a failed first open, kept ONLY to classify the reason line. It is not
        // playbackError on purpose: that one drives the mid-playback token-refresh path a startup failure stays out of.
        var startupFailureMessage by remember(startupPolicy) { mutableStateOf<String?>(null) }
        // B259 follow-up: this attempt's failed open, decided once (StalkerOpenFailureGate): an ended snapshot that
        // could still switch the Stalker header profile waits a short grace for the engine's error text first.
        val openFailureGate = remember(startupPolicy) { StalkerOpenFailureGate(stalkerFallback) }
        var openFailureGraceMs by remember(startupPolicy) { mutableStateOf<Long?>(null) }
        LaunchedEffect(openFailureGate, openFailureGraceMs) {
            val waitMs = openFailureGraceMs ?: return@LaunchedEffect
            delay(waitMs)
            when (openFailureGate.onGraceElapsed()) {
                StalkerOpenFailureGate.Step.Switch -> switchStalkerProfile()
                StalkerOpenFailureGate.Step.Proceed -> {
                    // The open ended and no text named why (Android libmpv: END_FILE "loading failed", and no
                    // status line landed within the grace). Unknown is not final: the bounded reconnect first,
                    // then the give-up error + Retry. An unreadable `.m3u8` first tries its `.ts` form once (S7c).
                    if (tryFormatStep(null, openFailedWithoutText = true)) return@LaunchedEffect
                    freezeReconnector.onOpenFailed(null)?.let { delayMs ->
                        retryOpenAfter(delayMs)
                        return@LaunchedEffect
                    }
                    startupFailed = true
                    snapshot = snapshot.copy(isLoading = false, isPlaying = false)
                    controller = null
                }
                else -> Unit
            }
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(startupPolicy, lifecycleOwner, startupFailed, pauseSurface) {
            // A pause owns the surface: no live picture is expected until Live, so the startup deadline stands down.
            if (source == null || isCatchUp || startupFailed || pauseSurface != LivePauseSurface.Live) return@LaunchedEffect
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(LivePlaybackStartupPolicy.TIMEOUT_MS)
                startupFailed = startupPolicy.sample(
                    PlayerPlaybackSnapshot(), LivePlaybackStartupPolicy.TIMEOUT_MS,
                )
                if (startupFailed) {
                    snapshot = snapshot.copy(isLoading = false, isPlaying = false)
                    controller = null
                }
            }
        }
        // Replay first-frame deadline: lifecycle-bound (only while the screen is RESUMED) and cancelled with
        // the replay - a new attempt token, a proven replay, Retry or leaving the screen all restart/stop it.
        // Time is read from the budget's monotonic clock, so re-arming after a pause cannot extend the total.
        LaunchedEffect(catchUp?.attempt?.token, catchUp?.proven, catchUpRetryTick, replayStartupFailed, lifecycleOwner) {
            val session = catchUp ?: return@LaunchedEffect
            if (session.proven) { startupBudget.markPlayed(); return@LaunchedEffect }
            if (replayStartupFailed) return@LaunchedEffect
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val waitMs = startupBudget.arm() ?: return@repeatOnLifecycle
                delay(waitMs)
                onCatchUpStartupTimeout()
            }
        }
        // A replay that played and then stopped moving ends as Failed + Retry (F-3: it used to sit black forever). Sampled
        // only while the screen is RESUMED, so background time is not stall time; Retry (catchUpRetryTick / proven=false),
        // a new replay or leaving it re-arms it. No network: the tick only reads the engine snapshot already on screen.
        LaunchedEffect(catchUp?.proven == true, catchUpRetryTick, lifecycleOwner) {
            replayStall.reset()
            if (catchUp?.proven != true) return@LaunchedEffect
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                replayStall.reset()
                val origin = kotlin.time.TimeSource.Monotonic.markNow()
                while (true) {
                    delay(ReplayStallPolicy.POLL_MS)
                    val now = snapshot
                    val decision = replayStall.sample(
                        origin.elapsedNow().inWholeMilliseconds,
                        ReplayStallPolicy.Sample(
                            positionMs = now.positionMs,
                            wantsToPlay = now.isPlaying || now.isLoading || source == null,
                            ended = now.isEnded,
                        ),
                    )
                    if (decision == ReplayStallPolicy.Decision.FAIL) {
                        snapshot = snapshot.copy(isLoading = false, isPlaying = false)
                        controller = null
                        replayStalled = true
                        return@repeatOnLifecycle
                    }
                }
            }
        }
        val hasError = resolveError || playbackError != null || startupFailed || reconnectGaveUp || replayRetry != null ||
            replayStartupFailed || replayStalled || replayOpenEffective is LoadStatus.Failed
        // UX191: the failure's code, and why it failed in terms the viewer can act on. Only our own fixed
        // sentence or the reason code ever leaves the policy: never the engine's text (it can carry a host).
        val baseFailureCode = when {
            resolveError -> "resolve_failed"
            startupFailed -> "startup_failed"
            reconnectGaveUp -> "reconnect_gave_up"
            replayStartupFailed || replayStalled || replayRetry != null || replayOpenEffective is LoadStatus.Failed -> "replay_failed"
            playbackError != null -> "playback_error"
            else -> null
        }
        // UX343: the device's own connectivity (the same probe Home and Details use); re-asked once per failure,
        // never on a timer, so a failed channel with no network says so instead of blaming the playlist.
        val networkStatus by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
        LaunchedEffect(hasError) { if (hasError) NetworkStatusRepository.requestRefresh(force = true) }
        // B259: the provider connection ended with this failure (the one-connection window starts now).
        LaunchedEffect(startupFailed, reconnectGaveUp) {
            if (startupFailed || reconnectGaveUp) connectionEndedAtMs = TraktPlatformClock.nowEpochMs()
        }
        val failureReason = if (hasError && !isCatchUp) {
            LiveTvFailureReasonPolicy.classify(
                baseFailureCode, playbackError ?: startupFailureMessage,
                offline = networkStatus.condition == NetworkCondition.NoInternet,
                // B259: a resolved single-use (Stalker create_link) source: the portal gave a link.
                singleUseLinkMinted = source?.singleUseLink == true,
                retriedInsideConnectionWindow = retriedInsideConnectionWindow,
            )
        } else LiveTvFailureReasonPolicy.Reason.UNKNOWN
        // F2: a TERMINAL live failure (every open retry, re-resolve and reconnect on this copy spent) switches to the
        // next copy of the channel instead of leaving the error up (SourceFailoverPolicy). Nothing left: the error stays.
        val terminalLive = !isCatchUp && (resolveError || startupFailed || reconnectGaveUp || playbackErrorSpent)
        LaunchedEffect(terminalLive, liveAttempt) {
            if (!terminalLive) return@LaunchedEffect
            val backup = failover.onTerminalFailure(
                failedContentId = currentContentId,
                offline = networkStatus.condition == NetworkCondition.NoInternet,
                replay = isCatchUp,
                playlistWide = SourceFailoverPolicy.isPlaylistWide(failureReason),
                attempt = liveAttempt,
            ) ?: return@LaunchedEffect
            currentContentId = backup.contentId
            retryTick = 0
        }
        // The "Backup · …" notice never sits over a failure: the error and Retry own the screen then.
        val backupPlaying = SourceFailoverPolicy.backupNotice(failover.backupShown(currentContentId), failing = hasError)

        fun setFullscreen(enabled: Boolean) {
            if (manualFullscreen) toggledFullscreen = enabled
            else manualOrientation = enabled
        }

        // Back in fullscreen exits fullscreen instead of leaving the screen.
        PlatformBackHandler(enabled = fullscreen) { setFullscreen(false) }
        // Immersive mode hides the system bars, so on a phone it belongs to fullscreen alone. On
        // desktop it is only a display-sleep inhibitor and docked is the normal way to watch, so
        // it stays on there whenever the screen is up — otherwise the monitor sleeps mid-channel.
        // B279: hold by watch intent. A live stall or reconnect reports isPlaying=false with no
        // spinner, and the old isPlaying||isLoading let the screen sleep mid-channel.
        val keepAwake = PlaybackKeepAwakePolicy.shouldHold(
            playIntent = true, // opening, resolving, stalled and reconnecting are all still watching
            userPaused = liveUserPaused,
            ended = false,
            error = playbackError != null || resolveError || reconnectGaveUp,
            inBackground = false,
        )
        // Android's engine holds the screen on its own view (also while docked); it ANDs this decision in.
        LaunchedEffect(controller, keepAwake) { controller?.setKeepAwakeAllowed(keepAwake) }
        if (fullscreen || !LiveTvFullscreenFollowsWindowAspect) {
            EnterImmersivePlayerMode(keepScreenAwake = keepAwake)
        }
        // Upstream split system-bar hiding out of EnterImmersivePlayerMode (a no-op on Android now);
        // fullscreen live still has to hide the bars itself.
        if (fullscreen) HidePlayerSystemBars()

        // Live TV hosts its own player surface rather than going through PlayerScreenContent, so it
        // never inherited PiP — pressing home on a live channel just backgrounded the app while
        // audio kept playing. Gated on hasVideoTrack because an IPTV lineup is full of radio
        // stations and a PiP window for one of those is a black rectangle.
        //
        // videoWidth/Height are legitimately 0 on the mpv path (reading them would touch mpv from
        // Main); buildAspectRatio treats that as "no hint" and lets the system pick, which is the
        // right degradation rather than a wrong ratio.
        val inPictureInPicture = rememberIsInPictureInPicture()
        ManagePlayerPictureInPicture(
            enabled = PlayerSettingsRepository.uiState.value.pictureInPictureEnabled,
            isPlaying = snapshot.isPlaying && snapshot.hasVideoTrack,
            videoSize = IntSize(snapshot.videoWidth, snapshot.videoHeight),
        )

        // The centred play/pause button auto-hides while playing in BOTH layouts; the docked edge
        // chrome stays. See LiveTvOverlayPolicy for why they are treated separately.
        var controlsVisible by remember { mutableStateOf(true) }
        LaunchedEffect(fullscreen) { controlsVisible = true }
        val overlay = LiveTvOverlayPolicy.evaluate(
            LiveTvOverlayPolicy.Input(
                fullscreen = fullscreen,
                isPlaying = snapshot.isPlaying,
                controlsShown = controlsVisible,
            )
        )
        var controlsTick by remember { mutableStateOf(0) }
        LaunchedEffect(overlay.autoHideScheduled, controlsTick) {
            if (overlay.autoHideScheduled) {
                delay(LiveTvOverlayPolicy.AUTO_HIDE_DELAY_MS)
                controlsVisible = false
            }
        }
        val showPlayPause = !hasError && pauseState !is LivePauseState.Preparing && pauseState !is LivePauseState.Failed &&
            !(snapshot.isLoading && !snapshot.isPlaying)

        Column(
            modifier = Modifier.fillMaxSize().then(
                // safeDrawing, not statusBars: on iOS the status-bar inset reads 0 while the bar is
                // hidden (landscape, and briefly after leaving fullscreen), which slid the docked
                // video and its back/LIVE buttons under the Dynamic Island. safeDrawing keeps the
                // cutout; on Android it equals the status-bar inset.
                if (fullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
            ),
        ) {
            // The player box keeps a STABLE position (always the Column's first child); only its size
            // modifier changes between docked and fullscreen (fill). The MPV SurfaceView is
            // therefore never detached/reattached on rotation, so the stream doesn't reload/rebuffer.
            //
            // Docked sizing differs by shape: a 16:9 box is the right dock over a portrait phone,
            // but the full width of a landscape desktop window would push the guide off-screen, so
            // there the dock is capped to a fraction of the height and the video letterboxes.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        when {
                            fullscreen -> Modifier.weight(1f)
                            wideWindow -> Modifier.height(dockedPlayerHeight)
                            else -> Modifier.aspectRatio(16f / 9f)
                        },
                    )
                    .background(Color.Black)
                    .then(
                        if (overlay.tapTogglesControls) {
                            Modifier.clickable { controlsVisible = !controlsVisible }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                LivePlayerSurface(
                    source = surfaceSource.takeUnless { startupFailed || replayStartupFailed || replayStalled },
                    isCatchUpPlayback = isCatchUp,
                    startAtLiveWindowStart = pauseSurface is LivePauseSurface.Local,
                    // B123: the live picture was hard-wired to Fit.
                    resizeMode = livePicture.resizeMode,
                    videoZoom = livePicture.zoom,
                    onControllerReady = {
                        controller = it
                        pause.attachEngine(EnginePort(it), it.livePauseCapabilities())
                        // F47/UX61: live channels get the subtitle style too (was engine defaults).
                        it.applySubtitleStyle(PlayerSettingsRepository.uiState.value.subtitleStyle)
                    },
                    onSnapshot = onLiveSnapshot@{
                        // A re-open is scheduled (retryOpenAfter / a spaced re-mint): the old attempt's trailing end is not
                        // a new failure. The engine reports the error first, then its ended snapshot, in the same hop.
                        if (!isCatchUp && LivePlaybackStartupPolicy.isStale(attemptContentId, currentContentId)) return@onLiveSnapshot
                        if (source == null && pendingRemint != null) return@onLiveSnapshot
                        snapshot = it
                        pause.onSnapshot(it.positionMs, it.isPlaying)
                        // The local buffer is not a live channel: none of the live recovery below applies to it.
                        if (pause.surface.value is LivePauseSurface.Local) return@onLiveSnapshot
                        if (!isCatchUp && startupPolicy.sample(it, elapsedMs = 0L)) {
                            // An ended open: the gate may hold it for the engine's text (iOS reports the end first;
                            // Android libmpv reports no text for a live open at all).
                            if (it.isEnded) when (val step = openFailureGate.onEndedAtOpen()) {
                                is StalkerOpenFailureGate.Step.Wait -> {
                                    step.scheduleMs?.let { ms -> openFailureGraceMs = ms }
                                    return@onLiveSnapshot
                                }
                                StalkerOpenFailureGate.Step.Switch -> { switchStalkerProfile(); return@onLiveSnapshot }
                                else -> Unit
                            }
                            startupFailed = true
                            snapshot = it.copy(isLoading = false, isPlaying = false)
                            controller = null
                            return@onLiveSnapshot
                        }
                        val session = catchUp
                        if (session != null && !session.proven) {
                            when {
                                // The attempt played: pin the winner and stop walking.
                                LivePlaybackStartupPolicy.hasStarted(it) -> {
                                    session.ladder?.onSuccess(session.attempt.token)
                                    catchUp = session.copy(proven = true)
                                }
                                // On Android a live/catch-up URL that never opens reports NO error
                                // at all — libmpv surfaces it as an immediate end-of-file. Without
                                // this the walk would sit on its first dialect forever.
                                it.isEnded -> onCatchUpFailure(playbackError)
                            }
                        }
                        // An M3U replay runs on past its programme: the decision is the policy's, the screen only acts.
                        val running = catchUp
                        if (running != null && running.continues && running.proven) {
                            when (
                                val action = M3uReplayContinuation.react(
                                    state = running.continuationState(),
                                    next = replayNext,
                                    positionMs = it.positionMs,
                                    ended = it.isEnded,
                                    nowMs = TraktPlatformClock.nowEpochMs(),
                                )
                            ) {
                                M3uReplayContinuation.Action.Stay -> Unit
                                is M3uReplayContinuation.Action.Retitle -> catchUp = running.copy(
                                    programmeTitle = action.next.title.ifBlank { running.programmeTitle },
                                    startMs = action.next.startMs,
                                    endMs = action.next.endMs,
                                )
                                is M3uReplayContinuation.Action.Restart -> {
                                    val begun = running.ladder?.restartAt(running.attempt.token, action.atMs, TraktPlatformClock.nowEpochMs())
                                    if (begun == null) {
                                        catchUpNotice = CatchUpNotice.ENDED
                                        exitCatchUp()
                                    } else {
                                        // Same reset as a re-resolve: the old stream's snapshot must not "prove" the new link.
                                        controller = null
                                        snapshot = PlayerPlaybackSnapshot()
                                        // A new link gets its own startup deadline: a stalled restart must end, not spin.
                                        startupBudget.reset()
                                        replayStartupFailed = false
                                        catchUp = running.copy(
                                            attempt = begun.attempt,
                                            streamStartMs = action.atMs,
                                            windowEndMs = begun.windowEndMs,
                                            proven = false,
                                        )
                                    }
                                }
                                M3uReplayContinuation.Action.GoLive -> exitCatchUp()
                                M3uReplayContinuation.Action.End -> {
                                    catchUpNotice = CatchUpNotice.ENDED
                                    exitCatchUp()
                                }
                            }
                        }
                        if (LivePlaybackStartupPolicy.hasStarted(it)) autoRefreshGuard.onPlayback(it.positionMs)
                        if (!isCatchUp && LivePlaybackStartupPolicy.hasStarted(it)) stalkerFallback.onFirstFrame()
                        // F61: learn the channel's quality badge from what the engine reports — free, no request.
                        // A replay is a recording of the channel, not the channel, so catch-up never writes it.
                        if (!isCatchUp) {
                            val tuned = currentContentId
                            qualityLearner.onSnapshot(
                                key = tuned,
                                started = LivePlaybackStartupPolicy.hasStarted(it),
                                nowMs = TraktPlatformClock.nowEpochMs(),
                            ) {
                                controller?.getStreamInfo()?.let { info ->
                                    StreamQualityBadges.fromStreamInfo(info.videoWidth, info.videoHeight, info.videoFrameRate)
                                }
                            }?.let { quality -> StreamQualityBadges.recordPlayed(tuned, quality) }
                        }
                        if (!playbackStartRecorded.value && LivePlaybackStartupPolicy.hasStarted(it)) {
                            playbackStartRecorded.value = true
                            com.nuvio.app.core.telemetry.api.TelemetryAccess.current().recordPlayback(
                                com.nuvio.app.core.telemetry.api.PlaybackSignal.Ttff(
                                    kind = com.nuvio.app.core.telemetry.api.PlaybackKind.LIVE,
                                    engine = com.nuvio.app.core.telemetry.api.PlaybackEngine.fromLabel(controller?.getStreamInfo()?.playerEngine),
                                    ms = ttffMark.elapsedNow().inWholeMilliseconds,
                                ),
                            )
                            Breadcrumbs.playbackStarted(
                                kind = "live",
                                engine = controller?.getStreamInfo()?.playerEngine?.lowercase() ?: "unknown",
                                surface = LIVE_FREEZE_SURFACE_DOCKED,
                                container = LivePlaybackFreezeReporter.streamContainerOf(source?.url),
                                nowMs = TraktPlatformClock.nowEpochMs(),
                            )
                        }
                        // The watchdog reports a fault when a live stream ENDS, because a live
                        // channel has no end. A recording ending is the recording finishing, so
                        // armed against a replay it would report a freeze on every successful
                        // catch-up and spend a provider connection re-minting a working URL.
                        if (CatchUpPlayback.armsFreezeWatchdog(replayOnScreen())) {
                            decodeHealthReporter.onLiveSnapshot(
                                snapshot = it,
                                streamInfo = { controller?.getStreamInfo() },
                                streamUrl = source?.url,
                                contentId = currentContentId,
                                surface = LIVE_FREEZE_SURFACE_DOCKED,
                            )
                            freezeReporter.onLiveSnapshot(
                                snapshot = it,
                                engine = { controller?.getStreamInfo()?.playerEngine },
                                streamUrl = source?.url,
                                contentId = currentContentId,
                                surface = LIVE_FREEZE_SURFACE_DOCKED,
                                reconnector = freezeReconnector,
                                // Re-resolve rather than controller.retry(): live links carry
                                // expiring tokens, so replaying the same URL can reconnect to a
                                // link the provider has already invalidated.
                                reconnect = { spacedAutomaticReMint(mint = reResolve) },
                                streamShape = { decodeHealthShape(controller?.getStreamInfo(), source?.url) },
                                // Video-only freeze: the stream is still delivering audio, so reset
                                // the decoder before spending a live link on a re-resolve.
                                resetVideo = { controller?.resetVideoPipeline() == true },
                                // Ladder exhausted: show the error pill with Retry, not a black frame.
                                onGaveUp = { reconnectGaveUp = true },
                            )
                        }
                    },
                    onError = PlayerSurfaceErrors@{ message ->
                        // Only the reason code is kept (the text can carry a host): it words the reconnect line.
                        if (message != null) freezeReconnector.noteFailure(message)
                        if (message != null && !isCatchUp && startupPolicy.sampleError()) {
                            // ExoPlayer reports a failed open as IDLE, not ENDED. Keep it out
                            // of the mid-playback token-refresh path just like mpv END_FILE.
                            if (openFailureGate.onErrorText(message) == StalkerOpenFailureGate.Step.Switch) {
                                switchStalkerProfile()
                                return@PlayerSurfaceErrors
                            }
                            // S7c / B298: an unreadable `.m3u8` tries its `.ts` form once before any reconnect.
                            if (tryFormatStep(message, openFailedWithoutText = false)) return@PlayerSurfaceErrors
                            // A 5xx / unreachable open gets the bounded reconnect a mid-stream drop gets.
                            freezeReconnector.onOpenFailed(message)?.let { delayMs ->
                                retryOpenAfter(delayMs)
                                return@PlayerSurfaceErrors
                            }
                            startupFailureMessage = message
                            startupFailed = true
                            snapshot = snapshot.copy(isLoading = false, isPlaying = false)
                            controller = null
                        } else {
                            playbackError = message
                            if (message != null) onCatchUpFailure(message)
                        }
                    },
                )

                if (LiveTvErrorFramePolicy.coverVideo(resolveError || startupFailed || replayStartupFailed || replayStalled, playbackError != null)) {
                    Box(Modifier.fillMaxSize().background(Color.Black))
                }
                // Loading / error indicators (both orientations).
                val replayReason: String? = when {
                    replayFailure == StalkerReplayFailure.SESSION_LIMIT -> stringResource(Res.string.compose_livetv_catchup_stalker_limit)
                    replayFailure == StalkerReplayFailure.NOTHING_TO_PLAY -> stringResource(Res.string.compose_livetv_catchup_stalker_nothing)
                    replayFailure == StalkerReplayFailure.LINK_FAULT -> stringResource(Res.string.compose_livetv_catchup_stalker_fault)
                    replayFailure == StalkerReplayFailure.PLAYBACK_ERROR -> stringResource(Res.string.compose_livetv_catchup_stalker_playback)
                    replayStalled -> stringResource(Res.string.compose_livetv_catchup_stalled)
                    replayStartupFailed || replayFailure == StalkerReplayFailure.NO_ANSWER ||
                        replayFailure == StalkerReplayFailure.STARTUP_HANG ||
                        (replayOpenEffective as? LoadStatus.Failed)?.timedOut == true -> stringResource(Res.string.compose_livetv_catchup_no_answer)
                    else -> null
                }
                // UX281 / DR-65: one sentence shape, "Couldn't open 'title'. reason." (what failed, then why).
                val replayFailureMessage = ReplayOpenPolicy.failureLine(replayReason, replayOpenTitle) { title, reason ->
                    stringResource(Res.string.compose_livetv_catchup_open_failed, title, reason)
                }
                when {
                    // UX277: the fresh link is being minted - say so (the pill is hidden until the attempt ends).
                    replayOpenEffective is LoadStatus.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
                        ) {
                            NuvioLoadingIndicator(color = colors.accent)
                            Text(
                                text = stringResource(Res.string.compose_livetv_replay_opening),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                    hasError -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        ErrorPill(
                            colors.danger, onRetry.takeIf { ReplayOpenPolicy.offersRetry(replayFailure) },
                            reason = liveFailureReasonText(failureReason),
                            failureCode = LiveTvFailureReasonPolicy.telemetryCode(baseFailureCode, failureReason),
                            message = replayFailureMessage,
                        )
                    }
                    pauseState is LivePauseState.Preparing || pauseState is LivePauseState.Failed ->
                        LivePauseStatus(
                            state = pauseState,
                            colors = colors,
                            onRetry = pause::retry,
                            onGoLive = pause::goLive,
                            modifier = Modifier.fillMaxSize(),
                        )
                    // The reconnect ladder is running: say which attempt and why, not just a spinner. Never over a
                    // picture that is moving (UX396 / UX326): the ladder's status can trail the first good frame.
                    reconnectStatus != null && !isCatchUp && liveStall != LiveStallIndicator.PLAYING -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
                        ) {
                            NuvioLoadingIndicator(color = colors.accent)
                            reconnectStatus?.let { LiveReconnectStatusLine(it) }
                        }
                    }
                    // B315: a picture that stopped moving shows a spinner within LiveStallWatch.INDICATOR_AFTER_MS,
                    // whatever the engine's own flags say (mpv and Media3 can both sit "playing" on a frozen frame).
                    (snapshot.isLoading && !snapshot.isPlaying) || (liveStall == LiveStallIndicator.STALLED && !isCatchUp) ->
                        Box(Modifier.fillMaxSize(), Alignment.Center) { NuvioLoadingIndicator(color = colors.accent) }
                }

                if (fullscreen && !isCatchUp) {
                    // F28: the regular player's controls with the live keep/drop list.
                    LiveFullscreenControls(
                        visible = overlay.chromeVisible,
                        title = currentTitle,
                        programmeTitle = nowNext.now?.title,
                        snapshot = snapshot.copy(isPlaying = pausePlaying),
                        controller = controller,
                        resizeMode = livePicture.resizeMode,
                        zoom = livePicture.zoom,
                        channelCount = channels.size,
                        onStreamInfoClick = ::openStreamInfo,
                        onPlayPause = onPlayPause,
                        onPreviousChannel = { zapBy(-1) },
                        onNextChannel = { zapBy(+1) },
                        onAspect = { changePicture(LiveFullscreenControlsPolicy.nextAspect(livePicture)); controlsTick++ },
                        onZoomChanged = { changePicture(livePicture.copy(zoom = it)) },
                        onBack = { setFullscreen(false) },
                        onInteraction = { controlsTick++ },
                        pauseState = pauseState,
                        onSeekInWindow = pause::seekInWindow,
                        onGoLive = pause::goLive,
                        onOpenGame = openGame,
                        playbackSpeed = effectiveSpeed,
                        onSpeedClick = onSpeedClick,
                        audioDelayMs = liveAudioDelayMs,
                        onAudioDelayChanged = onAudioDelayChanged,
                    )
                } else if (fullscreen) {
                    FullscreenControls(
                        visible = overlay.chromeVisible,
                        title = catchUp?.programmeTitle ?: currentTitle,
                        isPlaying = snapshot.isPlaying,
                        showPlayPause = showPlayPause,
                        danger = colors.danger,
                        accent = colors.accent,
                        isCatchUp = isCatchUp,
                        onPlayPause = onPlayPause,
                        onExitFullscreen = { setFullscreen(false) },
                        onBack = onBack,
                        playbackSpeed = effectiveSpeed,
                        onSpeedClick = onSpeedClick,
                    )
                } else {
                    DockedPlayerOverlay(
                        isPlaying = pausePlaying,
                        showPlayPause = showPlayPause && overlay.centreControlVisible,
                        danger = colors.danger,
                        accent = colors.accent,
                        isCatchUp = isCatchUp,
                        badge = LiveTvFailureReasonPolicy.badge(
                            failed = hasError,
                            sourceReady = source != null,
                            loading = snapshot.isLoading,
                            playing = snapshot.isPlaying,
                            timeShifted = shiftedPause != null,
                        ),
                        behindLiveMs = shiftedPause?.behindLiveMs,
                        onGoLive = pause::goLive,
                        onPlayPause = onPlayPause,
                        onEnterFullscreen = { setFullscreen(true) },
                        onStreamInfo = ::openStreamInfo,
                        onOpenGame = openGame,
                        onBack = if (isCatchUp) ::exitCatchUp else onBack,
                    )
                }

                // Upstream's stream-info overlay, opened from Info in the docked overlay or the fullscreen
                // controls; hidden in PiP, where it would cover the picture it describes.
                val streamInfoHeader = LiveStreamInfoPolicy.header(currentTitle, nowNext.now?.title, catchUp?.programmeTitle)
                StreamInfoOverlay(
                    visible = showStreamInfo && !inPictureInPicture,
                    addonName = streamInfoHeader.sourceName,
                    addonLogo = currentLogo,
                    streamName = streamInfoHeader.streamName,
                    streamDescription = null,
                    playbackEngine = controller?.playbackEngine,
                    serverPlayback = null,
                    mediaInfo = streamMediaInfo,
                    audioTrack = null,
                    subtitleTrack = null,
                    addonSubtitle = null,
                    onDismiss = { showStreamInfo = false },
                )

                // The replay's own transport, docked below the chrome. A live channel has no
                // finite timeline and gets nothing here — which is what this screen has always
                // shown.
                // The rewind scrub while time-shifted; fullscreen draws it inside the player controls instead.
                if (!fullscreen && shiftedPause != null) {
                    LivePauseDockedTransport(
                        state = shiftedPause,
                        colors = colors,
                        onSeek = pause::seekInWindow,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
                // F2: fullscreen hides the guide, so the backup notice rides on the picture there.
                if (fullscreen && backupPlaying != null) {
                    LiveSourcesChip(
                        copyCount = channelCopies.size, backupPlaylist = backupPlaying.playlistName,
                        onClick = { showSources = true },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = NuvioTokens.Space.s12),
                    )
                }
                catchUp?.let { session ->
                    CatchUpScrubBar(
                        session = session,
                        snapshot = snapshot,
                        streamUrl = source?.url,
                        nowMs = nowMs,
                        colors = colors,
                        onSeek = { controller?.seekTo(it) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }

            if (!fullscreen) {
                catchUpNotice?.let { notice ->
                    CatchUpNoticeBar(notice = notice, colors = colors, onDismiss = { catchUpNotice = null })
                }
                NowBar(logo = currentLogo, title = currentTitle, nowNext = nowNext, nowMs = nowMs, colors = colors)
                // F1/F2: "Sources · N" for a channel with copies, "Backup · <playlist>" after a failover.
                LiveSourcesChip(
                    copyCount = channelCopies.size, backupPlaylist = backupPlaying?.playlistName,
                    onClick = { showSources = true },
                    modifier = Modifier.padding(start = NuvioTokens.Space.s12, top = NuvioTokens.Space.s6),
                )
                GuideSearchField(
                    query = guideQuery,
                    onQueryChange = { guideQuery = it },
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s6),
                )
                LiveListOptionsBar(
                    prefs = listPrefs,
                    activeFilters = activeListFilters,
                    onOpen = { showListOptions = true },
                    onRemoveFilter = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository::toggleQuickFilter,
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s4),
                )
                val searchTab = pickedSearchTab ?: defaultGuideSearchTab(shownChannels.size)
                if (guideQuery.isNotBlank()) {
                    GuideSearchTabs(
                        channelCount = shownChannels.size,
                        showState = showSearchState,
                        selected = searchTab,
                        onSelect = { pickedSearchTab = it },
                        modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12),
                    )
                }
                if (guideQuery.isNotBlank() && searchTab == GuideSearchTab.SHOWS) {
                    GuideShowResults(
                        state = showSearchState,
                        nowMs = nowMs,
                        reminderIds = reminderIds,
                        onAction = { airing, action -> onShowAction(airing, action) },
                        onRetry = showSearch::retry,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        notificationsBlocked = remindersBlocked,
                        onOpenNotificationSettings = com.nuvio.app.features.notifications.ProgrammeReminders::openNotificationSettings,
                    )
                } else if (LiveGuideColumnPolicy.show(BoundedLoad.effectiveAt(guideLoad, nowMs), channels.size) == LiveGuideColumnPolicy.Show.FAILED) {
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(NuvioTokens.Space.s12),
                        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
                    ) {
                        Text(stringResource(Res.string.compose_iptv_hub_error_title), color = colors.textPrimary)
                        Text(stringResource(Res.string.compose_iptv_hub_error_message), color = colors.textSecondary)
                        Chip(label = stringResource(Res.string.action_retry), selected = false, onClick = { guideAttempt++ })
                    }
                } else if (LiveGuideColumnPolicy.show(BoundedLoad.effectiveAt(guideLoad, nowMs), channels.size) == LiveGuideColumnPolicy.Show.LOADING) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { NuvioLoadingIndicator(color = colors.accent) }
                } else if (
                    com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.emptyBecauseFiltered(channels.size, filteredChannels.size, activeListFilters)
                ) {
                    LiveListFilteredEmpty(
                        onClear = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository::clearQuickFilters,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                } else if (guideQuery.isNotBlank() && shownChannels.isEmpty()) {
                    Text(
                        text = stringResource(Res.string.compose_livetv_search_no_match, guideQuery.trim()),
                        color = colors.textSecondary,
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(NuvioTokens.Space.s12),
                    )
                } else LiveGuideGrid(
                    channels = shownChannels,
                    currentContentId = rowContentId,
                    nowMs = nowMs,
                    windowStartMs = guideAnchorMs,
                    // Travel floor = the deepest window any visible channel declares; each cell
                    // judges replayability against its own channel's window. 0 (panel silent)
                    // stays permissive: `tv_archive` is the real flag.
                    catchUpDays = channels.maxOfOrNull { it.catchUpDays } ?: 0,
                    programmesOf = { programmes[it] },
                    historyStripOf = { id ->
                        val key = "$id@$guideAnchorMs"
                        GuideHistoryStripPolicy.strip(
                            travelling = GuideTimeTravel.isTravelling(guideAnchorMs, nowMs),
                            hasProgrammes = !programmes[id].isNullOrEmpty(),
                            fetch = historyFetches[key],
                            read = historyReads[key],
                            nowMs = nowMs,
                        )
                    },
                    onRetryHistory = retryHistory,
                    onNeedProgrammes = { window ->
                        lastGuideWindow = window
                        onNeedProgrammes(window)
                    },
                    onSelectChannel = ::switchTo,
                    // UX36: long-press opens Favourite / Hide (it used to hide instantly, silently).
                    onLongPressChannel = { ch -> channelMenu = ch },
                    onProgrammeAction = ::onProgrammeAction,
                    onTravel = { guideAnchorMs = it },
                    recordedStarts = recordedStarts,
                    // Press-and-hold any programme: its sheet (Record, Record series, plus Start over / Watch where they apply).
                    onProgrammeLongPress = if (recordingController != null) {
                        { ch, programme, action -> sheetTarget = ProgrammeSheetTarget(ch, programme, action) }
                    } else null,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }

        channelMenu?.let { ch ->
            com.nuvio.app.features.iptv.IptvLiveChannelMenu(
                channel = com.nuvio.app.core.ui.LiveRecentActionTarget(contentId = ch.contentId, name = ch.name, logo = ch.logo),
                hideTarget = com.nuvio.app.features.iptv.overlay.IptvChannelQuickActionsPolicy.hideTarget(
                    ch.entityId, com.nuvio.app.features.iptv.XtreamItemRegistry.parseId(ch.contentId)?.accountId,
                ),
                onToggleFavorite = { onFavoriteChannel(ch.contentId) },
                onDismiss = { channelMenu = null },
                playingContentId = currentContentId,
                // F03: a pinned channel moves within the pinned ones (synced overlay positions).
                // F32: with the Custom sort, any channel moves within its category.
                onMoveEarlier = LiveGuidePinnedMoves.move(channels, overlaySnapshot.channels, ch, -1)
                    ?: LiveGuideCustomMoves.move(channels, overlaySnapshot.channels, listPrefs.channelSort, ch, -1),
                onMoveLater = LiveGuidePinnedMoves.move(channels, overlaySnapshot.channels, ch, +1)
                    ?: LiveGuideCustomMoves.move(channels, overlaySnapshot.channels, listPrefs.channelSort, ch, +1),
            )
        }
        if (showListOptions) {
            LiveListOptionsSheet(
                prefs = listPrefs,
                offeredFilters = com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.offeredFilters(
                    guideKnown = guideCovered != null,
                    anyCatchUp = channels.any { it.hasArchive },
                ),
                onChannelSort = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository::setChannelSort,
                onCategorySort = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository::setCategorySort,
                onToggleFilter = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository::toggleQuickFilter,
                onDismiss = { showListOptions = false },
            )
        }
        if (showSources) {
            LiveChannelSourcesSheet(
                channelName = channels.firstOrNull { it.contentId == rowContentId }?.name ?: currentTitle,
                copies = channelCopies,
                playingContentId = currentContentId,
                onPick = ::pickSource,
                onDismiss = { showSources = false },
            )
        }
        // F14: the "Choose guide channel" dialog outlives the menu that opened it.
        com.nuvio.app.features.iptv.epg.GuideChannelPickerHost()

        sheetTarget?.let { target ->
            ProgrammeSheet(
                target = target,
                nowMs = nowMs,
                onDismiss = { sheetTarget = null },
                onStartOver = { startCatchUp(target.channel, target.programme) },
                onWatchLive = {
                    sheetTarget = null
                    switchTo(target.channel)
                },
                recordSection = if (recordings != null && recordingController != null) {
                    { description ->
                        ProgrammeRecordSection(
                            channel = target.channel,
                            programme = target.programme,
                            description = description,
                            shownProgrammes = programmes[target.channel.contentId].orEmpty(),
                            nowMs = nowMs,
                            port = recordings,
                            controller = recordingController,
                            onViewRecordings = {
                                sheetTarget = null
                                onOpenRecordings()
                            },
                            remind = { modifier ->
                                ProgrammeRemindButton(target.channel, target.programme, nowMs, modifier)
                            },
                        )
                    }
                } else null,
            )
        }

        // S1b: the game page over the player (the channel keeps playing underneath; Back returns to it).
        val panelKey = gamePanelKey
        if (panelKey != null && liveGamePanel != null) {
            liveGamePanel.Panel(
                gameKey = panelKey,
                onClose = { gamePanelKey = null },
                onPlayChannel = { id -> channels.firstOrNull { it.contentId == id }?.let(::switchTo) },
            )
        }
    }
}

/** F01: the guide's channel search box (the shared input field, with a clear button once typed in). */
@Composable
private fun GuideSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    com.nuvio.app.core.ui.NuvioInputField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = stringResource(Res.string.compose_livetv_search_channels_and_shows),
        modifier = modifier,
        trailingContent = if (query.isEmpty()) null else {
            {
                com.nuvio.app.core.ui.NuvioIconActionButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(Res.string.compose_search_clear),
                    onClick = { onQueryChange("") },
                )
            }
        },
    )
}

/** now + next titles for the current channel, for the docked now-bar. */
private fun nowNextOf(list: List<XtreamProgram>?, nowMs: Long): GuideNowNext =
    GuideNowNextPolicy.select(list.orEmpty(), nowMs)

@Composable
private fun NowBar(
    logo: String?,
    title: String,
    nowNext: GuideNowNext,
    nowMs: Long,
    colors: com.nuvio.app.core.ui.NuvioColorTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(NuvioTokens.Radius.sm))
                .background(colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            if (!logo.isNullOrBlank()) {
                AsyncImage(
                    model = logo,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize().padding(3.dp),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = nowNext.now?.title ?: title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val nextLabel = nowNext.next?.let { stringResource(Res.string.compose_iptv_hub_epg_next, it.title) }
            val timeLabel = nowNext.now?.let { "${liveClockLabel(it.startMs)} – ${liveClockLabel(it.endMs)}" }
            val subtitle = listOfNotNull(timeLabel, nextLabel).joinToString("   ")
                .ifBlank { stringResource(Res.string.compose_livetv_no_programme_info) }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Portrait overlay: back + LIVE (or CATCH-UP) + fullscreen button on top, play/pause centered. */
@Composable
private fun DockedPlayerOverlay(
    isPlaying: Boolean,
    showPlayPause: Boolean,
    danger: Color,
    accent: Color,
    isCatchUp: Boolean,
    badge: LiveTvFailureReasonPolicy.Badge,
    behindLiveMs: Long?,
    onGoLive: () -> Unit,
    onPlayPause: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onStreamInfo: () -> Unit,
    /** S1b: opens the game page for the game this channel is showing; null = no confident game, no control. */
    onOpenGame: (() -> Unit)?,
    onBack: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NuvioTokens.Space.s8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverlayIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Res.string.action_back), onBack)
            Spacer(Modifier.width(NuvioTokens.Space.s8))
            if (isCatchUp) CatchUpBadge(accent) else when (badge) {
                LiveTvFailureReasonPolicy.Badge.LIVE -> LiveBadge(danger, behindLiveMs, onGoLive)
                LiveTvFailureReasonPolicy.Badge.CONNECTING -> ConnectingBadge()
                LiveTvFailureReasonPolicy.Badge.NONE -> Unit
            }
            Spacer(Modifier.weight(1f))
            if (onOpenGame != null) {
                LiveGameChip(onOpenGame)
                Spacer(Modifier.width(NuvioTokens.Space.s8))
            }
            OverlayIconButton(Icons.Rounded.Info, stringResource(Res.string.cd_stream_info), onStreamInfo)
            Spacer(Modifier.width(NuvioTokens.Space.s8))
            OverlayIconButton(Icons.Filled.Fullscreen, stringResource(Res.string.compose_livetv_fullscreen), onEnterFullscreen)
        }
        if (showPlayPause) {
            OverlayIconButton(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                stringResource(Res.string.compose_livetv_play_pause),
                onPlayPause,
                big = true,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

/** Landscape overlay (fades in/out): back + LIVE + title on top, play/pause centered, minimise bottom-right. */
@Composable
private fun FullscreenControls(
    visible: Boolean,
    title: String,
    isPlaying: Boolean,
    showPlayPause: Boolean,
    danger: Color,
    accent: Color,
    isCatchUp: Boolean,
    onPlayPause: () -> Unit,
    onExitFullscreen: () -> Unit,
    onBack: () -> Unit,
    /** F58: a catch-up replay's speed; null hides the control. */
    playbackSpeed: Float = LivePlaybackSpeedPolicy.NORMAL,
    onSpeedClick: (() -> Unit)? = null,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(NuvioTokens.Space.s12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverlayIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Res.string.action_back), onBack)
            Spacer(Modifier.width(NuvioTokens.Space.s12))
            if (isCatchUp) CatchUpBadge(accent) else LiveBadge(danger)
            Spacer(Modifier.width(NuvioTokens.Space.s12))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showPlayPause) {
            OverlayIconButton(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                stringResource(Res.string.compose_livetv_play_pause),
                onPlayPause,
                big = true,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(NuvioTokens.Space.s16),
        ) {
            if (onSpeedClick != null) {
                LiveSpeedChip(playbackSpeed, onSpeedClick)
                Spacer(Modifier.width(NuvioTokens.Space.s12))
            }
            OverlayIconButton(Icons.Filled.FullscreenExit, stringResource(Res.string.compose_livetv_exit_fullscreen), onExitFullscreen)
        }
    }
    }
}

// ---------------------------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------------------------

@Composable
private fun LivePlayerSurface(
    source: LiveChannelSource?,
    isCatchUpPlayback: Boolean,
    startAtLiveWindowStart: Boolean = false,
    resizeMode: PlayerResizeMode = PlayerResizeMode.Fit,
    videoZoom: VideoZoom = VideoZoom.IDENTITY,
    onControllerReady: (PlayerEngineController) -> Unit,
    onSnapshot: (PlayerPlaybackSnapshot) -> Unit,
    onError: (String?) -> Unit,
) {
    val current = source ?: return
    // Key by url so a channel switch cleanly re-initialises the engine.
    androidx.compose.runtime.key(current.url) {
        PlatformPlayerSurface(
            sourceUrl = current.url,
            sourceHeaders = current.headers,
            // B259: the Stalker portal's Cookie/Bearer/Referer/Origin; only Android Media3 sends them (hop-scoped).
            originBoundHeaders = current.originBoundHeaders,
            // A replay stays streamType "live": the archive arrives down the same pipe and the
            // Android engine selection depends on it. What makes it different is the flag beside
            // it, which every live-only behaviour reads.
            streamType = "live",
            isCatchUpPlayback = isCatchUpPlayback,
            // A Stalker create_link is spent after its first open: no in-engine re-open after a drop.
            // A live source's flag is set by its own resolve; a replay's by how it was minted (a Stalker archive link).
            singleUseLink = current.singleUseLink,
            playbackSurface = com.nuvio.app.features.player.LIVE_FREEZE_SURFACE_DOCKED,
            modifier = Modifier.fillMaxSize(),
            // The local pause buffer is prepared paused at the start of its window (the controller plays it).
            playWhenReady = !startAtLiveWindowStart,
            startAtLiveWindowStart = startAtLiveWindowStart,
            resizeMode = resizeMode,
            videoZoom = videoZoom,
            useNativeController = false,
            onControllerReady = onControllerReady,
            onSnapshot = onSnapshot,
            onError = onError,
        )
    }
}

/**
 * The LIVE chip. While time-shifted ([behindLiveMs] set and past the live slack) it reads "-mm:ss - LIVE" and a tap
 * goes live ([onGoLive]); otherwise it is the plain badge.
 */
@Composable
internal fun LiveBadge(danger: Color, behindLiveMs: Long? = null, onGoLive: (() -> Unit)? = null) {
    val shifted = behindLiveMs != null && behindLiveMs > LivePauseUiText.AT_LIVE_MS
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(NuvioTokens.Radius.xs))
            .background(danger)
            .then(if (shifted && onGoLive != null) Modifier.clickable(onClick = onGoLive) else Modifier)
            .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color.White))
        Text(
            text = (if (shifted) LivePauseUiText.behind(behindLiveMs ?: 0L) + " \u00B7 " else "") +
                stringResource(Res.string.compose_livetv_live_badge),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** UX344: the neutral stand-in for LIVE until the channel actually plays. */
@Composable
private fun ConnectingBadge() {
    Text(
        text = stringResource(Res.string.compose_livetv_connecting_badge),
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(NuvioTokens.Radius.xs))
            .background(Color.White.copy(alpha = 0.22f))
            .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s2),
    )
}

@Composable
private fun liveFailureReasonText(reason: LiveTvFailureReasonPolicy.Reason): String? = when (reason) {
    LiveTvFailureReasonPolicy.Reason.PROVIDER_REFUSED -> stringResource(Res.string.compose_livetv_error_reason_refused)
    LiveTvFailureReasonPolicy.Reason.PROVIDER_FIREWALL -> stringResource(Res.string.player_error_stream_provider_firewall)
    LiveTvFailureReasonPolicy.Reason.TOO_MANY_CONNECTIONS -> stringResource(Res.string.compose_livetv_error_reason_connections)
    LiveTvFailureReasonPolicy.Reason.PROVIDER_DOWN -> stringResource(Res.string.compose_livetv_error_reason_provider_down)
    LiveTvFailureReasonPolicy.Reason.LINK_UNAVAILABLE -> stringResource(Res.string.compose_livetv_error_reason_link)
    LiveTvFailureReasonPolicy.Reason.NETWORK -> stringResource(Res.string.compose_livetv_error_reason_network)
    LiveTvFailureReasonPolicy.Reason.OFFLINE -> stringResource(Res.string.compose_livetv_error_reason_offline)
    LiveTvFailureReasonPolicy.Reason.UNSUPPORTED -> stringResource(Res.string.compose_livetv_error_reason_unsupported)
    LiveTvFailureReasonPolicy.Reason.NOT_STARTED -> stringResource(Res.string.compose_livetv_error_reason_not_started)
    LiveTvFailureReasonPolicy.Reason.PROVIDER_NO_DATA -> stringResource(Res.string.compose_livetv_error_reason_provider_no_data)
    LiveTvFailureReasonPolicy.Reason.CONNECTION_HELD -> stringResource(Res.string.compose_livetv_error_reason_connection_held)
    LiveTvFailureReasonPolicy.Reason.UNKNOWN -> null
}

@Composable
private fun ErrorPill(danger: Color, onRetry: (() -> Unit)?, message: String? = null, failureCode: String? = null, reason: String? = null) {
    val sender = rememberReportSender()
    Row(
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Retry stays the primary action and keeps its place first; Send report is the quieter second pill.
        // Weighted (not filled) so a wrapping reason line shrinks this pill instead of pushing Send report off the dock.
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(NuvioTokens.Radius.md))
                .background(Color.Black.copy(alpha = 0.6f))
                // No Retry (null) = the message stands alone: nothing to press (DR-65, "no recording").
                .then(if (onRetry != null) Modifier.clickable(onClick = onRetry) else Modifier)
                .padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s10),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            if (onRetry != null) Icon(Icons.Filled.Refresh, contentDescription = null, tint = danger)
            Column {
                Text(
                    // A replay that never started explains itself; every other failure keeps the short tap-to-retry line.
                    text = message ?: stringResource(Res.string.compose_livetv_error_tap_retry),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                )
                // UX191: why, when the failure says so (a provider refusal is not an app bug).
                if (message == null && reason != null) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(NuvioTokens.Radius.md))
                .background(Color.Black.copy(alpha = 0.4f))
                .clickable(enabled = !sender.sending) {
                    // One press sends: the category is inferred from the failure, there is no picker here.
                    sender.send(
                        ReportCategoryInference.fromFailureCode(failureCode),
                        ReportSurface.LIVE,
                        ReportContext(failureCode = failureCode),
                    )
                }
                .padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s10),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.report_send),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.8f),
            )
        }
    }
}

/** F58: the replay's speed, as the regular player's pill label ("1.25x"); tap cycles LivePlaybackSpeedPolicy.SPEEDS. */
@Composable
private fun LiveSpeedChip(speed: Float, onClick: () -> Unit) {
    val description = stringResource(Res.string.compose_player_speed)
    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s12),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = formatPlaybackSpeedLabel(speed),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun OverlayIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    big: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(if (big) 64.dp else 40.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(if (big) 36.dp else 22.dp),
        )
    }
}

/** How long to let mpv measure a bitrate before reading the stream info. */

// ---------------------------------------------------------------------------------------------
// Catch-up
// ---------------------------------------------------------------------------------------------

/** The programme whose sheet is open — only ever a START_OVER, the one state with two answers. */
private data class ProgrammeSheetTarget(
    val channel: LiveGuideChannel,
    val programme: XtreamProgram,
    /** What the cell would do on a tap: decides which watch buttons the sheet shows beside Record. */
    val action: XtreamCatchUp.ProgrammeAction,
)

/**
 * Why a replay didn't happen. Both are things the VIEWER can act on, which is the whole reason
 * they aren't a generic playback error: "catch-up is broken" sends people to Discord blaming the
 * app for a provider's missing recording or their own subscription's connection cap.
 */
private enum class CatchUpNotice { NO_RECORDING, SESSION_LIMIT, ENDED }

@Composable
private fun CatchUpBadge(accent: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(NuvioTokens.Radius.xs))
            .background(accent)
            .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        Icon(
            imageVector = Icons.Filled.Replay,
            contentDescription = null,
            tint = Color.Black,
            modifier = Modifier.size(10.dp),
        )
        Text(
            text = stringResource(Res.string.compose_livetv_catchup_badge),
            style = MaterialTheme.typography.labelSmall,
            color = Color.Black,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * The replay transport.
 *
 * Whether the viewer gets a draggable handle is the PROVIDER's call, not ours: a panel answering
 * `.m3u8` sends a playlist with every segment's duration and it scrubs; one answering `.ts` sends
 * a progressive stream with no duration and it does not. Same programme, same app. So the
 * unseekable case draws a flat bar and says why, rather than a handle that ignores drags — an
 * absent control reads as a provider fact, a dead one reads as a broken app.
 */
@Composable
private fun CatchUpScrubBar(
    session: CatchUpSession,
    snapshot: PlayerPlaybackSnapshot,
    streamUrl: String?,
    nowMs: Long,
    colors: com.nuvio.app.core.ui.NuvioColorTokens,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val seekable = CatchUpPlayback.isSeekable(streamUrl, singleUse = session.singleUse)
    // The programme's own length is the timeline, not the engine's reported duration: a timeshift
    // stream frequently reports nothing, or the whole remaining archive.
    val durationMs = (session.endMs - session.startMs).coerceAtLeast(1L)
    val maxSeekMs = CatchUpPlayback.maxSeekPositionMs(session.startMs, session.endMs, nowMs)
    var scrubbingMs by remember(session.attempt.token) { mutableStateOf<Long?>(null) }
    // The player counts from where the LINK starts; a continuing replay's programme starts later than that.
    val originMs = session.programmeOffsetMs
    val positionMs = scrubbingMs ?: (snapshot.positionMs - originMs).coerceIn(0L, durationMs)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s6),
    ) {
        if (seekable) {
            Slider(
                value = positionMs.toFloat(),
                onValueChange = { scrubbingMs = it.toLong().coerceIn(0L, maxSeekMs) },
                onValueChangeFinished = {
                    scrubbingMs?.let { onSeek((it + originMs).coerceAtLeast(0L)) }
                    scrubbingMs = null
                },
                // The right edge stops short of live: the segments either side of it have not been
                // written yet, so a seek there asks the panel for something that does not exist.
                valueRange = 0f..durationMs.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = colors.accent,
                    activeTrackColor = colors.accent,
                    inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                ),
                modifier = Modifier.fillMaxWidth().height(20.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(NuvioTokens.Radius.full))
                    .background(Color.White.copy(alpha = 0.16f)),
            )
            Spacer(Modifier.height(NuvioTokens.Space.s4))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = liveClockLabel(session.startMs + positionMs),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.85f),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (seekable) {
                    liveClockLabel(session.endMs)
                } else {
                    stringResource(Res.string.compose_livetv_catchup_no_scrub)
                },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Says something TRUE when a replay doesn't happen, and gets out of the way on a tap. */
@Composable
private fun CatchUpNoticeBar(
    notice: CatchUpNotice,
    colors: com.nuvio.app.core.ui.NuvioColorTokens,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.danger.copy(alpha = 0.14f))
            .clickable(onClick = onDismiss)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when (notice) {
                CatchUpNotice.NO_RECORDING -> stringResource(Res.string.compose_livetv_catchup_no_recording)
                CatchUpNotice.SESSION_LIMIT -> stringResource(Res.string.compose_livetv_catchup_session_limit)
                CatchUpNotice.ENDED -> stringResource(Res.string.compose_livetv_catchup_ended)
            },
            style = MaterialTheme.typography.labelMedium,
            color = colors.textPrimary,
        )
    }
}

/**
 * The programme sheet, shown for exactly one state: a programme airing NOW on a channel that keeps
 * an archive, where "restart this" and "join it live" are both reasonable and neither is the
 * obvious default. Every other state has one destination and plays on a single press.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProgrammeSheet(
    target: ProgrammeSheetTarget,
    nowMs: Long,
    onDismiss: () -> Unit,
    onStartOver: () -> Unit,
    onWatchLive: () -> Unit,
    /** The Record / Record series part (null where recordings do not exist); gets the full synopsis. */
    recordSection: (@Composable (description: String) -> Unit)? = null,
) {
    val colors = MaterialTheme.nuvio.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The guide's rows carry a description truncated in SQL; the sheet is the ONE place the whole
    // synopsis is read, and it is read lazily so a feed's 4 KB blurbs never sit in the guide page.
    var fullDescription by remember(target.programme.startMs) { mutableStateOf(target.programme.description) }
    LaunchedEffect(target.channel.contentId, target.programme.startMs) {
        LiveTvData.programmeDescription(target.channel.contentId, target.programme.startMs)
            ?.takeIf { it.isNotBlank() }
            ?.let { fullDescription = it }
    }

    NuvioModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTokens.Space.s20)
                .padding(bottom = nuvioSafeBottomPadding(NuvioTokens.Space.s16)),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            Text(
                text = buildString {
                    append(target.channel.name.uppercase())
                    append(" · ")
                    append(liveClockLabel(target.programme.startMs))
                    append("–")
                    append(liveClockLabel(target.programme.endMs))
                    append(" · ")
                    append(XtreamCatchUp.durationMinutes(target.programme.startMs, target.programme.endMs))
                    append(" MIN")
                },
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = target.programme.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
            )
            if (fullDescription.isNotBlank()) {
                Text(
                    text = fullDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(NuvioTokens.Space.s4))
            when (target.action) {
                // Airing now on an archive channel: the one state with two answers.
                XtreamCatchUp.ProgrammeAction.START_OVER -> Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                    NuvioSheetActionButton(
                        icon = Icons.Filled.Replay,
                        label = stringResource(Res.string.compose_livetv_catchup_start_over),
                        background = colors.accent,
                        contentColor = colors.onAccent,
                        onClick = onStartOver,
                        modifier = Modifier.weight(1f),
                    )
                    NuvioSheetActionButton(
                        icon = Icons.Filled.PlayArrow,
                        label = stringResource(Res.string.compose_livetv_catchup_watch_live),
                        background = Color.Transparent,
                        contentColor = colors.textPrimary,
                        border = colors.borderSubtle,
                        onClick = onWatchLive,
                        modifier = Modifier.weight(1f),
                    )
                }
                // Finished and replayable (opened by press-and-hold): the same one-press play the tap gives.
                XtreamCatchUp.ProgrammeAction.REPLAY -> NuvioSheetActionButton(
                    icon = Icons.Filled.PlayArrow,
                    label = stringResource(Res.string.compose_livetv_catchup_watch),
                    background = colors.accent,
                    contentColor = colors.onAccent,
                    onClick = onStartOver,
                    modifier = Modifier.fillMaxWidth(),
                )
                XtreamCatchUp.ProgrammeAction.PLAY_LIVE -> NuvioSheetActionButton(
                    icon = Icons.Filled.PlayArrow,
                    label = stringResource(Res.string.compose_livetv_catchup_watch_live),
                    background = colors.accent,
                    contentColor = colors.onAccent,
                    onClick = onWatchLive,
                    modifier = Modifier.fillMaxWidth(),
                )
                XtreamCatchUp.ProgrammeAction.NONE -> Unit
            }
            recordSection?.invoke(fullDescription)
            // DR-42: with no recordings section there is no Record row to sit beside; Remind me stands alone.
            if (recordSection == null) ProgrammeRemindButton(target.channel, target.programme, nowMs, Modifier.fillMaxWidth())
        }
    }
}

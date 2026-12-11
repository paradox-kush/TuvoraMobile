package com.tuvora.tvos.screens

import com.nuvio.app.core.contracts.LivePlaybackAccess
import com.nuvio.app.features.iptv.CatchUpDialectWalk
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.CatchUpPlayback
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.M3uReplayWalk
import com.nuvio.app.features.iptv.ReplayOpenFence
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.GuideHistoryStripPolicy
import com.nuvio.app.features.livetv.GuideWindowSource
import com.nuvio.app.features.livetv.LiveGuideChannel
import com.nuvio.app.features.livetv.LiveTvData
import com.nuvio.app.features.livetv.ReplayOpenPolicy
import com.nuvio.app.features.livetv.StoredGuideRead
import com.nuvio.app.features.livetv.readStoredGuide
import com.nuvio.app.features.player.LiveReplayLaunch
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.tuvora.tvos.player.TvPlayerSession
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What a replay start or a walk step produced: a session to show, or the viewer-facing reason there is none. */
data class TvReplayStep(
    val session: TvPlayerSession?,
    val notice: String?,
    /** The open or the link hung or failed: Swift offers Retry (the same programme again), not "no recording". */
    val canRetry: Boolean = false,
    /** [session] is the live channel the replay ended on: Swift swaps it in and shows [notice] over it. */
    val rejoinsLive: Boolean = false,
)

/** What Swift loops on while a replay runs: the next session to show, or the notice that ends it, or null when done. */
interface TvReplaySupervisor {
    suspend fun supervise(session: TvPlayerSession): TvReplayStep?
}

/**
 * The live guide's catch-up data: past windows from the stored history (focused channel only, as on
 * the phone and NuvioTV), the full synopsis, and replays. One dialect walk for the app: it
 * single-flights per account and supersedes its own stale attempts.
 */
object TvCatchUp {
    private val walk by lazy { CatchUpDialectWalk(LiveTvData.winnerMemory()) }

    /**
     * Whether the guide may offer replay on this playlist's channels: an Xtream panel, or a URL/file M3U
     * playlist (which channels actually have catch-up is each channel's own `hasArchive`).
     */
    fun supportsCatchUp(contentId: String): Boolean =
        LiveTvData.supportsCatchUp(contentId) || LiveTvData.isM3uPlaylist(contentId)

    /** The last history fetch's outcome per channel (UX275): a failed fetch reaches the row as Failed, never as empty. */
    private val fetchLock = SynchronizedObject()
    private val fetches = HashMap<String, LoadStatus>()

    /** Pulls the FOCUSED channel's guide table (never a page of rows: the 2 MB → 40 MB lesson). */
    suspend fun ensureHistory(contentId: String) {
        val status = LiveTvData.ensureHistory(contentId)
        synchronized(fetchLock) { fetches[contentId] = status }
    }

    /** The viewer's Select on a failed past row: asks again through the refusal cooldown once. */
    suspend fun retryHistory(contentId: String) {
        val status = LiveTvData.ensureHistory(contentId, userRetry = true)
        synchronized(fetchLock) { fetches[contentId] = status }
    }

    /**
     * A row's programmes for one window, per [GuideWindowSource]: stored history wins; the panel's
     * now-and-next is only the live window's first paint; a travelled window never falls back to it.
     * Null = keep what the row shows.
     */
    suspend fun windowProgrammes(contentId: String, fromMs: Long, toMs: Long, travelling: Boolean, historyShown: Boolean): TvWindowProgrammes {
        // A past window tells a failed read from an empty one (UX275); the live window keeps its soft read.
        val read = if (travelling) readStoredGuide { LiveTvData.historyProgrammesOrThrow(contentId, fromMs, toMs) } else null
        val history = if (read != null) (read as? StoredGuideRead.Ok)?.programmes ?: emptyList()
        else LiveTvData.historyProgrammes(contentId, fromMs, toMs)
        val strip = GuideHistoryStripPolicy.strip(
            travelling = travelling,
            hasProgrammes = history.isNotEmpty(),
            fetch = synchronized(fetchLock) { fetches[contentId] },
            read = read?.let(GuideHistoryStripPolicy::readStatus),
            nowMs = BoundedLoad.clock(),
        )
        return when (GuideWindowSource.forWindow(history.isNotEmpty(), historyShown, travelling)) {
            GuideWindowSource.Source.HISTORY -> TvWindowProgrammes(history, fromHistory = true, strip = strip)
            GuideWindowSource.Source.NOW_NEXT -> TvWindowProgrammes(LiveTvData.programmes(contentId, limit = 8), fromHistory = false, strip = strip)
            GuideWindowSource.Source.NONE -> TvWindowProgrammes(emptyList(), fromHistory = false, strip = strip)
        }
    }

    suspend fun description(contentId: String, programme: XtreamProgram): String =
        LiveTvData.programmeDescription(contentId, programme.startMs)?.takeIf { it.isNotBlank() } ?: programme.description

    /** M3U playlists build replays from their own catch-up attributes (shared M3uReplayWalk), not the Xtream dialects. */
    private val m3uWalk by lazy { M3uReplayWalk(LiveTvData.winnerStore()) }

    /** Opens run detached under a deadline: only the latest may publish a session (shared ReplayOpenFence). */
    private val openFence = ReplayOpenFence()

    /** The viewer chose something else or left: an open still in flight publishes nothing. */
    fun cancelOpens() {
        openFence.next()
        openSeq.incrementAndGet()
        _openUi.value = TvReplayOpenUi.IDLE
    }

    /**
     * UX277: whether a replay is being opened and the viewer should be told ("Opening replay…"). Driven by a BoundedLoad
     * status ([ReplayOpenPolicy]) so the shared 20 s live-resolve deadline ends it; Swift only renders it.
     */
    private val _openUi = MutableStateFlow(TvReplayOpenUi.IDLE)
    val openUi: StateFlow<TvReplayOpenUi> = _openUi
    private val openSeq = atomic(0L)

    /** A Stalker portal's replays: one minted single-use link each (no walk), one mint at a time. */
    private val stalkerStarter by lazy { TvStalkerReplayStarter(openFence) }

    /**
     * Starts a replay and publishes [openUi] while it opens. A Retry ([fromRetry]) says so at once (the failure dialog
     * turns into the pending state); a first press stays quiet for [ReplayOpenPolicy.REVEAL_AFTER_MS], so a fast open
     * never flashes a dialog.
     */
    suspend fun startReplay(channel: LiveGuideChannel, programme: XtreamProgram, fromRetry: Boolean = false): TvReplayPair {
        val seq = openSeq.incrementAndGet()
        val status = ReplayOpenPolicy.begin()
        _openUi.value = if (ReplayOpenPolicy.showsOpening(status, fromRetry, BoundedLoad.clock())) TvReplayOpenUi.OPENING else TvReplayOpenUi.IDLE
        var ownsState = true
        try {
            val pair = coroutineScope {
                val reveal = launch {
                    delay(ReplayOpenPolicy.REVEAL_AFTER_MS)
                    if (openSeq.value == seq && ReplayOpenPolicy.showsOpening(status, fromRetry, BoundedLoad.clock())) {
                        _openUi.value = TvReplayOpenUi.OPENING
                    }
                }
                try { openReplay(channel, programme) } finally { reveal.cancel() }
            }
            // A double press the mint gate ignored asked nothing: the open already in flight keeps the state.
            if (pair.first.session == null && pair.first.notice == null && !pair.first.canRetry) {
                if (openSeq.compareAndSet(seq, seq - 1)) ownsState = false
            }
            return pair
        } finally {
            // A newer open (or a cancel) owns the state now; only the latest ends it.
            if (ownsState && openSeq.value == seq) _openUi.value = TvReplayOpenUi.IDLE
        }
    }

    private suspend fun openReplay(channel: LiveGuideChannel, programme: XtreamProgram): TvReplayPair {
        if (LiveTvData.isStalkerPortal(channel.contentId)) return startStalkerReplay(channel, programme)
        val ticket = openFence.next()
        if (LiveTvData.isM3uPlaylist(channel.contentId)) {
            val replay = TvReplay(m3uWalk, openFence, ticket, channel, programme)
            return TvReplayPair(replay, replay.beginM3u(m3uWalk))
        }
        val replay = TvReplay(walk, openFence, ticket, channel, programme)
        return TvReplayPair(replay, replay.beginXtream(walk))
    }

    /**
     * A Stalker portal's replay: mint ONE `create_link` for the programme (its portal id; none = the no-recording
     * notice), open ONE session on it flagged single-use, and follow it with [TvStalkerReplay]. Retry from Swift
     * calls this again, which is a fresh mint; the spent URL is never opened a second time.
     */
    private suspend fun startStalkerReplay(channel: LiveGuideChannel, programme: XtreamProgram): TvReplayPair {
        val contentId = channel.contentId
        val io = LiveTvReplayIo(channel)
        val result = stalkerStarter.start(
            sourceType = LiveTvData.sourceTypeOf(contentId),
            programmeTitle = programme.title,
            mint = { LiveTvData.stalkerArchiveLink(contentId, programme.startMs) },
            resolve = { url -> io.resolveSingleUse(url) },
        )
        return when (result) {
            TvStalkerStart.Ignore -> TvReplayPair(TvNoReplay, TvReplayStep(null, null))
            is TvStalkerStart.Notice -> TvReplayPair(TvNoReplay, TvReplayStep(null, result.text, canRetry = result.canRetry))
            is TvStalkerStart.Play -> {
                val title = TvReplayPolicy.title(channel.name, programme.title)
                val launch = PlayerLaunch(
                    profileId = ProfileRepository.activeProfileId,
                    title = title,
                    sourceUrl = result.source.url,
                    sourceHeaders = result.source.headers,
                    streamTitle = title,
                    streamType = "live",
                    providerName = io.providerName(),
                    providerAddonId = "xtream",
                    logo = channel.logo,
                    contentType = "live",
                    videoId = contentId,
                    parentMetaId = contentId,
                    parentMetaType = "tv",
                    liveReplay = LiveReplayLaunch(programme.title, programme.startMs, programme.endMs),
                )
                // The link is spent by this one open: the session never re-opens it (no reconnect, retry or lane change).
                val session = TvPlayerSession(launch).bindSingleUseLink(true)
                TvReplayPair(TvStalkerReplay(openFence, result.ticket), TvReplayStep(session, null))
            }
        }
    }
}

/** No supervision: the replay ended before a session existed. */
private object TvNoReplay : TvReplaySupervisor {
    override suspend fun supervise(session: TvPlayerSession): TvReplayStep? = null
}

/** [strip] says what an empty row means for a past window: loading, failed (Select retries) or nothing listed (UX275). */
data class TvWindowProgrammes(
    val programmes: List<XtreamProgram>,
    val fromHistory: Boolean,
    val strip: GuideHistoryStripPolicy.Strip = GuideHistoryStripPolicy.Strip.NO_EPG,
)

/** Whether a replay is being opened (UX277). The pending dialog follows it; the 20 s backstop is BoundedLoad's. */
enum class TvReplayOpenUi { IDLE, OPENING }

/** A started replay and its first step. */
data class TvReplayPair(val replay: TvReplaySupervisor, val first: TvReplayStep)

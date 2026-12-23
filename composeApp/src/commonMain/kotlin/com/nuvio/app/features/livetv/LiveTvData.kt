package com.nuvio.app.features.livetv

import com.nuvio.app.features.epg.EpgMirrorRepository
import com.nuvio.app.features.iptv.CONTENT_TYPE_LIVE
import com.nuvio.app.features.iptv.CatchUpDialectWalk
import com.nuvio.app.features.iptv.CatchUpEpgRepository
import com.nuvio.app.features.iptv.EpgSourceLadder
import com.nuvio.app.features.iptv.CatchUpWinnerStore
import com.nuvio.app.features.iptv.IptvClient
import com.nuvio.app.features.iptv.IptvPanelGuard
import com.nuvio.app.features.iptv.CatchUpNextProgramme
import com.nuvio.app.features.iptv.M3uReplayContinuation
import com.nuvio.app.features.iptv.M3uReplayWalk
import com.nuvio.app.features.iptv.XtreamCatchUp
import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_FILE
import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_URL
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.epg.XmltvClient
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.XtreamHubRepository
import com.nuvio.app.features.iptv.displayChannelName
import com.nuvio.app.features.iptv.XtreamItemRegistry
import com.nuvio.app.features.iptv.XtreamKind
import com.nuvio.app.features.iptv.PinSuggestions
import com.nuvio.app.features.iptv.XtreamLiveRecents
import com.nuvio.app.features.iptv.XtreamRepository
import com.nuvio.app.features.iptv.XtreamChannel
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.iptv.allowsCategory
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy
import com.nuvio.app.features.iptv.IptvGuideLineup
import com.nuvio.app.features.iptv.IptvStoredLineup
import com.nuvio.app.features.iptv.resolveLivePlaybackUrl
import com.nuvio.app.features.player.LiveLinkReconnectPolicy
import com.nuvio.app.features.trakt.TraktPlatformClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** A resolved, ready-to-play live source (post DoH/IP-rewrite). */
data class LiveChannelSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /**
     * The URL is spent after its first open (a Stalker `create_link`): the engine must not re-open it
     * after a drop; recovery mints a fresh one. See [com.nuvio.app.features.player.LiveLinkReconnectPolicy].
     */
    val singleUseLink: Boolean = false,
    /**
     * B259: the Stalker portal identity (Cookie, Bearer token, portal Referer/Origin) for a portal-owned stream. ONLY the
     * Android Media3 lane may send these: its OkHttp interceptor drops them on any redirect hop that leaves the host
     * or downgrades. libmpv/FFmpeg re-sends custom headers on every redirect to any host, so the mpv lanes (Android
     * mpv, iOS, Apple TV, desktop) never receive them: [headers] alone is what every engine gets. Never log.
     */
    val originBoundHeaders: Map<String, String> = emptyMap(),
    /**
     * A portal-host Stalker stream with no playlist UA override: rejected before its first frame, a live tune may
     * re-mint it once with the other header profile ([com.nuvio.app.features.iptv.stalker.StalkerStreamFallback]).
     */
    val profileFallback: Boolean = false,
    /**
     * B275: the closed categories of a Stalker live source (`stalker_identity`, `stalker_link`, `stream_host`) for
     * the playback-failure report; empty for every other source. Never a host, URL or credential.
     */
    val failureFacts: Map<String, String> = emptyMap(),
)

/** A live stream's request headers, split by where they may go (see [LiveChannelSource.originBoundHeaders]). */
data class LiveStreamHeaders(
    /** For every engine and every redirect hop: never a credential. */
    val engine: Map<String, String>,
    /** For the hop-scoping Media3 lane only. */
    val originBound: Map<String, String> = emptyMap(),
    /** See [LiveChannelSource.profileFallback]. */
    val profileFallback: Boolean = false,
) {
    override fun toString(): String = "LiveStreamHeaders(engine=${engine.keys}, originBound=${originBound.keys})"

    companion object {
        /**
         * [split] over the DNS-rewrite [dnsHeaders]: the public part replaces same-named DNS headers case-insensitively
         * (the DNS `Host` stays); the origin-bound part stays apart. Pure.
         */
        fun merge(dnsHeaders: Map<String, String>, split: com.nuvio.app.features.iptv.stalker.StalkerStreamHeaders): LiveStreamHeaders =
            LiveStreamHeaders(
                engine = dnsHeaders.filterKeys { key -> split.public.keys.none { it.equals(key, ignoreCase = true) } } + split.public,
                originBound = split.originBound,
                profileFallback = split.profileFallback,
            )
    }
}

/** A single channel row in the guide. */
data class LiveGuideChannel(
    val contentId: String,
    val name: String,
    val logo: String?,
    val streamId: Int,
    val categoryId: String?,
    /**
     * The panel's `tv_archive` flag: this channel keeps a replay archive.
     *
     * Carried on the row because it is the CHANNEL-level signal the guide shows — a small replay
     * glyph beside the name — and because [com.nuvio.app.features.iptv.XtreamCatchUp.actionFor]
     * needs it per cell. It is rare: three real panels measured 44 of 26,430, 36 of 11,429 and
     * 1,014 of 57,131 channels, so the guide must surface it per channel and never imply catch-up
     * is a mode the whole playlist is in.
     */
    val hasArchive: Boolean = false,
    /** The panel's per-channel window (days); 0 = panel silent → the permissive rules apply. */
    val catchUpDays: Int = 0,
    /** The channel's durable canon-v1 identity — the key the personalization overlay + native toggle use. */
    val entityId: String = "",
    /**
     * The channel is pinned in the personalization overlay. Carried on the row so the guide can draw a
     * visible pin marker beside the name — today a pin only FLOATS the channel to the top of its
     * category (see [guideChannels]) with no visible cue. Sourced from the same overlay snapshot that
     * drives the float, so the marker and the float never disagree.
     */
    val pinned: Boolean = false,
    /** The channel's guide id (tvg-id / epg_channel_id); F1 matches copies of one channel on it. */
    val guideId: String? = null,
    /**
     * F1: the other copies of this channel in the same playlist ("BBC One FHD" beside "BBC One HD"), folded into this
     * row by [com.nuvio.app.features.iptv.DuplicateChannelGrouping]. The viewer can still pick each; F2 fails over
     * to them ([SourceFailoverPolicy]).
     */
    val alternates: List<LiveGuideChannel> = emptyList(),
    /**
     * F32: the row's index in the guide's provider baseline — the key the Custom sort falls back to
     * when the channel has no manual position. Carried so Move up/down can swap real sort keys.
     */
    val orderKey: Int = 0,
)

/** F1/F2: one copy of a channel, from any playlist, as the sources list and the failover walk see it. */
data class LiveChannelCopy(
    val contentId: String,
    val channelName: String,
    val logo: String?,
    val playlistId: String?,
    val playlistName: String,
) {
    fun asFailoverSource(): SourceFailoverPolicy.Source =
        SourceFailoverPolicy.Source(contentId, playlistId, playlistName, channelName)
}

/**
 * Shared live-TV data access for the docked Live screen: resolves a channel's playable URL (reusing
 * the same registry + DoH path as the old direct-to-player launch) and loads guide channels + EPG
 * windows. Stateless — callers own their own coroutine scope and caches.
 */
object LiveTvData {

    /**
     * Bumped when new guide data lands (XMLTV ingest, mirror sync, manual guide pick). The docked
     * guide re-asks rows that answered empty before it — see GuideDataRefreshPolicy.
     */
    val guideDataGeneration: StateFlow<Long> get() = XtreamHubRepository.guideDataGeneration

    /**
     * Resolves the playable source for a live channel id, mirroring `App.launchLiveChannel`:
     * registry lookup (sync then async for M3U/Stalker) → DoH-resolved live URL. Also records the
     * channel to the live "recently watched" LRU. Returns null if the URL can't be resolved.
     *
     * [forceMint] = this resolve is a RETRY after a playback failure: a Stalker static-cmd verdict
     * would replay the dead URL, so the retry demands a fresh create_link instead.
     * [stalkerProfile] = the live tune's header profile ([com.nuvio.app.features.iptv.stalker.StalkerStreamFallback.profile]);
     * null = no Stalker header set at all (the pre-1.20.3 request: the playlist UA override alone).
     */
    suspend fun resolveSource(
        contentId: String,
        name: String,
        logo: String?,
        forceMint: Boolean = false,
        stalkerProfile: com.nuvio.app.features.iptv.stalker.StalkerStreamProfile? = null,
    ): LiveChannelSource? {
        val source = resolvePlayable(contentId, forceMint, stalkerProfile) ?: return null
        XtreamLiveRecents.record(contentId, name, logo)
        // A retry after a playback failure is the same sitting, not another play.
        if (!forceMint) PinSuggestions.store.recordPlay(contentId, name, logo)
        return source
    }

    /**
     * The live source a RECORDING opens: the same registry + DoH path as [resolveSource] and the playlist's own
     * User-Agent (a background capture must look like the player), but it does not touch "recently watched" - a
     * recording nobody is watching is not something they watched. [forceMint] = a fresh single-use link.
     */
    suspend fun resolveForRecording(contentId: String, forceMint: Boolean): LiveChannelSource? {
        // An alarm can start the process with no screen: the playlists must be read before the registry is asked.
        runCatching { XtreamRepository.ensureLoaded() }
        // As before 1.20.3: the DNS headers and the playlist User-Agent override, no Stalker header set.
        val source = resolvePlayable(contentId, forceMint) ?: return null
        return source.copy(headers = withStreamUserAgent(contentId, source.headers, XtreamItemRegistry.liveRequestHeadersFor(contentId)))
    }

    private suspend fun resolvePlayable(
        contentId: String,
        forceMint: Boolean,
        stalkerProfile: com.nuvio.app.features.iptv.stalker.StalkerStreamProfile? = null,
    ): LiveChannelSource? {
        val immediate = XtreamItemRegistry.liveStreamUrlFor(contentId)
            ?: XtreamItemRegistry.liveStreamUrlForAsync(contentId, forceMint)
            ?: return null
        val dnsProvider = XtreamItemRegistry.dnsProviderFor(contentId)
        val singleUse = sourceTypeOf(contentId) == com.nuvio.app.features.iptv.SOURCE_TYPE_STALKER
        val playback = resolveLivePlaybackUrl(
            immediate, dnsProvider,
            followRedirects = LiveLinkReconnectPolicy.allowsRedirectProbe(LiveLinkReconnectPolicy.modeFor(singleUse)),
        )
        // An M3U channel's own playlist headers (#EXTVLCOPT / #EXTHTTP), carried by its registry item.
        val channelHeaders = XtreamItemRegistry.liveRequestHeadersFor(contentId)
        val headers = streamHeaders(contentId, immediate, playback.headers, stalkerProfile, channelHeaders)
        return LiveChannelSource(
            url = playback.url, headers = headers.engine, singleUseLink = singleUse,
            originBoundHeaders = headers.originBound, profileFallback = headers.profileFallback,
            failureFacts = if (singleUse) stalkerFailureFacts(contentId, immediate, headers.engine, forceMint) else emptyMap(),
        )
    }

    /** B275: the Stalker failure-report categories of a live resolve ([StalkerFailureFactsPolicy]); hosts compared here, never kept. */
    private suspend fun stalkerFailureFacts(
        contentId: String, resolvedUrl: String, requestHeaders: Map<String, String>, forceMint: Boolean,
    ): Map<String, String> {
        val account = accountFor(contentId)?.first ?: return emptyMap()
        return com.nuvio.app.features.iptv.stalker.StalkerFailureFactsPolicy.facts(
            requestHeaders = requestHeaders,
            staticUrl = com.nuvio.app.features.iptv.stalker.StalkerClient.lastLiveLinkWasStatic(account),
            forceMint = forceMint,
            portalBaseUrl = com.nuvio.app.features.iptv.stalker.StalkerClient.streamPortalBase(account),
            streamUrl = resolvedUrl,
        ) + com.nuvio.app.features.iptv.stalker.StalkerClient.lineupFacts(account)
    }

    /** The playlist [contentId] belongs to (keys the Stalker header profile memory); null when unparseable. */
    fun playlistIdOf(contentId: String): String? = XtreamItemRegistry.parseId(contentId)?.accountId

    /**
     * USER-driven Live TV retry (WP6): clears the panel breaker for the channel's account so the
     * re-resolve the user just asked for is never met with a fast-fail. The automatic one-shot
     * re-resolve must NOT call this — only a user action means "contact this host now".
     */
    /** The channel's playlist type for telemetry ("xtream", "m3u_url", …); never a host or login. */
    fun sourceTypeOf(contentId: String): String {
        val accountId = XtreamItemRegistry.parseId(contentId)?.accountId ?: return "unknown"
        return XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId }?.sourceType ?: "unknown"
    }

    /**
     * [headers] with the playlist's own User-Agent ([com.nuvio.app.features.iptv.StreamUserAgentPolicy]) for the
     * stream request, when the playlist sets one: the live pause capture opens the stream itself and must look like
     * the player (providers key their WAF on it). Unchanged for a channel without an override.
     */
    fun withStreamUserAgent(
        contentId: String,
        headers: Map<String, String>,
        channelHeaders: Map<String, String> = XtreamItemRegistry.get(contentId)?.requestHeaders.orEmpty(),
    ): Map<String, String> {
        val account = accountFor(contentId)?.first ?: return headers
        // The channel's own playlist headers keep winning over the playlist UA, exactly as the player sends them.
        return com.nuvio.app.features.iptv.M3uStreamHeaders.merge(
            headers, com.nuvio.app.features.iptv.StreamUserAgentPolicy.resolve(account), channelHeaders,
        )
    }

    /**
     * The request headers for [contentId]'s stream at [resolvedUrl] (the URL as the provider gave it, BEFORE a DNS
     * host rewrite: the credential check is about the provider's host, not the IP we dial), over the DNS-rewrite
     * [dnsHeaders] (its `Host` stays). A Stalker channel gets [com.nuvio.app.features.iptv.stalker.StalkerStreamHeaderPolicy]'s
     * set (B259: the portal identity on a portal-owned stream, a credential-free player profile elsewhere); every
     * other source, and a Stalker channel with no identity snapshot, gets the playlist User-Agent only. The
     * playlist's User-Agent wins in every case. The portal secrets come back apart ([LiveStreamHeaders.originBound]).
     * [stalkerProfile]: see [resolveSource]. Catch-up and recordings pass none: they open as before 1.20.3.
     */
    fun streamHeaders(
        contentId: String,
        resolvedUrl: String,
        dnsHeaders: Map<String, String>,
        stalkerProfile: com.nuvio.app.features.iptv.stalker.StalkerStreamProfile? = null,
        channelHeaders: Map<String, String> = emptyMap(),
    ): LiveStreamHeaders {
        val account = accountFor(contentId)?.first ?: return LiveStreamHeaders(dnsHeaders)
        if (account.sourceType != com.nuvio.app.features.iptv.SOURCE_TYPE_STALKER) {
            // Channel header > playlist User-Agent > engine default (M3uStreamHeaders.merge).
            return LiveStreamHeaders(
                com.nuvio.app.features.iptv.M3uStreamHeaders.merge(
                    dnsHeaders, com.nuvio.app.features.iptv.StreamUserAgentPolicy.resolve(account), channelHeaders,
                ),
            )
        }
        // Catch-up and recordings (no profile): exactly the pre-1.20.3 request, the DNS headers alone (a recording
        // adds the playlist UA itself, withStreamUserAgent, as it always did).
        if (stalkerProfile == null) return LiveStreamHeaders(dnsHeaders)
        val stalker = com.nuvio.app.features.iptv.stalker.StalkerClient.streamHeadersFor(account, resolvedUrl, stalkerProfile)
            ?: return LiveStreamHeaders(com.nuvio.app.features.iptv.StreamUserAgentPolicy.headersFor(account, dnsHeaders))
        return LiveStreamHeaders.merge(dnsHeaders, stalker)
    }

    fun resetPanelGuard(contentId: String) {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return
        XtreamRepository.uiState.value.accounts.firstOrNull { it.id == parsed.accountId }
            ?.let { IptvPanelGuard.resetForAccount(it) }
    }

    /**
     * Live channels for the account that owns [contentId], for the guide's channel column. The
     * current channel's own category is surfaced first so the guide opens on relevant neighbours.
     * THROWS when the playlist's lineup cannot be read (it used to read as an empty guide): callers run it under
     * [com.nuvio.app.features.iptv.BoundedLoad] (the docked guide, Apple TV's TvLiveGuide) or record the failure
     * (recording rules), so a dead provider shows Failed with Retry, never "no channels".
     */
    suspend fun guideChannels(contentId: String): List<LiveGuideChannel> =
        // B302: the whole lineup is mapped (a SHA-256 identity per channel), sorted and overlaid here, and the
        // caller is a LaunchedEffect on Main that re-runs on every overlay change. Off Main, same result.
        withContext(Dispatchers.Default) { groupDuplicates(guideChannelsOffMain(contentId), preferredContentId = contentId) }

    /**
     * F1: copies of one channel in the list collapse into the first copy's row (the channel being watched leads its
     * group), the rest riding along as [LiveGuideChannel.alternates]. Runs after the overlay so hidden copies stay
     * hidden and the viewer's order decides where the entry sits.
     */
    internal fun groupDuplicates(rows: List<LiveGuideChannel>, preferredContentId: String?): List<LiveGuideChannel> =
        com.nuvio.app.features.iptv.DuplicateChannelGrouping.group(rows, preferredContentId) {
            com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate(it.contentId, it.name, it.guideId)
        }.map { g -> if (g.alternates.isEmpty()) g.primary else g.primary.copy(alternates = g.alternates) }

    /**
     * F1/F2: every copy of [channel] the viewer can play — the row itself, its same-playlist [LiveGuideChannel.alternates],
     * then matching channels on the viewer's OTHER enabled playlists (their STORED lineups, streamed from SQLite a page
     * at a time keeping only the matches — [IptvStoredLineup]; nothing is fetched). The row comes first. A playlist
     * whose lineup is not stored or cannot be read just contributes nothing: the copies are a bonus over the channel
     * itself, never a precondition for playing it.
     */
    suspend fun channelCopies(channel: LiveGuideChannel): List<LiveChannelCopy> = withContext(Dispatchers.Default) {
        val accounts = XtreamRepository.uiState.value.accounts
        fun nameOf(playlistId: String?) = accounts.firstOrNull { it.id == playlistId }?.name.orEmpty()
        val own = (listOf(channel) + channel.alternates).map { row ->
            val pid = playlistIdOf(row.contentId)
            LiveChannelCopy(row.contentId, row.name, row.logo, pid, nameOf(pid))
        }
        val ownPlaylist = playlistIdOf(channel.contentId)
        val target = com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate(channel.contentId, channel.name, channel.guideId)
        val others = accounts.filter { it.enabled && it.id != ownPlaylist && CONTENT_TYPE_LIVE in it.contentTypes }
        val foreign = others.flatMap { account ->
            storedMatches(account, target).map { ch ->
                LiveChannelCopy(
                    contentId = XtreamItemRegistry.liveId(account.id, ch.streamId),
                    channelName = account.displayChannelName(ch.name),
                    logo = ch.logo, playlistId = account.id, playlistName = account.name,
                )
            }
        }
        own + foreign
    }

    /**
     * F1/F2 for a player that knows only the channel's id and name (Apple TV's player session): its own playlist's
     * other copies, then other playlists' ([channelCopies]). The tuned copy comes first.
     */
    suspend fun channelCopiesFor(contentId: String, name: String): List<LiveChannelCopy> = withContext(Dispatchers.Default) {
        val parsed = XtreamItemRegistry.parseId(contentId)
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == parsed?.accountId }
        // The tuned channel's own row: one streamed pass over the stored lineup keeps just it (never the whole list).
        var own: XtreamChannel? = null
        if (account != null) storedLineupSoftly(account) { if (own == null && it.streamId.toString() == parsed?.id) own = it }
        val guideId = own?.epgChannelId
        val target = com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate(contentId, own?.name ?: name, guideId)
        val alternates = if (account == null) emptyList() else storedMatches(account, target).mapNotNull { ch ->
            val id = XtreamItemRegistry.liveId(account.id, ch.streamId)
            if (id == contentId) null else LiveGuideChannel(
                contentId = id, name = account.displayChannelName(ch.name), logo = ch.logo, streamId = ch.streamId,
                categoryId = ch.categoryId, guideId = ch.epgChannelId,
            )
        }
        channelCopies(
            LiveGuideChannel(
                contentId = contentId, name = name, logo = own?.logo, streamId = own?.streamId ?: 0,
                categoryId = own?.categoryId, guideId = guideId, alternates = alternates,
            ),
        )
    }

    /** The channels in [lineup] that are [target] (DuplicateChannelGrouping.sameChannel), with a cheap pre-filter. */
    internal fun matchingCopies(
        target: com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate,
        lineup: List<XtreamChannel>,
    ): List<XtreamChannel> {
        val isCopy = copyMatcher(target) ?: return emptyList()
        return lineup.filter(isCopy)
    }

    /**
     * [matchingCopies] as a per-channel test, for a lineup streamed from storage a page at a time. Null = [target] has
     * no name to match on, so nothing is a copy.
     */
    internal fun copyMatcher(
        target: com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate,
    ): ((XtreamChannel) -> Boolean)? {
        val grouping = com.nuvio.app.features.iptv.DuplicateChannelGrouping
        val targetGuide = grouping.guideKey(target.guideId)
        // Every match ends with the target's last folded word (equal names, or the target behind a prefix).
        val lastWord = grouping.nameKey(target.name).substringAfterLast(' ').takeIf { it.isNotEmpty() } ?: return null
        return { ch ->
            val guide = grouping.guideKey(ch.epgChannelId)
            val maybe = if (targetGuide != null && guide != null) guide == targetGuide else ch.name.contains(lastWord, ignoreCase = true)
            maybe && grouping.sameChannel(target, com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate("", ch.name, ch.epgChannelId))
        }
    }

    /** [account]'s stored channels that are [target], streamed (only the matches are kept). Nothing stored: none. */
    private suspend fun storedMatches(
        account: XtreamAccount,
        target: com.nuvio.app.features.iptv.DuplicateChannelGrouping.Candidate,
    ): List<XtreamChannel> {
        val isCopy = copyMatcher(target) ?: return emptyList()
        val out = ArrayList<XtreamChannel>()
        storedLineupSoftly(account) { if (isCopy(it)) out.add(it) }
        return out
    }

    /**
     * Streams [account]'s stored lineup to [sink]; never fetches. Legit fallback: channel copies are a bonus over the
     * channel itself, so a lineup that is not stored yet or cannot be read contributes nothing.
     */
    private suspend fun storedLineupSoftly(account: XtreamAccount, sink: (XtreamChannel) -> Unit) {
        try {
            IptvStoredLineup.forEach(account, sink)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /**
     * F3 "Has guide": the content ids of [contentId]'s playlist whose stored guide has listings that
     * have not ended yet. Null = the playlist has no stored guide at all (or it could not be read),
     * so the filter is not offered: an unknown guide must never empty the channel list.
     */
    suspend fun guideCoveredContentIds(contentId: String): Set<String>? = withContext(Dispatchers.Default) {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return@withContext null
        if (parsed.kind != XtreamKind.LIVE) return@withContext null
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == parsed.accountId } ?: return@withContext null
        runCatching {
            val nowMs = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
            val partition = com.nuvio.app.features.iptv.epg.XmltvClient.partitionOf(account)
            val listed = com.nuvio.app.features.iptv.content.IptvContentDb.epgKeysWithListings(partition, nowMs)
            if (listed.isEmpty()) {
                null
            } else {
                com.nuvio.app.features.iptv.epg.XmltvClient.guideKeysBySid(account)
                    .filterValues { it in listed }
                    .keys.mapTo(HashSet()) { XtreamItemRegistry.liveId(account.id, it) }
            }
        }.getOrNull()
    }

    /** F3 "Favourites": the live channels saved to the viewer's library (the same set the long-press toggles). */
    val favouriteLiveIds: kotlinx.coroutines.flow.Flow<Set<String>>
        get() = com.nuvio.app.features.library.LibraryRepository.localItems
            .map { items -> items.filter { it.type == "tv" }.mapTo(HashSet()) { it.id } }
            .distinctUntilChanged()

    private suspend fun guideChannelsOffMain(contentId: String): List<LiveGuideChannel> {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return emptyList()
        if (parsed.kind != XtreamKind.LIVE) return emptyList()
        XtreamRepository.ensureLoaded()
        val account = XtreamRepository.uiState.value.accounts
            .firstOrNull { it.id == parsed.accountId } ?: return emptyList()
        // The guide column draws ONE playlist's whole lineup; it is held for that playlist only (IptvGuideLineup), no
        // longer in the shared pool search, the EPG mapping and Sports used to fill.
        val allChannels = IptvGuideLineup.channelsOrThrow(account)
        if (allChannels.isEmpty()) return emptyList()
        val channels = visibleGuideChannels(account, allChannels, currentStreamId = parsed.id)

        val currentCategory = channels.firstOrNull { it.streamId.toString() == parsed.id }?.categoryId
        val mapped = channels.map { ch ->
            LiveGuideChannel(
                contentId = XtreamItemRegistry.liveId(account.id, ch.streamId),
                // F10: the cleaned name when the user opted in (identity below stays on the raw one).
                name = account.displayChannelName(ch.name),
                logo = ch.logo,
                streamId = ch.streamId,
                categoryId = ch.categoryId,
                hasArchive = CatchUpEpgRepository.supportsCatchUp(account, ch.m3uCatchUp) && ch.hasArchive,
                catchUpDays = ch.catchUpDays,
                entityId = com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(account.id, ch.name, ch.epgChannelId),
                guideId = ch.epgChannelId,
            )
        }
        // The channel column is the fully-materialized surface (the whole account, no paging), so the
        // personalization overlay applies in full here: hidden dropped, pinned/reordered, renamed. The
        // current channel's category is surfaced first as the provider baseline the overlay orders on top of.
        val base = (
            if (currentCategory != null) {
                mapped.sortedByDescending { it.categoryId == currentCategory }
            } else {
                mapped
            }
        ).mapIndexed { i, ch -> ch.copy(orderKey = i) }
        val snapshot = try {
            com.nuvio.app.features.iptv.overlay.IptvOverlayStore
                .snapshot(com.nuvio.app.features.profiles.ProfileRepository.activeProfileId)
        } catch (e: Throwable) {
            // Overlay store momentarily unavailable (e.g. first cold open) — show the unfiltered guide
            // rather than blanking it; the next recompose re-applies once the store is ready.
            return base
        }
        val overlay = snapshot.channels
        // F32: the viewer's channel sort. The default (CUSTOM) with no edits IS provider order.
        val sort = snapshot.listPrefs.channelSort
        if (overlay.isEmpty() && sort != com.nuvio.app.features.iptv.overlay.ChannelSortMode.ALPHABETICAL) return base
        // Tag pinned onto the row BEFORE ordering so the marker survives displayedByCategory (it only
        // reorders/filters/renames the row objects). The overlay.isEmpty() fast-path above returns base
        // with pinned=false, which is correct — nothing is pinned when there is no overlay.
        val tagged = base.mapIndexed { i, ch ->
            val row = if (com.nuvio.app.features.iptv.overlay.IptvChannelOverlayPolicy.isPinned(overlay, ch.entityId)) {
                ch.copy(pinned = true)
            } else {
                ch
            }
            com.nuvio.app.features.iptv.overlay.IptvChannelOverlayPolicy.Tagged(ch.entityId, i, row)
        }
        // Per-category (BUG #1): the guide is one flat all-account column, so applying the overlay
        // across the whole list floated a channel pinned in category B above category A. Scope the
        // overlay to each category so a pin floats only to the top of its OWN category.
        return com.nuvio.app.features.iptv.overlay.IptvChannelOverlayPolicy.displayedByCategory(
            tagged, overlay, categoryOf = { it.categoryId }, withName = { row, newName -> row.copy(name = newName) },
            sort = sort, nameOf = { it.name },
        )
    }

    /**
     * B65: the guide drops channels whose category is hidden (website or device) or switched off in the
     * playlist's in-app category settings, as the hub already drops the category itself. The channel
     * being watched always stays so the guide still opens on it. Category names are read only when the
     * overlay hides some category, because the overlay keys categories by name.
     */
    private suspend fun visibleGuideChannels(
        account: XtreamAccount,
        channels: List<XtreamChannel>,
        currentStreamId: String,
    ): List<XtreamChannel> {
        // Legit fallback: an unreadable overlay hides nothing (the guide shows unfiltered, never empty).
        val overlay = runCatching {
            com.nuvio.app.features.iptv.overlay.IptvOverlayStore
                .snapshot(com.nuvio.app.features.profiles.ProfileRepository.activeProfileId)
                .categories
        }.getOrDefault(emptyMap())
        val hiddenIds = if (overlay.values.any { it.hidden }) {
            IptvHiddenItemsPolicy.hiddenCategoryIds(account.id, CONTENT_TYPE_LIVE, com.nuvio.app.features.iptv.overlay.IptvHiddenItems.categoryNames(account, CONTENT_TYPE_LIVE), overlay)
        } else {
            emptySet()
        }
        val visible = IptvHiddenItemsPolicy.guideChannels(
            channels,
            hiddenCategoryIds = hiddenIds,
            allowedBySelection = { account.allowsCategory(CONTENT_TYPE_LIVE, it) },
            categoryOf = { it.categoryId },
        )
        if (visible.size == channels.size) return channels
        val keep = visible.toHashSet()
        return channels.filter { it in keep || it.streamId.toString() == currentStreamId }
    }

    /**
     * Programme window for a channel, resolved through [EpgSourceLadder]: (future) manual mapping
     * → the playlist's own short EPG if its rows pass the sanity gate → the mirrored canonical
     * EPG → nothing. The answering rung is remembered per (account, channel) for the session, so
     * a channel the mirror feeds doesn't re-ask the panel on every guide window.
     *
     * The old `.ifEmpty { mirror }` fallback lives on inside the ladder as the empty case, but
     * present-and-garbage no longer beats absent: rows that bracket nothing (the wa12 shape the
     * epoch-skew correction could not prove) fall to the mirror instead of suppressing it.
     */
    suspend fun programmes(contentId: String, limit: Int = 8): List<XtreamProgram> {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return emptyList()
        if (parsed.kind != XtreamKind.LIVE) return emptyList()
        val streamId = parsed.id.toIntOrNull() ?: return emptyList()
        val account = XtreamRepository.uiState.value.accounts
            .firstOrNull { it.id == parsed.accountId } ?: return emptyList()
        // Stalker warms its lineup + the ONE bulk get_epg_info on the client's own scope, so the
        // docked guide shows now/next as you scroll rather than only after settling (no-op for
        // Xtream/M3U — they warm via XmltvClient). See StalkerClient.warm.
        IptvClient.forAccount(account).warm(account)
        // B10: warm the account's whole guide too — the docked guide had no STORE rung at all, so
        // it paid a get_short_epg per channel while the hub read the same guide off disk.
        com.nuvio.app.features.iptv.epg.XmltvClient.warm(account)
        val nowMs = TraktPlatformClock.nowEpochMs()
        return EpgSourceLadder.resolveAndRemember(
            memory = EpgSourceLadder.sessionMemory,
            accountId = account.id,
            streamId = streamId,
            nowMs = nowMs,
            // F14: the user's own pick of guide channel for this channel, if any.
            manual = EpgSourceLadder.ManualResolver { _, sid, _ ->
                runCatching { com.nuvio.app.features.iptv.epg.XmltvClient.manualNowNext(account, sid, limit) }.getOrNull()
            },
            // Legit fallback (store and mirror rungs): an unreadable local rung answers empty and the ladder
            // falls through to the next rung; the provider rung keeps "failed" (null) apart from "empty".
            store = {
                runCatching {
                    com.nuvio.app.features.iptv.epg.XmltvClient.storedNowNext(account, streamId, limit)
                }.getOrDefault(emptyList())
            },
            // null = the ask FAILED (see EpgSourceLadder.Source.UNAVAILABLE) — the hub path has made
            // this distinction since 2026-08-18; the docked guide still collapsed it into "no guide".
            provider = {
                runCatching {
                    IptvClient.forAccount(account).shortEpg(account, streamId, limit).getOrNull()
                }.getOrNull()
            },
            mirror = {
                runCatching {
                    EpgMirrorRepository.nowNextProgrammes(account.id, streamId, nowMs)
                }.getOrDefault(emptyList())
            },
        ).programmes
    }

    // --- Catch-up ------------------------------------------------------------------------------

    /** The playlist that owns [contentId], or null when it isn't a live Xtream channel. */
    /**
     * F5 "Shows in the guide": every stored airing whose title matches [query] on [channels] (the guide's own
     * lineup, overlay applied), grouped by show — see [GuideProgrammeSearchPolicy]. Local reads only: the account's
     * stored guide (its XMLTV lane, plus the panel-keyed catch-up / Stalker rows that share the main partition).
     * Throws when the store cannot be read: the caller shows Failed with Retry, never "no shows".
     */
    internal suspend fun searchGuideProgrammes(
        channels: List<LiveGuideChannel>,
        query: String,
        nowMs: Long,
        canRecord: Boolean,
        canRemind: Boolean,
    ): List<GuideProgrammeSearchPolicy.Group> = withContext(Dispatchers.Default) {
        val tokens = GuideProgrammeSearchPolicy.queryTokens(query)
        val first = channels.firstOrNull() ?: return@withContext emptyList()
        if (tokens.isEmpty()) return@withContext emptyList()
        val (account, _) = accountFor(first.contentId) ?: return@withContext emptyList()
        val window = GuideProgrammeSearchPolicy.searchWindow(nowMs, channels.maxOfOrNull { it.catchUpDays } ?: 0)
        val guideKeys = XmltvClient.guideKeysBySid(account)
        val byKey = HashMap<String, MutableList<GuideProgrammeSearchPolicy.Channel>>()
        for (ch in channels) {
            val c = GuideProgrammeSearchPolicy.Channel(ch.contentId, ch.name, ch.logo, ch.hasArchive, ch.catchUpDays)
            // XMLTV rows carry the guide key; panel-keyed rows (catch-up table, Stalker bulk guide) carry the sid.
            guideKeys[ch.streamId]?.let { byKey.getOrPut(it) { ArrayList() }.add(c) }
            byKey.getOrPut(ch.streamId.toString()) { ArrayList() }.add(c)
        }
        val partitions = listOf(account.id, XmltvClient.partitionOf(account)).distinct()
        val hits = partitions.flatMap { partition ->
            IptvContentDb.epgTitleSearch(partition, tokens, window.first, window.last, GuideProgrammeSearchPolicy.STORE_LIMIT)
        }.map { GuideProgrammeSearchPolicy.Hit(it.channelId, it.title, it.startMs, it.endMs, it.hasArchive) }
        GuideProgrammeSearchPolicy.search(query, hits, byKey, nowMs, canRecord, canRemind)
    }

    private fun accountFor(contentId: String): Pair<XtreamAccount, Int>? {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return null
        if (parsed.kind != XtreamKind.LIVE) return null
        val streamId = parsed.id.toIntOrNull() ?: return null
        val account = XtreamRepository.uiState.value.accounts
            .firstOrNull { it.id == parsed.accountId } ?: return null
        return account to streamId
    }

    /** Whether this channel's playlist can serve catch-up at all. */
    fun supportsCatchUp(contentId: String): Boolean =
        accountFor(contentId)?.let { (account, _) -> CatchUpEpgRepository.supportsCatchUp(account) } == true

    /**
     * Pulls this channel's full guide table onto disk if it isn't already there.
     *
     * The FOCUSED channel only — see [CatchUpEpgRepository] for why the guide never prefetches a
     * page's worth of these.
     *
     * [userRetry] = the viewer pressed Retry on this channel's history: it asks even while the playlist's panel is
     * in its refusal cooldown ([com.nuvio.app.features.iptv.GuideHistoryRefusalPolicy]). Automatic asks (focus,
     * travel) leave it false, so a refusing panel is not hammered once per focused channel.
     */
    suspend fun ensureHistory(contentId: String, userRetry: Boolean = false): com.nuvio.app.features.iptv.LoadStatus {
        val (account, streamId) = accountFor(contentId) ?: return com.nuvio.app.features.iptv.LoadStatus.Idle
        // The fetch's own status is returned (UX275): a failed fetch must reach the guide row as Failed, not vanish.
        return CatchUpEpgRepository.ensureHistory(account, streamId, userRetry)
    }

    /**
     * Stored programmes overlapping a guide window — the only source of PAST rows. For the grid (and Apple TV's catch-up
     * row): an unreadable store answers empty and the grid falls back to the panel's now/next ([GuideWindowSource]).
     * A caller that must tell "failed" from "nothing there" (Record series) uses [historyProgrammesOrThrow].
     */
    suspend fun historyProgrammes(contentId: String, fromMs: Long, toMs: Long): List<XtreamProgram> =
        com.nuvio.app.features.iptv.GuideRead.softly(emptyList()) { historyProgrammesOrThrow(contentId, fromMs, toMs) }

    /**
     * [historyProgrammes] that lets a database failure through. Both sources used to swallow it (`getOrDefault`, and
     * the catch-up table's soft `window`), so Record series' "never nothing here" check ([readStoredGuide]) could
     * never see a failure and saved a rule over an unreadable guide as if it had no airings.
     */
    suspend fun historyProgrammesOrThrow(contentId: String, fromMs: Long, toMs: Long): List<XtreamProgram> {
        val (account, streamId) = accountFor(contentId) ?: return emptyList()
        // An M3U channel's past is its own XMLTV guide on disk (6 h for every channel, the whole archive for a
        // catch-up one); without catch-up the past shows but has nothing to replay. See [GuideHistorySource].
        val isM3u = account.sourceType == SOURCE_TYPE_M3U_URL || account.sourceType == SOURCE_TYPE_M3U_FILE
        return GuideHistoryRead.read(
            source = GuideHistorySource.forChannel(isM3u, hasCatchUp = false),
            storedXmltv = { XmltvClient.storedWindow(account, streamId, fromMs, toMs) },
            catchUpTable = { CatchUpEpgRepository.windowOrThrow(account, streamId, fromMs, toMs) },
        )
    }

    /** The whole synopsis for the programme sheet — truncated everywhere else. */
    suspend fun programmeDescription(contentId: String, startMs: Long): String? {
        val (account, streamId) = accountFor(contentId) ?: return null
        return CatchUpEpgRepository.fullDescription(account, streamId, startMs)
    }

    /**
     * Builds the replay ask for [CatchUpDialectWalk], or null when this channel can't be replayed.
     *
     * The panel's measured clock offset (plus any manual correction) rides along: panels interpret
     * the `start` string in THEIR timezone, so a panel in another zone replays hours off what the
     * guide showed.
     */
    suspend fun catchUpRequest(contentId: String, startMs: Long, endMs: Long): CatchUpDialectWalk.Request? {
        val (account, streamId) = accountFor(contentId) ?: return null
        if (!CatchUpEpgRepository.supportsCatchUp(account)) return null
        val facts = CatchUpEpgRepository.panelFacts(account)
        return CatchUpDialectWalk.Request(
            accountId = account.id,
            // Catch-up never fails over itself — it replays from the playlist's ACTIVE server (Step 0.3).
            baseUrl = com.nuvio.app.features.iptv.PlaylistServerFailover.activeAccount(account).baseUrl,
            username = account.username,
            password = account.password,
            streamId = streamId,
            startMs = startMs,
            endMs = endMs,
            allowedOutputFormats = facts.allowedOutputFormats,
            preferM3u8 = account.catchUpPreferM3u8,
            serverOffsetMs = facts.serverOffsetMs,
        )
    }

    /**
     * Runs a candidate replay URL through the same DoH/IP-rewrite path live channels take.
     *
     * Panels 302-redirect catch-up to token-bearing edge hosts, so the resolution has to behave
     * exactly like the live one rather than handing the raw URL to the engine.
     */
    suspend fun catchUpSource(contentId: String, url: String, singleUse: Boolean = false): LiveChannelSource {
        val dnsProvider = XtreamItemRegistry.dnsProviderFor(contentId)
        val playback = resolveLivePlaybackUrl(
            url, dnsProvider,
            followRedirects = LiveLinkReconnectPolicy.allowsRedirectProbe(LiveLinkReconnectPolicy.modeFor(singleUse)),
        )
        val headers = streamHeaders(contentId, url, playback.headers)
        return LiveChannelSource(url = playback.url, headers = headers.engine, singleUseLink = singleUse, originBoundHeaders = headers.originBound)
    }

    /** Whether [contentId] belongs to a Stalker portal (its replays are minted per programme, never walked). */
    fun isStalkerPortal(contentId: String): Boolean = sourceTypeOf(contentId) == com.nuvio.app.features.iptv.SOURCE_TYPE_STALKER

    /**
     * One fresh archive create_link for the programme starting at [startMs] on [contentId]'s channel: the portal's
     * own EPG programme id is read from the stored guide, then minted. Null = no programme id (nothing to ask the
     * portal for). Every call mints a NEW single-use link: this is also what Retry runs.
     */
    suspend fun stalkerArchiveLink(contentId: String, startMs: Long): com.nuvio.app.features.iptv.stalker.StalkerArchiveAnswer? {
        val (account, streamId) = accountFor(contentId) ?: return null
        // A failed guide read THROWS (the replay's bounded mint turns it into Failed + Retry); only a guide that
        // loaded and has no such programme is "no recording".
        CatchUpEpgRepository.ensureStalkerGuide(account)
        val programmeId = CatchUpEpgRepository.windowOrThrow(account, streamId, startMs, startMs + 1L)
            .firstOrNull { it.startMs == startMs }?.programmeId
            ?: return null
        return com.nuvio.app.features.iptv.stalker.StalkerClient.createArchiveLink(account, programmeId)
    }

    /** The learned-winner memory the walks are constructed with (Xtream dialects and M3U link forms share it). */
    internal fun winnerStore(): CatchUpWinnerStore = CatchUpWinnerStore(
        accountOf = { id -> XtreamRepository.uiState.value.accounts.firstOrNull { it.id == id } },
        update = { id, edit -> XtreamRepository.updateOptions(id) { edit(it) } },
    )

    fun winnerMemory(): CatchUpDialectWalk.WinnerMemory = winnerStore()

    /** Whether [contentId] belongs to a URL/file M3U playlist (replays are built from the playlist's own catch-up). */
    fun isM3uPlaylist(contentId: String): Boolean =
        sourceTypeOf(contentId).let { it == SOURCE_TYPE_M3U_URL || it == SOURCE_TYPE_M3U_FILE }

    /**
     * The M3U replay ask for one programme on [contentId]'s channel, or null when the channel has no catch-up
     * (or the playlist is gone). The channel's own live line and `catchup-*` come from the content database;
     * the offset is the playlist's catch-up correction. Run it through [M3uReplayOpen.run] so it is bounded.
     */
    suspend fun m3uReplayRequest(contentId: String, startMs: Long, endMs: Long, nowMs: Long): M3uReplayWalk.Request? {
        val (account, streamId) = accountFor(contentId) ?: return null
        if (!account.availableOnDevice) return null
        val row = IptvContentDb.channelRow(account.id, streamId) ?: return null
        val info = row.catchUp ?: return null
        if (!CatchUpEpgRepository.supportsCatchUp(account, info)) return null
        return M3uReplayWalk.Request(
            accountId = account.id,
            info = info,
            liveUrl = row.url,
            programmeStartMs = startMs,
            programmeEndMs = endMs,
            nowMs = nowMs,
            offsetMs = XtreamCatchUp.replayOffsetMs(null, account.catchUpTimeCorrectionMinutes) ?: 0L,
        )
    }

    /**
     * The snapshot a recording keeps of [channel]: its playlist, its live line, the playlist's User-Agent and, when the
     * channel has one, how to reach its catch-up archive. Null when the playlist is gone from this device.
     * The decisions (what counts as an archive, which headers) are [RecordingChannelFactory]'s; this only reads the facts.
     */
    suspend fun recordingChannel(channel: LiveGuideChannel): com.nuvio.app.features.recordings.api.RecordingChannel? {
        val (account, streamId) = accountFor(channel.contentId) ?: return null
        if (!account.availableOnDevice) return null
        val userAgent = com.nuvio.app.features.iptv.StreamUserAgentPolicy.resolve(account)
        return when (account.sourceType) {
            com.nuvio.app.features.iptv.SOURCE_TYPE_XTREAM -> {
                val serverOffsetMs = CatchUpEpgRepository.panelFacts(account).serverOffsetMs
                val active = com.nuvio.app.features.iptv.PlaylistServerFailover.activeAccount(account)
                RecordingChannelFactory.xtream(
                    contentId = channel.contentId, accountId = account.id, name = channel.name, logo = channel.logo,
                    liveUrl = runCatching { XtreamItemRegistry.liveStreamUrlForAsync(channel.contentId) }.getOrNull()
                        ?: com.nuvio.app.features.iptv.XtreamClient.liveStreamUrl(account, streamId),
                    userAgent = userAgent, baseUrl = active.baseUrl, username = account.username, password = account.password,
                    streamId = streamId, hasArchive = channel.hasArchive, catchUpDays = channel.catchUpDays,
                    serverOffsetMs = serverOffsetMs,
                )
            }
            SOURCE_TYPE_M3U_URL, SOURCE_TYPE_M3U_FILE -> {
                val row = IptvContentDb.channelRow(account.id, streamId) ?: return null
                RecordingChannelFactory.m3u(
                    contentId = channel.contentId, accountId = account.id, name = channel.name, logo = channel.logo,
                    liveUrl = row.url, userAgent = userAgent,
                    info = row.catchUp?.takeIf { CatchUpEpgRepository.supportsCatchUp(account, it) },
                    offsetMs = XtreamCatchUp.replayOffsetMs(null, account.catchUpTimeCorrectionMinutes) ?: 0L,
                )
            }
            // Stalker links are minted per open and single-use: nothing to save from.
            else -> RecordingChannelFactory.withoutCatchUp(
                contentId = channel.contentId, accountId = account.id, name = channel.name, logo = channel.logo,
                liveUrl = "", userAgent = userAgent,
            )
        }
    }

    /** The guide row covering [atMs] on this channel, else the next one to start - what a continuing replay moves its title to. */
    suspend fun replayRowAt(contentId: String, atMs: Long): M3uReplayContinuation.Row? {
        val rows = historyProgrammes(contentId, atMs - 60_000L, atMs + 6 * 60 * 60_000L)
            .map { M3uReplayContinuation.Row(it.title, it.startMs, it.endMs) }
        return CatchUpNextProgramme.pick(rows, atMs)
    }
}

/** F03 — Move earlier / later for a pinned channel in the phone guide (null when it cannot move that way). */
/**
 * F32: Move up/down for an UNPINNED channel while the channel sort is Custom — the swap of the two
 * neighbours' sort keys inside the channel's category ([ChannelOrderPolicy.customMove]), written as
 * synced overlay positions. Null where the move is not possible (an edge, a pinned neighbour, another
 * sort mode), so the menu leaves the row out instead of offering a button that does nothing.
 */
internal object LiveGuideCustomMoves {
    fun move(
        shown: List<LiveGuideChannel>,
        overlay: Map<String, com.nuvio.app.features.iptv.overlay.ChannelOverlay>,
        sort: com.nuvio.app.features.iptv.overlay.ChannelSortMode,
        channel: LiveGuideChannel,
        delta: Int,
    ): (() -> Unit)? {
        if (sort != com.nuvio.app.features.iptv.overlay.ChannelSortMode.CUSTOM) return null
        if (channel.entityId.isBlank()) return null
        val category = shown.filter { it.categoryId == channel.categoryId }
        val slots = category.map { ch ->
            val o = overlay[ch.entityId]
            com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.Slot(
                entityId = ch.entityId,
                key = o?.position ?: ch.orderKey,
                pinned = o?.pinned == true,
            )
        }
        val writes = com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy.customMove(slots, channel.entityId, delta)
        if (writes.isEmpty()) return null
        val playlistId = XtreamItemRegistry.parseId(channel.contentId)?.accountId
        return {
            com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.setChannelPositions(playlistId, writes.toList())
        }
    }
}

internal object LiveGuidePinnedMoves {
    fun move(
        shown: List<LiveGuideChannel>,
        overlay: Map<String, com.nuvio.app.features.iptv.overlay.ChannelOverlay>,
        channel: LiveGuideChannel,
        delta: Int,
    ): (() -> Unit)? {
        val pinned = shown.map { it.entityId }.filter { it.isNotBlank() && overlay[it]?.pinned == true }.distinct()
        val entity = channel.entityId.takeIf { it.isNotBlank() } ?: return null
        val from = pinned.indexOf(entity)
        if (from < 0) return null
        val writes = com.nuvio.app.features.iptv.PinnedChannelOrder.move(pinned, entity, from + delta)
        if (writes.isEmpty()) return null
        val playlistId = com.nuvio.app.features.iptv.XtreamItemRegistry.parseId(channel.contentId)?.accountId
        return { com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.setChannelPositions(playlistId, writes) }
    }
}

/** Picks the stored-guide source for a channel's past and lets its failure through (pure; tested without a database). */
internal object GuideHistoryRead {
    suspend fun read(
        source: GuideHistorySource.Source,
        storedXmltv: suspend () -> List<XtreamProgram>,
        catchUpTable: suspend () -> List<XtreamProgram>,
    ): List<XtreamProgram> = when (source) {
        GuideHistorySource.Source.STORED_XMLTV -> storedXmltv()
        GuideHistorySource.Source.CATCHUP_TABLE -> catchUpTable()
    }
}

/**
 * What the docked guide's channel column shows for its lineup load. A failed read with nothing on screen is [Show.FAILED]
 * (message + Retry); it used to come back as an empty lineup and the column drew an empty guide. A re-run that fails
 * (an overlay edit re-reads the lineup) keeps the lineup already shown.
 */
internal object LiveGuideColumnPolicy {
    enum class Show { LINEUP, LOADING, FAILED }

    fun show(status: com.nuvio.app.features.iptv.LoadStatus, channelCount: Int): Show = when {
        channelCount > 0 -> Show.LINEUP
        status is com.nuvio.app.features.iptv.LoadStatus.Failed -> Show.FAILED
        status is com.nuvio.app.features.iptv.LoadStatus.Loading || status == com.nuvio.app.features.iptv.LoadStatus.Idle -> Show.LOADING
        // Loaded or Empty: a playlist that really has no live channels draws the (empty) grid.
        else -> Show.LINEUP
    }
}

package com.nuvio.app.features.iptv

import com.nuvio.app.core.contracts.StreamSourceGroup
import com.nuvio.app.core.contracts.StreamSourceProvider
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamStreamSource
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Fork-side [StreamSourceProvider]: the Xtream/Stalker stream lane that used to live inline in the
 * shared streams repositories. Behaviour is identical to the code it replaced — same direct-id
 * resolution, same Stalker "never serve the cache" rule (the caller nulls the direct item for a
 * Stalker source), same enabled-account match filter, same per-account XtreamStreamSource search.
 * The account is carried across the firewall only as an opaque groupId and resolved back here.
 */
internal object XtreamStreamSourceProvider : StreamSourceProvider {
    override fun isHandledId(videoId: String?): Boolean = XtreamItemRegistry.isXtreamId(videoId)

    override fun isStalkerSource(videoId: String): Boolean =
        XtreamItemRegistry.parseId(videoId)?.let { parsed ->
            XtreamRepository.uiState.value.accounts
                .firstOrNull { it.id == parsed.accountId }
                ?.sourceType == SOURCE_TYPE_STALKER
        } ?: false

    override fun directStreamItem(videoId: String): StreamItem? =
        XtreamItemRegistry.streamItemFor(videoId)

    override fun matchSourceGroups(type: String): List<StreamSourceGroup> {
        if (type != "movie" && type != "series") return emptyList()
        XtreamRepository.ensureLoaded()
        return matchTargets(XtreamRepository.uiState.value.accounts, type)
            .map { StreamSourceGroup(XtreamStreamSource.groupId(it), PlaylistAddress.displayName(it.name)) }
    }

    /**
     * Playlists that may offer matched sources for [type] ("movie" / "series"): enabled Xtream and
     * Stalker playlists whose in-app settings leave that content type on with at least one category
     * (B19). A playlist that offers nothing gets no source group at all, rather than an empty one.
     */
    internal fun matchTargets(accounts: List<XtreamAccount>, type: String): List<XtreamAccount> {
        val kind = when (type) {
            "movie" -> MatchKind.MOVIE
            "series" -> MatchKind.SERIES
            else -> return emptyList()
        }
        return accounts.filter {
            it.availableOnDevice &&
                (it.sourceType == SOURCE_TYPE_XTREAM || it.sourceType == SOURCE_TYPE_STALKER) &&
                XtreamStreamSource.offersKind(it, kind)
        }
    }

    override suspend fun resolveMatchStreams(
        sourceId: String,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
    ): List<StreamItem> {
        val accountId = sourceId.removePrefix(XtreamStreamSource.GROUP_ID_PREFIX)
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId }
            ?: return emptyList()
        return XtreamStreamSource.streamsFor(account, type, videoId, season, episode).map { StreamUserAgentPolicy.applyTo(it, account) }
    }

    override suspend fun retryMatchSource(sourceId: String, type: String) {
        val kind = when (type) {
            "movie" -> MatchKind.MOVIE
            "series" -> MatchKind.SERIES
            else -> return
        }
        val accountId = sourceId.removePrefix(XtreamStreamSource.GROUP_ID_PREFIX)
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId } ?: return
        if (account.sourceType != SOURCE_TYPE_XTREAM) return // Stalker has no catalog download to retry
        if (!XtreamTmdbResolver.catalogFailed(account.id, kind)) return
        // The viewer's own Retry (never a loop): lift the failure backoff and wait for the download. The source
        // lane bounds the wait; a slow download that outlasts it reads as "still loading", which it then is.
        XtreamTmdbResolver.clearFailureBackoff(account.id)
        XtreamTmdbResolver.ensureIndexed(account, kind, waitIfMissing = true)
    }

    override fun matchSourceBusy(sourceId: String): Flow<Boolean> {
        val accountId = sourceId.removePrefix(XtreamStreamSource.GROUP_ID_PREFIX)
        return XtreamTmdbResolver.indexing.map { accountId in it }.distinctUntilChanged()
    }

    override fun isMatchSourceId(providerAddonId: String): Boolean =
        providerAddonId.startsWith(XtreamStreamSource.GROUP_ID_PREFIX)

    override fun isDeferredUrl(url: String?): Boolean = XtreamStreamSource.isDeferred(url)

    override suspend fun resolveDeferredUrl(url: String, forceMint: Boolean): String? =
        XtreamStreamSource.resolveDeferredUrl(url, forceMint = forceMint).also { IptvPanelHosts.note(it) }

    override suspend fun resolveDeferred(url: String, forceMint: Boolean): com.nuvio.app.core.contracts.DeferredResolveResult =
        when (val r = XtreamStreamSource.resolveDeferredLink(url, forceMint = forceMint)) {
            is com.nuvio.app.features.iptv.stalker.StalkerLinkResult.Link -> {
                IptvPanelHosts.note(r.url)
                com.nuvio.app.core.contracts.DeferredResolveResult.Minted(r.url)
            }
            is com.nuvio.app.features.iptv.stalker.StalkerLinkResult.Refused ->
                com.nuvio.app.core.contracts.DeferredResolveResult.Refused(XtreamStreamSource.refusalOf(r.reason))
        }

    // A minted Stalker VOD link keeps the stream's own headers (the playlist UA override), as before 1.20.3: the
    // interface default re-points the url and nothing else (StalkerStreamIdentityPolicy).
}

package com.nuvio.app.features.iptv

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Drives the IPTV hub. Category lists (per account + section) are cached in memory so switching
 * sections/accounts is instant — no reload flash — and category items are fetched lazily, for the
 * rows scrolled into view plus a small bounded lookahead ([prefetchCategory]) so the next rows
 * arrive filled in rather than as shimmer. On launch it kicks a THROTTLED background prefetch of
 * every section's category list so the first switch is already warm; the throttle (a monotonic
 * mark) means rapidly re-foregrounding the app won't hammer the panel.
 */
/**
 * Endless-scroll window merge with a hard loop guard. The category row re-triggers loadMore on
 * every items.size change, so a window that returns rows ALREADY loaded (a stale index, or a tied
 * ORDER BY overlapping its pages) would append dupes, grow size, re-trigger, and spin forever —
 * the "category rotating on a loop" bug. Only NEW ids extend the list, and a window that adds
 * nothing new ends paging (hasMore=false) regardless of what the fetch claimed.
 */
internal fun <T> mergePagedWindow(existing: List<T>, more: List<T>, hasMore: Boolean, id: (T) -> String): Pair<List<T>, Boolean> {
    val seen = existing.mapTo(HashSet(existing.size), id)
    // B282: `add` (not `in`) so a provider page that lists one stream twice adds it once — a repeat
    // INSIDE the window is a duplicate LazyGrid key, which crashes Compose.
    val fresh = more.filter { seen.add(id(it)) }
    return (existing + fresh) to (hasMore && fresh.isNotEmpty())
}

/**
 * One fetched window: [items] as shown (divider rows already dropped), [hasMore] judged on the RAW page,
 * and [consumed] = how many RAW rows the window covered. Paging indexes the provider's rows, so the next
 * window must start at the raw count — NOT at the shown count, which drifts below it once rows are hidden.
 */
internal data class RawWindow<T>(val items: List<T>, val hasMore: Boolean, val consumed: Int)

/** A category's paging position: rows shown so far, whether more exist, and the raw offset the next window starts at. */
internal data class PagedState<T>(val items: List<T>, val hasMore: Boolean, val rawOffset: Int)

/**
 * Loads the next window(s). A window whose rows were ALL hidden adds nothing, and the row only asks for
 * more when its item count changes — so such a window must not end the load: keep going (bounded by
 * [maxEmptyWindows], and by the raw offset always advancing) until something new shows or the provider
 * runs out. [fetch] returns null when the fetch failed/timed out: stop with what we have.
 */
internal suspend fun <T> advancePaged(
    start: PagedState<T>,
    maxEmptyWindows: Int = 20,
    id: (T) -> String,
    fetch: suspend (rawOffset: Int) -> RawWindow<T>?,
): PagedState<T> {
    var state = start
    var empties = 0
    while (state.hasMore) {
        val window = fetch(state.rawOffset) ?: return state
        val (items, _) = mergePagedWindow(state.items, window.items, window.hasMore, id)
        // No raw progress means a stuck/overlapping source: stop rather than loop.
        val more = window.hasMore && window.consumed > 0
        state = PagedState(items, more, state.rawOffset + window.consumed)
        if (items.size > start.items.size || !more) return state
        if (++empties >= maxEmptyWindows) return state
    }
    return state
}

object XtreamHubRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(XtreamHubUiState())
    val uiState: StateFlow<XtreamHubUiState> = _uiState.asStateFlow()

    // Now/next EPG per live channel, kept separate from uiState so a per-channel fetch doesn't
    // recompose the whole hub. Fetched lazily as channel tiles scroll into view.
    private val _epg = MutableStateFlow<Map<String, ChannelEpg>>(emptyMap())
    val epg: StateFlow<Map<String, ChannelEpg>> = _epg.asStateFlow()
    /** Touched from the UI thread (ensureEpg), tile eviction, XMLTV ingest and the Save reset: must be thread-safe. */
    private val epgFetched = SynchronizedStringSet()

    /**
     * Bumped every time new guide data lands ([onGuideDataChanged]). Open guide surfaces (docked
     * guide, hub tiles) watch it to re-ask rows that answered empty before the data arrived — see
     * [GuideDataRefreshPolicy].
     */
    private val _guideDataGeneration = MutableStateFlow(0L)
    val guideDataGeneration: StateFlow<Long> = _guideDataGeneration.asStateFlow()

    // (accountId, section) -> category list, each carrying its own lazily-loaded items.
    // Guarded by categoryLock: several item fetches run at once and every one of them rewrites
    // this map from a background dispatcher.
    private val categoryLock = SynchronizedObject()
    private val cache = mutableMapOf<Pair<String, XtreamHubSection>, List<XtreamHubCategory>>()
    private val cacheCheckedAt = mutableMapOf<String, Long>()
    private val appliedRevisions = mutableMapOf<IptvCatalogKey, Long>()
    private val pendingHeals = mutableMapOf<Pair<String, XtreamHubSection>, Set<String>>()
    private val catalogueEpochs = mutableMapOf<String, Long>()
    private fun catalogueEpoch(id: String): Long = synchronized(categoryLock) { catalogueEpochs[id] ?: 0L }

    private fun invalidateCatalogue(accountId: String) {
        val jobs = synchronized(categoryLock) {
            cacheCheckedAt[accountId] = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
            catalogueEpochs[accountId] = (catalogueEpochs[accountId] ?: 0L) + 1L
            cache.filterKeys { it.first == accountId }.forEach { (key, rows) ->
                val failed = rows.filter { it.failed }.map { it.id }.toSet()
                pendingHeals[key] = pendingHeals[key].orEmpty() + failed
            }
            cache.keys.removeAll { it.first == accountId }
            loadedOrder.removeAll { it.accountId == accountId }
            inFlightCategories.removeAll { it.accountId == accountId }
            groupItems.keys.removeAll { it.first == accountId }
            categoryJobs.remove(accountId).orEmpty().toList()
        }
        jobs.forEach { it.cancel() }
        // F9: a refreshed catalogue re-asks whether the portal has series — the hidden tab must be able to come back.
        com.nuvio.app.features.iptv.stalker.StalkerClient.forgetSeriesVerdict(accountId)
        _uiState.update { it.copy(seriesUnavailableIds = it.seriesUnavailableIds - accountId) }
        if (_uiState.value.selectedAccountId == accountId) {
            _uiState.update { it.copy(catalogueGeneration = it.catalogueGeneration + 1L) }
        }
    }

    private fun healRows(accountId: String, section: XtreamHubSection) {
        if (!isCurrent(accountId, section)) return
        val ids = synchronized(categoryLock) { pendingHeals.remove(accountId to section).orEmpty() }
        ids.forEach { requestCategory(it, prefetch = false, explicit = true) }
    }

    init {
        scope.launch {
            _uiState.map { it.section to HubEntrySectionPolicy.entryOutcome(it.categoriesLoad, it.categories) }.distinctUntilChanged()
                .collect { (section, outcome) -> advanceEntryIfEmpty(section, outcome) }
        }
        // Lazily enriched posters (PosterEnricher) patch loaded rows in place — the DB row is
        // already updated, this just repaints cards that are on screen right now.
        scope.launch {
            com.nuvio.app.features.iptv.match.PosterEnricher.updates.collect { applyPosterUpdate(it) }
        }
        // Self-heal, event-driven (never a poll): an import the page gave up waiting on has landed, or a
        // playlist's catalog index finished building — show it, and ask the failed rows once more.
        scope.launch { IptvImportProgress.completed.collect { onCatalogLanded(it) } }

    }

    /** [accountId]'s catalog is now readable: end a failed page and re-ask its failed rows, once. */
    private fun onCatalogLanded(accountId: String) {
        invalidateCatalogue(accountId)
        synchronized(categoryLock) { groupFailures.removeAll { it.first == accountId } }
        val st = _uiState.value
        if (st.selectedAccountId == accountId) showSection(accountId, st.section)
    }
    private var lastPrefetchMark: TimeMark? = null
    private val REFRESH_TTL = 6.hours

    // --- category-item fetch bounds ---------------------------------------------------
    // A single category can be tens of MB of JSON on a real panel, so the row lookahead must never
    // turn into a fan-out: at most MAX_CONCURRENT_CATEGORY_LOADS responses are ever being parsed at
    // once, and best-effort prefetches are dropped as soon as MAX_OUTSTANDING_CATEGORY_LOADS
    // fetches are already claimed (which also makes prefetch back off by itself while the user
    // flings and the visible rows are hogging the pipe).
    /**
     * Rows per category window (item 5). A category is loaded window-by-window — first window on
     * row-compose, the next appended when the row nears its end — instead of materializing a
     * 10k-item category as one List (the reason "M3U has a DB" still bloated the heap).
     */
    private const val PAGE_SIZE = 400

    private const val MAX_CONCURRENT_CATEGORY_LOADS = 3
    private const val MAX_OUTSTANDING_CATEGORY_LOADS = 6
    private val categoryLoadGate = Semaphore(MAX_CONCURRENT_CATEGORY_LOADS)

    /**
     * How many categories keep their loaded items in memory at once.
     *
     * [cache] used to only ever grow: nothing but a profile switch or a playlist edit emptied it,
     * so a session that browsed several sections across two playlists retained every item it had
     * ever seen — and each of those items is retained a second time by [XtreamItemRegistry].
     * Past this cap the least-recently-loaded category drops its items and reloads if the user
     * scrolls back to it, which is a cheap category fetch (or a local DB read for M3U).
     */
    private const val MAX_LOADED_CATEGORIES = 40
    private val loadedOrder = ArrayDeque<CategoryKey>()

    /**
     * Categories with a fetch claimed (queued or running). This — not XtreamHubCategory.loading —
     * is the single-flight guard: the lookahead means several rows ask for the same category, and a
     * category-list refresh rebuilds the list with `loading` cleared, so that flag alone can be
     * lost mid-fetch.
     */
    private val inFlightCategories = mutableSetOf<CategoryKey>()

    /**
     * Live category-load jobs, keyed by the account that owns them.
     *
     * Measured on an S24 (HubTrace, 2026-08-16): at the moment of a playlist switch the OLD
     * provider had `inFlight=36..40` category loads holding the shared 3-permit gate, so the new
     * provider's first rows waited 5.4-6.2 s just for a permit before any network happened. The
     * jobs are cancellable and nobody is looking at their results, so a switch cancels them —
     * StreamVault's named-job discipline (guideFallbackJob?.cancel()) applied to this gate.
     */
    private val categoryJobs = mutableMapOf<String, MutableList<kotlinx.coroutines.Job>>()

    private data class CategoryKey(
        val accountId: String,
        val section: XtreamHubSection,
        val categoryId: String,
    )

    /** Sync accounts, show the current section (from cache if warm), and prefetch the rest. */
    private var overlayObserving = false
    @Volatile private var overlaySnapshot = com.nuvio.app.features.iptv.overlay.OverlaySnapshot()
    /** Re-apply the overlay to the current section when a hide/reorder edit lands (native or synced). */
    private fun observeOverlay() {
        if (overlayObserving) return
        overlayObserving = true
        com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.ensureLoaded()
        scope.launch {
            com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.uiState.collect {
                overlaySnapshot = it
                // Group membership or a channel hide may have changed: re-resolve groups when next shown.
                synchronized(categoryLock) {
                    groupItems.clear()
                    // F60: a group hide must also leave the Recently-added row, which was filtered when it loaded.
                    for ((key, rows) in cache.entries.toList()) {
                        if (rows.any { it.id == IptvRecentlyAddedPolicy.ROW_ID && it.loaded }) {
                            cache[key] = rows.map { if (it.id == IptvRecentlyAddedPolicy.ROW_ID) it.copy(items = emptyList(), loaded = false, load = LoadStatus.Idle) else it }
                        }
                    }
                }
                val st = _uiState.value
                val acc = st.selectedAccountId ?: return@collect
                showSection(acc, st.section)
            }
        }
    }

    fun ensureLoaded() {
        observeOverlay()
        XtreamRepository.ensureLoaded()
        // Warm the canonical-EPG mirror (12h TTL, no-op when fresh) — it backs the hub's
        // now/next whenever the panel's own EPG is missing.
        scope.launch { com.nuvio.app.features.epg.EpgMirrorRepository.ensureFresh() }
        val all = XtreamRepository.uiState.value.accounts
        val accounts = all.filter { it.availableOnDevice }
        val current = _uiState.value
        // Fix 1 (sticky provider): a fresh hub state (cold start, or right after resetForProfile)
        // restores the last on-screen provider + tab; a live in-memory selection is the truth.
        val remembered = if (current.selectedAccountId == null) {
            parseHubSelection(XtreamAccountStorage.loadHubSelectionJson(com.nuvio.app.features.profiles.ProfileRepository.activeProfileId))
        } else null
        val selected = resolveStickyAccount(current.selectedAccountId, remembered?.accountId, all)
        val selectedAccount = accounts.firstOrNull { it.id == selected }
        val section = if (remembered != null) {
            // UX389: the remembered tab is kept only while it is enabled and not known empty; otherwise the
            // first tab with content, Live TV first. An entry tab that then proves empty hands over (below).
            entryAdvancePending = true
            entryTried.clear()
            HubEntrySectionPolicy.initial(
                remembered = XtreamHubSection.entries.firstOrNull { it.name == remembered.section },
                enabled = enabledSections(selectedAccount),
                knownEmpty = knownEmptySections(selectedAccount),
            )
        } else {
            clampSection(selectedAccount, current.section)
        }
        _uiState.update { it.copy(accounts = accounts, hasConfiguredAccounts = all.isNotEmpty(), accountsLoaded = true, selectedAccountId = selected, section = section) }
        if (selected != null) {
            showSection(selected, section)
            maybePrefetch(selected)
        }
    }

    /**
     * Keeps the hub in step with the playlist store while it is on screen — the screen runs this
     * under `repeatOnLifecycle(RESUMED)`, so it never works for a tab nobody is looking at.
     *
     * The root tab host keeps a visited tab composed, so a one-shot load on first composition went
     * stale: a playlist added in Settings stayed invisible here until an app restart, and a removal
     * (which wipes this state via [resetForProfile]) left a blank tab. This re-syncs on entry and on
     * every change to the store's playlist list or a reset of the hub, and [hubNeedsAccountSync]
     * keeps an unchanged emission a no-op. Event-driven, local-only: it never polls or fetches by
     * itself — [ensureLoaded] only fetches what a newly shown provider needs.
     */
    suspend fun followAccounts() {
        combine(
            XtreamRepository.uiState.map { it.accounts }.distinctUntilChanged(),
            _uiState.map { it.accountsLoaded }.distinctUntilChanged(),
            IptvCatalogChanges.state,
        ) { playlists, _, revisions ->
            var invalidated = false
            revisions.forEach { (key, revision) ->
                val id = key.accountId
                if ((appliedRevisions[key] ?: 0L) != revision) {
                    invalidateCatalogue(id)
                    appliedRevisions[key] = revision
                    invalidated = true
                }
            }
            if (invalidated) ensureLoaded()
            playlists
        }
            .collect { playlists -> if (hubNeedsAccountSync(_uiState.value, playlists)) ensureLoaded() }
    }

    /**
     * UX389: true from a restored entry until the viewer picks a tab or a playlist themselves. While it holds, an
     * entry tab that proves empty ("Nothing here") hands over to the next tab with content, Live first; a tab the
     * viewer chose is never moved. Event-driven off the state (never a poll).
     */
    @Volatile private var entryAdvancePending = false
    private val entryTried = mutableSetOf<XtreamHubSection>()

    private fun enabledSections(acc: XtreamAccount?): Set<XtreamHubSection> =
        XtreamHubSection.entries.filter { acc == null || acc.typeEnabled(it.contentKey) }.toSet()

    /** Positive evidence only: a portal that reported no series. "Not loaded yet" is never listed here. */
    private fun knownEmptySections(acc: XtreamAccount?): Set<XtreamHubSection> =
        if (acc != null && acc.id in _uiState.value.seriesUnavailableIds) setOf(XtreamHubSection.SERIES) else emptySet()

    private fun advanceEntryIfEmpty(section: XtreamHubSection, outcome: HubEntrySectionPolicy.EntryOutcome) {
        if (!entryAdvancePending || section == XtreamHubSection.LIVE) return
        if (outcome != HubEntrySectionPolicy.EntryOutcome.EMPTY) {
            if (outcome == HubEntrySectionPolicy.EntryOutcome.CONTENT) entryAdvancePending = false
            return
        }
        entryTried += section
        val st = _uiState.value
        val accountId = st.selectedAccountId ?: return
        val next = HubEntrySectionPolicy.advanceFrom(section, enabledSections(accountFor(accountId)), entryTried)
        if (next == null) { entryAdvancePending = false; return }
        _uiState.update { it.copy(section = next) }
        showSection(accountId, next)
    }

    fun selectAccount(accountId: String) {
        if (_uiState.value.selectedAccountId == accountId) return
        // UX273 (DR-62): a kept Movies/Series tab that then loads Empty hands over once, exactly as on entry.
        // A Failed load is not Empty and never hands over (advanceEntryIfEmpty only reacts to EMPTY, which also
        // covers a category list whose rows all loaded with nothing: HubEntrySectionPolicy.entryOutcome).
        entryAdvancePending = true
        entryTried.clear()
        // Whatever browse work the OLD provider still has queued belongs to a screen the user just
        // left — drop it rather than let it drain ahead of the new provider (which may share the
        // same throttled host; measured on-device: Xtream posters waiting minutes behind an
        // abandoned Stalker scroll backlog).
        com.nuvio.app.features.iptv.stalker.StalkerPlaybackTraffic.onProviderSwitched()
        com.nuvio.app.core.diag.HubTrace.log("hub", "selectAccount") { "to=$accountId" }
        // The old provider's queued poster fetches and in-flight category loads are work for a
        // screen the user just left — and they hold the very gates the new provider now needs.
        com.nuvio.app.features.iptv.match.PosterEnricher.onProviderSwitched(accountId)
        cancelCategoryJobsExcept(accountId)
        val newAccount = accountFor(accountId)
        val section = HubEntrySectionPolicy.afterSwitch(
            current = _uiState.value.section,
            enabled = enabledSections(newAccount),
            knownEmpty = knownEmptySections(newAccount),
        )
        _uiState.update { it.copy(selectedAccountId = accountId, section = section) }
        rememberSelection()
        showSection(accountId, section)
        maybePrefetch(accountId)
    }

    fun selectSection(section: XtreamHubSection) {
        if (_uiState.value.section == section) return
        entryAdvancePending = false
        val accountId = _uiState.value.selectedAccountId ?: return
        _uiState.update { it.copy(section = section) }
        rememberSelection()
        showSection(accountId, section)
    }

    /** Fix 1: persist the on-screen provider + tab (device-local, per profile) for the next entry. */
    private fun rememberSelection() {
        val st = _uiState.value
        XtreamAccountStorage.saveHubSelectionJson(
            com.nuvio.app.features.profiles.ProfileRepository.activeProfileId,
            encodeHubSelection(XtreamHubSelection(accountId = st.selectedAccountId, section = st.section.name)),
        )
    }

    /** Re-fetch the current section's category list after a failed load (error-card retry). */
    fun retryCategories() {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        // User-driven retry: clear the panel breaker FIRST (WP6) so it can never fast-fail the
        // very attempt the user just asked for.
        accountFor(accountId)?.let { IptvPanelGuard.resetForAccount(it) }
        showSection(accountId, state.section)
    }

    /**
     * The empty state's Retry: a user-initiated re-ask of the same bounded load (never a timer or a
     * loop). An empty result is cached like any other, so the catalogue is dropped first or this would
     * hand the same empty list straight back; a row-level "loaded but empty" screen needs the rows
     * re-fetched too. The screen then says "Checked just now, still empty" if it comes back empty again.
     */
    fun retryEmpty() {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        accountFor(accountId)?.let { IptvPanelGuard.resetForAccount(it) }
        invalidateCatalogue(accountId)
        showSection(accountId, state.section, IptvHubEmptyPolicy.Event.USER_RETRY)
    }

    /** Show cached categories instantly, else fetch the (cheap) category list. */
    private fun showSection(accountId: String, section: XtreamHubSection, event: IptvHubEmptyPolicy.Event = IptvHubEmptyPolicy.Event.RELOAD) {
        _uiState.update { it.copy(emptyRetried = IptvHubEmptyPolicy.retriedAfter(event)) }
        val account = accountFor(accountId)
        val checked = synchronized(categoryLock) { cacheCheckedAt[accountId] }
        if (IptvCatalogFreshness.stale(checked, account?.autoRefreshHours ?: 0, com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs())) {
            invalidateCatalogue(accountId)
        }
        if (accountFor(accountId)?.typeEnabled(section.contentKey) == false) {
            // Disabled content type: never fetched, nothing shown.
            _uiState.update { it.copy(categories = emptyList(), categoriesLoad = LoadStatus.Idle, loadError = null) }
            return
        }
        val cached = cachedCategories(accountId, section)
        if (cached != null) {
            // Serve the cache, but STILL apply the personalization overlay (the cache holds the raw
            // provider list; hiding/reordering a category must show without a re-fetch).
            _uiState.update { it.copy(categories = applyCategoryOverlay(accountId, section.contentKey, cached), categoriesLoad = LoadStatus.Loaded, loadError = null) }
            return
        }
        _uiState.update { it.copy(categories = emptyList(), categoriesLoad = BoundedLoad.begin(LoadSurface.HUB_CATEGORIES), loadError = null) }
        scope.launch { fetchCategoryList(accountId, section) }
    }

    /**
     * Apply the personalization overlay to a hub category list: hidden categories removed, pinned/
     * reordered, renamed (keyed on the durable category identity). Degrades to the raw list if the
     * overlay store is momentarily unavailable. Custom-group rows are a follow-on (they need member
     * loading); the guide already carries channel-level hide/pin/order.
     */
    private fun applyCategoryOverlay(accountId: String, contentType: String, cats: List<XtreamHubCategory>): List<XtreamHubCategory> {
        // F60: the Recently-added row is the app's own row, not a provider category — the category overlay
        // (hide / rename / reorder, keyed on provider names) never touches it, and it stays on top.
        val recent = cats.firstOrNull { it.id == IptvRecentlyAddedPolicy.ROW_ID }
        if (recent != null) return listOf(recent) + applyCategoryOverlay(accountId, contentType, cats.filter { it !== recent })
        val overlaid = applyCategoryOverlayToRows(accountId, contentType, cats)
        if (contentType != CONTENT_TYPE_LIVE) return overlaid
        // F10: cleaned channel names when the user opted in for this playlist — applied BEFORE the
        // channel overlay so an explicit rename still wins.
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId }
        val shown = if (account?.cleanChannelNames == true) {
            overlaid.map { cat -> cat.copy(items = cat.items.map { it.copy(name = account.displayChannelName(it.name)) }) }
        } else {
            overlaid
        }
        // UX73 + B108: the cache holds each row's RAW provider window, and the channel overlay (hide,
        // rename, pin marker + float) is applied here, every time rows are shown. So an edit made
        // after a row loaded (from the guide, here, or the website) and its undo (un-hide, un-pin,
        // un-rename) show at once, with no re-fetch.
        val channels = overlaySnapshot.channels
        if (channels.isEmpty()) return shown
        val entities = synchronized(categoryLock) { liveEntityIds.toMap() }
        val policy = com.nuvio.app.features.iptv.overlay.IptvChannelQuickActionsPolicy
        return shown.map { cat ->
            val kept = if (isCustomGroupRow(cat.id)) {
                // Channel names are shared across rows; the group's own member order stays put.
                policy.visibleInHub(
                    cat.items, channels,
                    withName = { card, newName -> card.copy(name = newName) },
                    entityOf = { entities[it.id] },
                )
            } else {
                policy.hubRow(
                    items = cat.items,
                    overlay = channels,
                    entityOf = { entities[it.id] },
                    withName = { card, newName -> card.copy(name = newName) },
                    withPinned = { card -> card.copy(pinned = true) },
                )
            }
            if (kept === cat.items) cat else cat.copy(items = kept)
        }
    }

    /**
     * Live card id -> its canon-v1 entity id, recorded as rows load (a card's name may already carry
     * a rename, so the identity can't be re-derived from it). Lets a hide made after a row loaded
     * drop the card, and lets a long-press on a card hide it.
     */
    private val liveEntityIds = mutableMapOf<String, String>()

    private fun rememberLiveEntities(previewIds: List<String>, entityIds: List<String>) {
        synchronized(categoryLock) { previewIds.zip(entityIds).forEach { (id, entity) -> liveEntityIds[id] = entity } }
    }

    /** UX36: the hide target for a live card in the hub, or null when its identity isn't known here. */
    internal fun hideTargetFor(contentId: String): com.nuvio.app.features.iptv.overlay.IptvChannelQuickActionsPolicy.HideTarget? {
        val entity = synchronized(categoryLock) { liveEntityIds[contentId] }
        return com.nuvio.app.features.iptv.overlay.IptvChannelQuickActionsPolicy.hideTarget(
            entity, XtreamItemRegistry.parseId(contentId)?.accountId,
        )
    }

    private fun applyCategoryOverlayToRows(accountId: String, contentType: String, cats: List<XtreamHubCategory>): List<XtreamHubCategory> {
        val overlay = overlaySnapshot.categories
        // F02: custom groups are rows of channels, listed above the provider categories of Live TV.
        // (No editor makes movie or series groups.)
        val groups = if (contentType == CONTENT_TYPE_LIVE) {
            com.nuvio.app.features.iptv.overlay.IptvCustomGroupPolicy.groupsFor(accountId, contentType, overlaySnapshot.groups)
        } else {
            emptyList()
        }
        // F32: the viewer's category ("folder") sort. CUSTOM with no edits is provider order.
        // Scoped to Live TV (the "live" prefs row); movie and series categories keep their own order.
        val sort = if (contentType == CONTENT_TYPE_LIVE) overlaySnapshot.listPrefs.categorySort else com.nuvio.app.features.iptv.overlay.ChannelSortMode.CUSTOM
        if (overlay.isEmpty() && groups.isEmpty() && sort != com.nuvio.app.features.iptv.overlay.ChannelSortMode.ALPHABETICAL) return cats
        val tagged = cats.mapIndexed { i, c ->
            com.nuvio.app.features.iptv.overlay.IptvCategoryOverlayPolicy.TaggedCategory(
                com.nuvio.app.features.iptv.identity.IptvIdentity.categoryKey(accountId, contentType, c.name), i, c.id, c.name,
            )
        }
        val displayed = com.nuvio.app.features.iptv.overlay.IptvCategoryOverlayPolicy.displayed(tagged, overlay, groups, sort)
        val byId = cats.associateBy { it.id }
        return displayed.mapNotNull { d ->
            if (d.custom) {
                val rowId = com.nuvio.app.features.iptv.overlay.IptvCustomGroupPolicy.rowId(d.id)
                val items = groupItems[accountId to rowId]
                val failed = (accountId to rowId) in groupFailures
                XtreamHubCategory(
                    rowId, d.name, items = items.orEmpty(), loaded = items != null, hasMore = false,
                    load = when {
                        items != null -> if (items.isEmpty()) LoadStatus.Empty else LoadStatus.Loaded
                        failed -> LoadStatus.Failed(timedOut = false)
                        else -> LoadStatus.Idle
                    },
                )
            } else {
                byId[d.id]?.copy(name = d.name)
            }
        }
    }

    /** accountId to group row id -> the group's resolved channels; dropped whenever the overlay changes. */
    private val groupItems = mutableMapOf<Pair<String, String>, List<MetaPreview>>()
    private val groupLoads = mutableSetOf<Pair<String, String>>()
    private val groupFailures = mutableSetOf<Pair<String, String>>()

    /** F02: resolve a custom group's members against the playlist's lineup, then repaint the section. */
    private fun loadGroupRow(accountId: String, rowId: String, explicit: Boolean = false) {
        val key = accountId to rowId
        val claimed = synchronized(categoryLock) {
            // A failed group row waits for its Retry (or a finished import) — never a re-ask per recomposition.
            if (key in groupFailures && !explicit) false else key !in groupItems && groupLoads.add(key)
        }
        if (!claimed) return
        synchronized(categoryLock) { groupFailures.remove(key) }
        scope.launch {
            try {
                val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId } ?: return@launch
                val groupId = com.nuvio.app.features.iptv.overlay.IptvCustomGroupPolicy.groupIdOf(rowId) ?: return@launch
                val group = overlaySnapshot.groups.firstOrNull { it.id == groupId } ?: return@launch
                // The group's members only: the STORED lineup is streamed a page at a time (IptvStoredLineup) and a row is
                // kept when its identity is one of the group's. This used to read the whole lineup from the shared
                // search pool and key all of it by identity. An unreadable lineup is Failed (Retry), never an empty group.
                val wanted = group.memberEntityIds.toHashSet()
                val lineup = BoundedLoad.run(LoadSurface.HUB_ROW, report = mapOf("source_type" to account.sourceType, "row" to "group")) {
                    val byEntity = HashMap<String, XtreamChannel>()
                    if (wanted.isNotEmpty()) IptvStoredLineup.forEachOrThrow(account) { ch ->
                        val entity = com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(account.id, ch.name, ch.epgChannelId)
                        if (entity in wanted) byEntity[entity] = ch
                    }
                    byEntity
                }
                val index = lineup.valueOrNull() ?: run {
                    synchronized(categoryLock) { groupFailures.add(key) }
                    val st = _uiState.value
                    if (st.selectedAccountId == accountId) showSection(accountId, st.section)
                    return@launch
                }
                val members = com.nuvio.app.features.iptv.overlay.IptvCustomGroupPolicy.members(group, index, overlaySnapshot.channels)
                members.forEach { XtreamItemRegistry.registerChannel(account.id, it) }
                val previews = members.map { it.toMetaPreview(account.id) }
                rememberLiveEntities(
                    previews.map { it.id },
                    members.map { com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(account.id, it.name, it.epgChannelId) },
                )
                synchronized(categoryLock) { groupItems[key] = previews.distinctBy { it.id } }
                val st = _uiState.value
                if (st.selectedAccountId == accountId) showSection(accountId, st.section)
            } finally {
                synchronized(categoryLock) { groupLoads.remove(key) }
            }
        }
    }

    /** True for a custom group's row (it is managed on the website, not hidden from here). */
    fun isCustomGroupRow(categoryId: String): Boolean =
        com.nuvio.app.features.iptv.overlay.IptvCustomGroupPolicy.groupIdOf(categoryId) != null

    /**
     * A fetched LIVE window of the hub, as the row cache keeps it: RAW (provider order, provider
     * names, nothing hidden, no pin marker). The channel overlay is applied when rows are shown
     * ([applyCategoryOverlay] -> IptvChannelQuickActionsPolicy.hubRow), so an un-pin, un-rename or
     * un-hide made after the row loaded shows without a re-fetch (B108, K9). Paging indexes the
     * provider's RAW rows: [RawWindow.consumed] counts them, so rows hidden from the shown list (divider
     * rows) never shift the next window's offset.
     * Records each card's canon-v1 identity on the way through; [entityIds] is parallel to
     * [previews] (same order/length).
     */
    private fun rawLiveWindow(entityIds: List<String>, previews: List<MetaPreview>): List<MetaPreview> {
        rememberLiveEntities(previews.map { it.id }, entityIds)
        return previews
    }

    private suspend fun fetchCategoryList(accountId: String, section: XtreamHubSection) {
        val epoch = catalogueEpoch(accountId)
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId } ?: run {
            // The playlist went away mid-load: end the skeleton (this return used to leave it up forever).
            if (isCurrent(accountId, section)) {
                _uiState.update { it.copy(categoriesLoad = LoadStatus.Failed(timedOut = false), loadError = IptvLoadFailurePolicy.classify(null)) }
            }
            return
        }
        // Xtream reads its section rows from the local catalog once it's built (P7, item 4) —
        // no per-session category fetch. Index absent (first run): fall through to the live
        // API below and kick the build so the NEXT visit is local.
        if (account.sourceType == SOURCE_TYPE_XTREAM) {
            XtreamTmdbResolver.warmUp(listOf(account))
            // Legit fallback: an unreadable local index falls through to the live API below (its failure ends Failed).
            val stored = runCatching { XtreamMatchIndex.categoriesFor(account.id, section.matchKind) }.getOrDefault(emptyList())
            if (stored.isNotEmpty()) {
                if (catalogueEpoch(accountId) != epoch) return
                // F60: the Recently-added row leads Movies/Series when the provider's own stamps support one.
                val recentRow = recentlyAddedRowFor(account, section)
                val merged = synchronized(categoryLock) {
                    if ((catalogueEpochs[accountId] ?: 0L) != epoch) return
                    val previous = cache[accountId to section].orEmpty().associateBy { it.id }
                    val provider = stored.map { (id, name) ->
                        val old = previous[id]
                        XtreamHubCategory(id, name, items = old?.items ?: emptyList(), loaded = old?.loaded ?: false, hasMore = old?.hasMore ?: false, rawOffset = old?.rawOffset ?: 0)
                    }
                    val next = listOfNotNull(recentRow?.let { row ->
                        previous[row.id]?.let { old -> row.copy(items = old.items, loaded = old.loaded, load = if (old.loaded) old.load else LoadStatus.Idle) } ?: row
                    }) + provider
                    cache[accountId to section] = next
                    next
                }
                val shown = applyCategoryOverlay(account.id, section.contentKey, merged)
                if (isCurrent(accountId, section)) {
                    _uiState.update { it.copy(categories = shown, categoriesLoad = LoadStatus.Loaded, loadError = null) }
                    healRows(accountId, section)
                }
                return
            }
            XtreamTmdbResolver.warmUp(listOf(account))
        }
        val client = IptvClient.forAccount(account)   // xtream -> XtreamClient, m3u_url -> M3UClient
        // Bounded (BoundedLoad): a provider that never answers — or trickles bytes so no socket timeout
        // ever fires — ends as the error card with Retry. For M3U/Stalker this call IS the playlist
        // import: its progress keeps the deadline open, and if the deadline still passes the import keeps
        // running and IptvImportProgress.completed brings the page back when it lands.
        val outcome = BoundedLoad.run(
            surface = LoadSurface.HUB_CATEGORIES,
            progress = IptvImportProgress.of(account.id),
            onProgress = { loading ->
                if (isCurrent(accountId, section)) _uiState.update { it.copy(categoriesLoad = loading) }
            },
            isEmpty = { it.isEmpty() },
            cancelOnTimeout = account.sourceType == SOURCE_TYPE_XTREAM,
            report = mapOf("source_type" to account.sourceType, "section" to section.name.lowercase()),
        ) {
            when (section) {
                XtreamHubSection.LIVE -> client.liveCategories(account)
                XtreamHubSection.MOVIES -> client.vodCategories(account)
                XtreamHubSection.SERIES -> client.seriesCategories(account)
            }.getOrThrow()
        }
        if (catalogueEpoch(accountId) != epoch) return
        var seriesAbsent = false
        if (section == XtreamHubSection.SERIES && account.sourceType == SOURCE_TYPE_STALKER) {
            // UX147: the series probe has settled; a portal with positive "no series" evidence loses the tab.
            val absent = com.nuvio.app.features.iptv.stalker.StalkerClient.seriesAbsent(account)
            seriesAbsent = absent
            _uiState.update { it.copy(seriesUnavailableIds = XtreamHubSections.withSeriesAbsent(it.seriesUnavailableIds, accountId, absent)) }
        }
        val fresh = outcome.valueOrNull() ?: run {
            // Failed fetch: keep any warm cache, but if there's none the section would otherwise spin
            // forever — surface an error so the user knows the portal is unreachable, not just slow.
            // The throwable is CLASSIFIED rather than discarded: a WAF block and a portal that
            // refused this device are both reachable portals, and saying otherwise sends the viewer
            // to debug their provider's uptime instead of the thing that is actually wrong.
            if (isCurrent(accountId, section) && cachedCategories(accountId, section) == null) {
                val failure = IptvLoadFailurePolicy.classify(
                    (outcome as? LoadOutcome.Failed)?.error,
                    // The server that actually failed last (Step 0.3b) — with backups that is not always the main one.
                    host = IptvPanelGuard.panelOriginUrlOf(account, PlaylistServerFailover.lastFailedServerUrl(account) ?: account.baseUrl),
                    // "No series" only when the whole probe agreed (a failed follow-up vod probe is a plain failure).
                    forSeriesSection = section == XtreamHubSection.SERIES && seriesAbsent,
                )
                _uiState.update { it.copy(categoriesLoad = outcome.status, loadError = failure) }
            } else if (isCurrent(accountId, section)) {
                // A warm cache is on screen: it stays, and the skeleton (if any) ends.
                _uiState.update { it.copy(categoriesLoad = LoadStatus.Loaded) }
            }
            return
        }
        if (catalogueEpoch(accountId) != epoch) return
        // Merge: carry over already-loaded items for categories that still exist.
        val merged = synchronized(categoryLock) {
            if ((catalogueEpochs[accountId] ?: 0L) != epoch) return
            val previous = cache[accountId to section].orEmpty().associateBy { it.id }
            val next = fresh.map { cat ->
                val old = previous[cat.id]
                XtreamHubCategory(cat.id, cat.name, items = old?.items ?: emptyList(), loaded = old?.loaded ?: false)
            }
            cache[accountId to section] = next
            next
        }
        val shown = applyCategoryOverlay(account.id, section.contentKey, merged)
        if (isCurrent(accountId, section)) {
            _uiState.update { it.copy(categories = shown, categoriesLoad = outcome.status, loadError = null) }
            healRows(accountId, section)
        }
    }

    /** Lazily fetch one category's items (called when its row first composes). */
    fun loadCategory(categoryId: String) {
        requestCategory(categoryId, prefetch = false)
    }

    /** The failed row's Retry: the one way (besides a finished import) a failed row is asked again. */
    fun retryCategory(categoryId: String) {
        val state = _uiState.value
        state.selectedAccountId?.let { id -> accountFor(id)?.let { IptvPanelGuard.resetForAccount(it) } }
        requestCategory(categoryId, prefetch = false, explicit = true)
    }

    /**
     * Warm a category the user hasn't scrolled to yet, so its row lands with real posters and names
     * instead of shimmer. Best-effort by design: dropped whenever enough fetches are already
     * outstanding, so flinging through hundreds of categories can never queue unbounded work.
     */
    fun prefetchCategory(categoryId: String) {
        requestCategory(categoryId, prefetch = true)
    }

    private fun requestCategory(categoryId: String, prefetch: Boolean, explicit: Boolean = false) {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        val section = state.section
        if (isCustomGroupRow(categoryId)) {
            loadGroupRow(accountId, categoryId, explicit)
            return
        }
        val category = cachedCategories(accountId, section)?.firstOrNull { it.id == categoryId } ?: return
        if (category.loaded) return
        // A failed row is re-asked only by its Retry or a finished import — composing it again (a scroll)
        // must not turn a dead provider into a request loop.
        if (category.failed && !explicit) return
        val key = CategoryKey(accountId, section, categoryId)
        // Claim the fetch atomically: a visible row always gets one, a prefetch only while the pipe
        // has room.
        val claimed = synchronized(categoryLock) {
            when {
                key in inFlightCategories -> false
                prefetch && inFlightCategories.size >= MAX_OUTSTANDING_CATEGORY_LOADS -> false
                else -> inFlightCategories.add(key)
            }
        }
        if (!claimed) return
        com.nuvio.app.core.diag.HubTrace.log("category", "claimed") { "cat=$categoryId prefetch=$prefetch inFlight=${inFlightCategories.size}" }
        val epoch = catalogueEpoch(accountId)
        val job = scope.launch {
            var completed = false
            val tClaim = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
            try {
                categoryLoadGate.withPermit {
                    com.nuvio.app.core.diag.HubTrace.log("category", "gotPermit") {
                        "cat=$categoryId waited=${com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() - tClaim}ms"
                    }
                    // The row's deadline starts with its permit: rows queued behind the 3 slots are
                    // waiting on us, not on the provider.
                    updateCategory(accountId, section, categoryId, epoch) { it.copy(load = BoundedLoad.begin(LoadSurface.HUB_ROW)) }
                    val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId }
                    val outcome = BoundedLoad.run(
                        surface = LoadSurface.HUB_ROW,
                        isEmpty = { it.items.isEmpty() },
                        report = mapOf("source_type" to (account?.sourceType ?: "unknown"), "section" to section.name.lowercase()),
                    ) {
                        if (account == null) RawWindow(emptyList<MetaPreview>(), false, 0)
                        else fetchWindow(account, section, categoryId, offset = 0, prefetch = prefetch)
                    }
                    com.nuvio.app.core.diag.HubTrace.log("category", "fetched") {
                        "cat=$categoryId outcome=${outcome.status} total=${com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() - tClaim}ms"
                    }
                    if (catalogueEpoch(accountId) != epoch) return@withPermit
                    val window = outcome.valueOrNull()
                    if (window == null) {
                        // Failed or timed out: the row stays, with Retry — a failure used to read as an
                        // empty category and the row vanished for the session.
                        updateCategory(accountId, section, categoryId, epoch) { it.copy(loaded = false, load = outcome.status) }
                    } else {
                        val items = window.items
                        // Dedup the initial window by id BEFORE it becomes Lazy-list keys: a provider
                        // can return the same stream_id twice in one page, and a duplicate Compose `key`
                        // is a hard crash (a message-less SIGABRT on iOS, `Key … already used` on Android).
                        // Appended pages are already deduped by mergePagedWindow; the initial window was the gap.
                        updateCategory(accountId, section, categoryId, epoch) {
                            it.copy(items = items.distinctBy { it.id }, loaded = true, load = outcome.status, hasMore = window.hasMore, rawOffset = window.consumed)
                        }
                        noteLoadedAndEvict(key)
                    }
                    completed = true
                }
            } finally {
                synchronized(categoryLock) { if (catalogueEpoch(accountId) == epoch) inFlightCategories.remove(key) }
                // Never strand a row as permanently "loading" if the fetch was cancelled.
                if (!completed && catalogueEpoch(accountId) == epoch) updateCategory(accountId, section, categoryId, epoch) { it.copy(load = LoadStatus.Idle) }
            }
        }
        synchronized(categoryLock) { categoryJobs.getOrPut(accountId) { mutableListOf() }.add(job) }
        job.invokeOnCompletion { synchronized(categoryLock) { categoryJobs[accountId]?.remove(job) } }
    }

    /**
     * Cancels category loads belonging to providers other than [keepAccountId].
     *
     * They hold the shared category gate and nobody is waiting on their results; leaving them to
     * finish is what made a switched-to playlist wait ~5.5 s for its first permit.
     */
    private fun cancelCategoryJobsExcept(keepAccountId: String) {
        val doomed = synchronized(categoryLock) {
            val others = categoryJobs.filterKeys { it != keepAccountId }
            others.keys.forEach { categoryJobs.remove(it) }
            others.values.flatten()
        }
        doomed.forEach { it.cancel() }
        com.nuvio.app.core.diag.HubTrace.log("category", "cancelledOld") { "keep=$keepAccountId n=${doomed.size}" }
    }

    /**
     * Appends the next window to an already-loaded category (item 5) — called by the row when it
     * nears its end. Single-flight per key, best-effort.
     */
    fun loadMore(categoryId: String) {
        val state = _uiState.value
        val accountId = state.selectedAccountId ?: return
        val section = state.section
        val category = cachedCategories(accountId, section)?.firstOrNull { it.id == categoryId } ?: return
        if (!category.loaded || !category.hasMore || category.loading) return
        val key = CategoryKey(accountId, section, categoryId)
        val claimed = synchronized(categoryLock) {
            if (key in inFlightCategories) false else inFlightCategories.add(key)
        }
        if (!claimed) return
        val epoch = catalogueEpoch(accountId)
        scope.launch {
            try {
                val account = accountFor(accountId) ?: return@launch
                val current = cachedCategories(accountId, section)?.firstOrNull { it.id == categoryId } ?: return@launch
                // Page on the RAW row count (rows hidden from the shown list still occupy provider offsets);
                // a category that did not come from a paged window has no raw count, so its shown count stands.
                val start = PagedState(current.items, current.hasMore, if (current.rawOffset > 0) current.rawOffset else current.items.size)
                val next = advancePaged(start, id = { it.id }) { raw ->
                    BoundedLoad.run(LoadSurface.HUB_ROW) { fetchWindow(account, section, categoryId, raw) }.valueOrNull()
                }
                if (catalogueEpoch(accountId) != epoch) return@launch
                updateCategory(accountId, section, categoryId, epoch) { cat ->
                    // Merge only what is new onto the CURRENT row (a poster update may have patched items meanwhile).
                    val added = next.items.drop(start.items.size)
                    cat.copy(items = mergePagedWindow(cat.items, added, next.hasMore) { it.id }.first, hasMore = next.hasMore, rawOffset = next.rawOffset)
                }
            } finally {
                synchronized(categoryLock) { if (catalogueEpoch(accountId) == epoch) inFlightCategories.remove(key) }
            }
        }
    }

    /**
     * One window of a category's items, per source (item 4+5), registered as a batch:
     *  - Xtream w/ built catalog: local index window; stream URLs rebuilt from creds.
     *  - Xtream first-run (no index yet): the old full network fetch, once, kept to one window.
     *  - M3U + the Stalker live lineup: paged reads over IptvContentDb.
     *  - Stalker VOD/series: ONE portal page per window (B294), advanced by raw offset as the row scrolls.
     */
    private suspend fun fetchWindow(
        account: XtreamAccount,
        section: XtreamHubSection,
        categoryId: String,
        offset: Int,
        prefetch: Boolean = false,
    ): RawWindow<MetaPreview> {
        val accountId = account.id
        if (categoryId == IptvRecentlyAddedPolicy.ROW_ID) return recentlyAddedWindow(account, section, offset, prefetch)
        when (account.sourceType) {
            SOURCE_TYPE_XTREAM -> {
                val kind = section.matchKind
                if (XtreamMatchIndex.builtAt(accountId, kind) != null) {
                    val rows = XtreamMatchIndex.itemsFor(accountId, kind, categoryId, offset, PAGE_SIZE + 1)
                    // B179: hasMore is judged on the RAW window; divider rows are dropped from what is shown
                    // (the next window starts at the RAW rows consumed, see RawWindow, so hidden rows never shift it).
                    val page = rows.take(PAGE_SIZE).let { raw ->
                        if (section != XtreamHubSection.LIVE) raw
                        else ChannelSeparatorPolicy.withoutSeparators(raw, { it.name }, { it.epgId }, { it.hasArchive })
                    }
                    // Panels that ship no icons in the bulk list (or rows indexed before artwork
                    // was known) get filled lazily: ask get_vod_info per null row, in list order,
                    // while the user is on this window. Results land in the DB + patch in via
                    // the PosterEnricher.updates collector below.
                    page.filter { it.poster == null }.map { it.sid }
                        .takeIf { it.isNotEmpty() }
                        ?.let { com.nuvio.app.features.iptv.match.PosterEnricher.enqueue(account, kind, it, prioritize = !prefetch) }
                    val resolved = resolveIndexed(account, section, page)
                    XtreamItemRegistry.registerAll(resolved)
                    val previews = resolved.map { it.toMetaPreview() }
                    // LIVE hub rows: record each card's identity for the display-time overlay; page + previews are 1:1.
                    val shown = if (section == XtreamHubSection.LIVE) {
                        val entityIds = page.map {
                            com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(accountId, it.name, it.epgId)
                        }
                        rawLiveWindow(entityIds, previews)
                    } else previews
                    return RawWindow(shown, rows.size > PAGE_SIZE, rows.take(PAGE_SIZE).size)
                }
                // No index yet (first run): the old whole-category fetch — the build is warming.
                // Keep only the first window of it: registering a 10k-item category (rows +
                // registry + Compose state) was a first-launch heap spike, and the index that is
                // building right now serves the full set with real paging once categories reload
                // (eviction, section switch, or next visit).
                if (offset > 0) return RawWindow(emptyList(), false, 0)
                val client = IptvClient.forAccount(account)
                return (when (section) {
                    XtreamHubSection.LIVE -> client.liveChannels(account, categoryId).getOrThrow().take(PAGE_SIZE).let { rows ->
                        XtreamItemRegistry.registerAll(rows.map { XtreamItemRegistry.resolvedChannel(accountId, it) })
                        val entityIds = rows.map {
                            com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(accountId, it.name, it.epgChannelId)
                        }
                        rawLiveWindow(entityIds, rows.map { it.toMetaPreview(accountId) })
                    }
                    XtreamHubSection.MOVIES -> client.vodMovies(account, categoryId).getOrThrow().take(PAGE_SIZE).let { rows ->
                        XtreamItemRegistry.registerAll(rows.map { XtreamItemRegistry.resolvedMovie(accountId, it) })
                        rows.map { it.toMetaPreview(accountId) }
                    }
                    XtreamHubSection.SERIES -> client.series(account, categoryId).getOrThrow().take(PAGE_SIZE).let { rows ->
                        XtreamItemRegistry.registerAll(rows.map { XtreamItemRegistry.resolvedSeries(accountId, it) })
                        rows.map { it.toMetaPreview(accountId) }
                    }
                }).let { RawWindow(it, false, it.size) }
            }
            SOURCE_TYPE_STALKER -> {
                if (section == XtreamHubSection.LIVE) {
                    val rows = com.nuvio.app.features.iptv.stalker.StalkerClient
                        .liveChannelsPage(account, categoryId, offset, PAGE_SIZE + 1)
                    val page = ChannelSeparatorPolicy.withoutSeparators(rows.take(PAGE_SIZE), { it.name }, { it.epgChannelId }, { it.hasArchive })
                    XtreamItemRegistry.registerAll(page.map { XtreamItemRegistry.resolvedChannel(accountId, it) })
                    val entityIds = page.map {
                        com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(accountId, it.name, it.epgChannelId)
                    }
                    return RawWindow(rawLiveWindow(entityIds, page.map { it.toMetaPreview(accountId) }), rows.size > PAGE_SIZE, rows.take(PAGE_SIZE).size)
                }
                // B294: ONE portal page per window (the row asks for the next as it scrolls) - the old
                // 70-row read paged five times behind the session's two request slots and timed out.
                return when (section) {
                    XtreamHubSection.MOVIES -> com.nuvio.app.features.iptv.stalker.StalkerClient.vodMoviesWindow(account, categoryId, offset).let { window ->
                        XtreamItemRegistry.registerAll(window.items.map { XtreamItemRegistry.resolvedMovie(accountId, it) })
                        RawWindow(window.items.map { it.toMetaPreview(accountId) }, window.hasMore, window.consumed)
                    }
                    else -> com.nuvio.app.features.iptv.stalker.StalkerClient.seriesWindow(account, categoryId, offset).let { window ->
                        XtreamItemRegistry.registerAll(window.items.map { XtreamItemRegistry.resolvedSeries(accountId, it) })
                        RawWindow(window.items.map { it.toMetaPreview(accountId) }, window.hasMore, window.consumed)
                    }
                }
            }
            else -> {
                // M3U: ensure the catalog, then a paged indexed read.
                M3UClient.ensureIngested(account)
                return when (section) {
                    XtreamHubSection.LIVE -> M3UClient.liveChannelsPage(account, categoryId, offset, PAGE_SIZE + 1).let { rows ->
                        val page = ChannelSeparatorPolicy.withoutSeparators(rows.take(PAGE_SIZE), { it.name }, { it.epgChannelId }, { it.hasArchive })
                        XtreamItemRegistry.registerAll(page.map { XtreamItemRegistry.resolvedChannel(accountId, it) })
                        val entityIds = page.map {
                            com.nuvio.app.features.iptv.identity.IptvIdentity.entityId(accountId, it.name, it.epgChannelId)
                        }
                        RawWindow(rawLiveWindow(entityIds, page.map { it.toMetaPreview(accountId) }), rows.size > PAGE_SIZE, rows.take(PAGE_SIZE).size)
                    }
                    XtreamHubSection.MOVIES -> M3UClient.vodMoviesPage(account, categoryId, offset, PAGE_SIZE + 1).let { rows ->
                        val page = rows.take(PAGE_SIZE)
                        XtreamItemRegistry.registerAll(page.map { XtreamItemRegistry.resolvedMovie(accountId, it) })
                        RawWindow(page.map { it.toMetaPreview(accountId) }, rows.size > PAGE_SIZE, page.size)
                    }
                    XtreamHubSection.SERIES -> M3UClient.seriesPage(account, categoryId, offset, PAGE_SIZE + 1).let { rows ->
                        val page = rows.take(PAGE_SIZE)
                        XtreamItemRegistry.registerAll(page.map { XtreamItemRegistry.resolvedSeries(accountId, it) })
                        RawWindow(page.map { it.toMetaPreview(accountId) }, rows.size > PAGE_SIZE, page.size)
                    }
                }
            }
        }
    }

    /** Index rows -> resolved items (stream URLs rebuilt from the account), one shape for every Xtream window. */
    private fun resolveIndexed(account: XtreamAccount, section: XtreamHubSection, page: List<com.nuvio.app.features.iptv.match.IndexedItem>): List<XtreamResolvedItem> {
        val accountId = account.id
        return page.map { r ->
            when (section) {
                XtreamHubSection.LIVE -> XtreamResolvedItem(
                    XtreamItemRegistry.liveId(accountId, r.sid), accountId, XtreamKind.LIVE,
                    r.name, XtreamClient.liveStreamUrl(account, r.sid), logo = r.poster, streamType = "live",
                )
                XtreamHubSection.MOVIES -> XtreamResolvedItem(
                    XtreamItemRegistry.vodId(accountId, r.sid), accountId, XtreamKind.VOD,
                    r.name, XtreamClient.movieStreamUrl(account, r.sid, r.ext ?: "mp4"), poster = r.poster,
                )
                XtreamHubSection.SERIES -> XtreamResolvedItem(
                    XtreamItemRegistry.seriesId(accountId, r.sid), accountId, XtreamKind.SERIES,
                    r.name, null, poster = r.poster,
                )
            }
        }
    }

    /**
     * F60: the Recently-added row for [section] of [account], or null when there is no honest signal for one:
     * not an Xtream playlist (M3U has no stamps; Stalker is stored page by page), Live, a section the playlist
     * offers nothing of, no stamped title inside the window, or a catalog-wide restamp. Two local indexed reads.
     */
    private suspend fun recentlyAddedRowFor(account: XtreamAccount, section: XtreamHubSection): XtreamHubCategory? {
        if (account.sourceType != SOURCE_TYPE_XTREAM || section == XtreamHubSection.LIVE) return null
        if (!com.nuvio.app.features.iptv.match.IptvSourceCategoryPolicy.offers(account, section.contentKey)) return null
        val kind = section.matchKind
        val window = IptvRecentlyAddedPolicy.window(com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs())
        val offered = runCatching {
            val inWindow = XtreamMatchIndex.addedCountBetween(account.id, kind, window.fromMs, window.toMs)
            IptvRecentlyAddedPolicy.offersRow(XtreamMatchIndex.indexedCount(account.id, kind) ?: 0, inWindow)
        }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            false
        }
        if (!offered) return null
        return XtreamHubCategory(IptvRecentlyAddedPolicy.ROW_ID, recentlyAddedTitle(section))
    }

    /** English fallback title (Apple TV shows it as is; the Compose hub swaps in its localized string by row id). */
    internal fun recentlyAddedTitle(section: XtreamHubSection): String =
        if (section == XtreamHubSection.SERIES) "Recently updated" else "Recently added"

    /**
     * F60: the row's one window — the provider's newest stamped titles, minus adult titles, hidden groups and the
     * playlist's excluded categories (IptvRecentlyAddedPolicy.select). Local reads only; a failure propagates so the
     * row shows Retry rather than reading as "nothing new".
     */
    private suspend fun recentlyAddedWindow(account: XtreamAccount, section: XtreamHubSection, offset: Int, prefetch: Boolean): RawWindow<MetaPreview> {
        if (offset > 0 || account.sourceType != SOURCE_TYPE_XTREAM || section == XtreamHubSection.LIVE) return RawWindow(emptyList(), false, 0)
        val kind = section.matchKind
        val nowMs = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
        val window = IptvRecentlyAddedPolicy.window(nowMs)
        val candidates = XtreamMatchIndex.addedBetween(account.id, kind, window.fromMs, window.toMs, IptvRecentlyAddedPolicy.SCAN_LIMIT)
            .map { IptvRecentlyAddedPolicy.Candidate(it.sid, it.addedAtMs, it.categoryId, it.adult) }
        val overlay = overlaySnapshot.categories
        val hidden = if (overlay.values.none { it.hidden }) emptySet() else {
            val names = XtreamMatchIndex.categoriesFor(account.id, kind).map { (id, name) -> com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy.NamedCategory(id, name) }
            com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy.hiddenCategoryIds(account.id, section.contentKey, names, overlay)
        }
        val chosen = IptvRecentlyAddedPolicy.select(candidates, nowMs, hidden, allowedBySelection = { account.allowsCategory(section.contentKey, it) })
        val rows = XtreamMatchIndex.itemsBySid(account.id, kind, chosen.map { it.sid })
        rows.filter { it.poster == null }.map { it.sid }
            .takeIf { it.isNotEmpty() }
            ?.let { com.nuvio.app.features.iptv.match.PosterEnricher.enqueue(account, kind, it, prioritize = !prefetch) }
        val resolved = resolveIndexed(account, section, rows)
        XtreamItemRegistry.registerAll(resolved)
        return RawWindow(resolved.map { it.toMetaPreview() }, false, rows.size)
    }

    /** Background-refresh every section's category list on launch, throttled to once per TTL. */
    private fun maybePrefetch(accountId: String) {
        val mark = lastPrefetchMark
        if (mark != null && mark.elapsedNow() < REFRESH_TTL) return
        lastPrefetchMark = TimeSource.Monotonic.markNow()
        scope.launch {
            val account = accountFor(accountId)
            for (section in XtreamHubSection.entries) {
                if (account?.typeEnabled(section.contentKey) == false) continue  // disabled type: skip fetch
                fetchCategoryList(accountId, section)
            }
        }
    }

    /** Keep the shown section one the account actually has enabled. */
    private fun clampSection(account: XtreamAccount?, wanted: XtreamHubSection): XtreamHubSection {
        if (account == null || account.typeEnabled(wanted.contentKey)) return wanted
        return XtreamHubSection.entries.firstOrNull { account.typeEnabled(it.contentKey) } ?: wanted
    }

    private val XtreamHubSection.matchKind: MatchKind
        get() = when (this) {
            XtreamHubSection.LIVE -> MatchKind.LIVE
            XtreamHubSection.MOVIES -> MatchKind.MOVIE
            XtreamHubSection.SERIES -> MatchKind.SERIES
        }

    private fun accountFor(accountId: String?): XtreamAccount? =
        XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId }

    /**
     * Lazily fetch now/next EPG for a live channel (called when its tile scrolls into view).
     *
     * Through [TileEpgQueue], never a bare launch: each tile used to hold its place in line
     * forever, so a hard scroll left the tiles on screen waiting ~30 s behind hundreds that were
     * long gone (S24 field report; STBEmu on the same portal navigates instantly because it only
     * ever asks for what a MAG shows). Newest-first + a hard cap keeps the on-screen tiles at the
     * front; an evicted tile releases its once-only mark so a revisit still fetches it.
     */
    /**
     * New guide data has landed (an XMLTV ingest or a mirror sync finished).
     *
     * Both the once-only mark and the queue's cooldown are verdicts about a world that no longer
     * exists, and the once-only mark is the binding one: a tile that asked before the guide
     * arrived answered empty, and `epgFetched` then refused to ask again for the rest of the
     * session — the data sitting on disk beside it. Measured on the emulator (2026-08-18): on a
     * cold playlist two tiles asked 1s apart, the later one joined the in-flight ingest and got
     * its programmes, the earlier one was stuck on "No information" through a tab switch.
     *
     * Clearing both means the next time a tile is asked for it actually resolves; bumping
     * [guideDataGeneration] is what asks the rows already on screen again (the visible self-heal).
     */
    fun onGuideDataChanged() {
        epgFetched.clear()
        TileEpgQueue.invalidate()
        _guideDataGeneration.update { it + 1 }
    }

    fun ensureEpg(contentId: String) {
        if (!epgFetched.add(contentId)) return
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return
        if (parsed.kind != XtreamKind.LIVE) return
        val streamId = parsed.id.toIntOrNull() ?: return
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == parsed.accountId } ?: return
        // Warm this account's OWN whole guide (xmltv.php) so the store rung has something to serve
        // and the per-channel asks stop. Fire-and-forget on the ingest's own scope, throttled by a
        // 12h TTL inside — calling it per tile is cheap and idempotent.
        com.nuvio.app.features.iptv.epg.XmltvClient.warm(account)
        // Stalker warms its lineup + the ONE bulk get_epg_info on the client's own scope (no-op for
        // Xtream/M3U — the xmltv line above is their warm). Without this the bulk rides this
        // cancellable tile queue and only completes once scrolling stops. See StalkerClient.warm.
        IptvClient.forAccount(account).warm(account)
        com.nuvio.app.core.diag.HubTrace.log("tileEpg", "enqueue") { contentId }
        TileEpgQueue.enqueue(contentId, onEvicted = { epgFetched.remove(contentId) }) {
            val t0 = com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs()
            // ONE resolution path for the whole app: the tiles resolve exactly as the guide does.
            //
            // This used to be `shortEpg().ifEmpty { mirror }` — the provider-first fallback the
            // ladder was built to replace, still running on the highest-traffic surface. Its one
            // measured failure mode is that present-but-garbage beats absent: wa12's skewed rows
            // (every epoch a zone-offset out, nothing bracketing now) are non-empty, so `ifEmpty`
            // never reached the mirror and the tiles showed the wrong programme instead of the
            // right one. The ladder's sanity gate sends exactly that shape to the mirror, and its
            // session memory stops a mirror-fed channel re-asking the panel on every scroll past.
            val listings = com.nuvio.app.features.iptv.EpgSourceLadder.resolveAndRemember(
                memory = com.nuvio.app.features.iptv.EpgSourceLadder.sessionMemory,
                accountId = account.id,
                streamId = streamId,
                nowMs = t0,
                // F14: the user's own pick of guide channel for this channel, if any.
                manual = EpgSourceLadder.ManualResolver { _, sid, _ ->
                    runCatching { com.nuvio.app.features.iptv.epg.XmltvClient.manualNowNext(account, sid) }.getOrNull()
                },
                // The account's own guide, ingested once into SQLite. Zero network per channel —
                // this is the rung that makes a guide fling cost nothing. Null-safe: an account
                // with no stored guide (no xmltv.php, ingest not run yet) simply answers empty and
                // the ladder falls through to the per-channel ask exactly as before. B10: joined by
                // the ingest's channel map (provider id, then cleaned name), not by the raw id alone.
                // Legit fallback (store and mirror rungs): an unreadable local rung answers empty and the ladder falls
                // through to the next one; a tile with no answer just shows no programme line.
                store = {
                    runCatching {
                        com.nuvio.app.features.iptv.epg.XmltvClient.storedNowNext(account, streamId)
                    }.getOrDefault(emptyList())
                },
                // null = the ask FAILED. Collapsing that into emptyList() told the ladder
                // "this panel has no EPG for this channel", which is a coverage claim a timeout
                // cannot support — see EpgSourceLadder.Source.UNAVAILABLE.
                provider = {
                    runCatching {
                        IptvClient.forAccount(account).shortEpg(account, streamId).getOrNull()
                    }.getOrNull()
                },
                mirror = {
                    runCatching {
                        com.nuvio.app.features.epg.EpgMirrorRepository
                            .nowNextProgrammes(account.id, streamId, t0)
                    }.getOrDefault(emptyList())
                },
            ).programmes
            com.nuvio.app.core.diag.HubTrace.log("tileEpg", "fetched") {
                "id=$contentId took=${com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() - t0}ms n=${listings.size}"
            }
            // The return value is the queue's cooldown signal: a channel no rung could answer for
            // must not be re-asked on every scroll past (TileEpgAdmission).
            if (listings.isEmpty()) return@enqueue false
            val nowIndex = listings.indexOfFirst { it.nowPlaying }.takeIf { it >= 0 } ?: 0
            val now = listings.getOrNull(nowIndex)?.title?.ifBlank { null }
            val next = listings.getOrNull(nowIndex + 1)?.title?.ifBlank { null }
            if (now != null || next != null) {
                _epg.update { it + (contentId to ChannelEpg(now = now, next = next)) }
            }
            true
        }
    }

    /**
     * Marks [key] most-recently-loaded and drops the items of anything past [MAX_LOADED_CATEGORIES].
     * The eviction happens OUTSIDE the lock because [updateCategory] takes it itself.
     */
    private fun noteLoadedAndEvict(key: CategoryKey) {
        val evicted = synchronized(categoryLock) {
            loadedOrder.remove(key)
            loadedOrder.addLast(key)
            val out = ArrayList<CategoryKey>()
            while (loadedOrder.size > MAX_LOADED_CATEGORIES) out.add(loadedOrder.removeFirst())
            out
        }
        for (k in evicted) {
            updateCategory(k.accountId, k.section, k.categoryId) {
                it.copy(items = emptyList(), loaded = false, load = LoadStatus.Idle)
            }
        }
    }

    fun resetForProfile() {
        synchronized(categoryLock) { cache.clear(); loadedOrder.clear(); groupItems.clear(); cacheCheckedAt.clear(); pendingHeals.clear() }
        lastPrefetchMark = null
        epgFetched.clear()
        _epg.value = emptyMap()
        _uiState.value = XtreamHubUiState()
    }

    /**
     * Repaints one lazily-enriched poster on every loaded copy of its row. The index row is
     * already written by PosterEnricher; this touches the in-memory copies: the registry
     * (detail/play path), the category cache (rows on the backstack), and the visible state.
     */
    private fun applyPosterUpdate(u: com.nuvio.app.features.iptv.match.PosterEnricher.PosterUpdate) {
        val section = when (u.kind) {
            MatchKind.MOVIE -> XtreamHubSection.MOVIES
            MatchKind.SERIES -> XtreamHubSection.SERIES
            MatchKind.LIVE -> return
        }
        val cardId = when (section) {
            XtreamHubSection.MOVIES -> XtreamItemRegistry.vodId(u.accountId, u.sid)
            else -> XtreamItemRegistry.seriesId(u.accountId, u.sid)
        }
        XtreamItemRegistry.get(cardId)?.let { XtreamItemRegistry.register(it.copy(poster = u.poster)) }
        val key = u.accountId to section
        val updated = synchronized(categoryLock) {
            val current = cache[key] ?: return
            var touched = false
            val next = current.map { cat ->
                if (cat.items.none { it.id == cardId && it.poster == null }) cat
                else {
                    touched = true
                    cat.copy(items = cat.items.map { if (it.id == cardId) it.copy(poster = u.poster) else it })
                }
            }
            if (!touched) return
            cache[key] = next
            next
        }
        if (isCurrent(u.accountId, section)) _uiState.update { it.copy(categories = applyCategoryOverlay(u.accountId, section.contentKey, updated)) }
    }

    /**
     * F02: hide a provider category of the current section from this device (synced like a website
     * hide). Keyed on the provider's own name from the raw cache, never a renamed display title.
     * Returns the hidden category's name, or null when [categoryId] is not a provider category here.
     */
    fun hideCategory(categoryId: String): String? {
        val st = _uiState.value
        val accountId = st.selectedAccountId ?: return null
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == accountId } ?: return null
        val raw = cachedCategories(accountId, st.section)?.firstOrNull { it.id == categoryId } ?: return null
        com.nuvio.app.features.iptv.overlay.IptvHiddenItems.hideGroup(account, st.section.contentKey, raw.name)
        return raw.name
    }

    private fun isCurrent(accountId: String, section: XtreamHubSection): Boolean =
        _uiState.value.selectedAccountId == accountId && _uiState.value.section == section

    private fun cachedCategories(accountId: String, section: XtreamHubSection): List<XtreamHubCategory>? =
        synchronized(categoryLock) { cache[accountId to section] }

    private fun updateCategory(
        accountId: String,
        section: XtreamHubSection,
        categoryId: String,
        epoch: Long? = null,
        transform: (XtreamHubCategory) -> XtreamHubCategory,
    ) {
        val key = accountId to section
        val updated = synchronized(categoryLock) {
            if (epoch != null && (catalogueEpochs[accountId] ?: 0L) != epoch) return
            val current = cache[key]
            if (current == null) {
                null
            } else {
                val next = current.map { if (it.id == categoryId) transform(it) else it }
                cache[key] = next
                next
            }
        } ?: return
        if (isCurrent(accountId, section)) _uiState.update { it.copy(categories = applyCategoryOverlay(accountId, section.contentKey, updated)) }
    }
}

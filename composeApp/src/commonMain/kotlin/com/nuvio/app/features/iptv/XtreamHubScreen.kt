package com.nuvio.app.features.iptv

import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioIconActionButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import com.nuvio.app.core.ui.KeepRestoredItemsInView
import com.nuvio.app.core.ui.LiveRecentActionTarget
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioToastPlacement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.ui.LocalNuvioCornerProfileOverlayPadding
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import com.nuvio.app.core.ui.NuvioPosterCard
import com.nuvio.app.core.ui.NuvioPosterShape
import com.nuvio.app.core.ui.LocalScreenActive
import com.nuvio.app.core.ui.ModeBackHandler
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.NuvioViewAllPillSize
import com.nuvio.app.core.ui.landscapePosterHeightForWidth
import com.nuvio.app.core.ui.landscapePosterWidth
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.home.components.HomePosterCard
import com.nuvio.app.features.home.components.homeSectionHorizontalPaddingForWidth
import com.nuvio.app.features.home.components.rememberHomeSkeletonBrush
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.toMetaPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.flow.emptyFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.iptv_group_hidden_toast
import nuvio.composeapp.generated.resources.compose_iptv_hub_guide
import nuvio.composeapp.generated.resources.compose_iptv_hub_search_open
import nuvio.composeapp.generated.resources.iptv_toast_undo
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_iptv_hub_row_failed
import nuvio.composeapp.generated.resources.provider_hub_contact_label
import nuvio.composeapp.generated.resources.provider_setup_have_code
import nuvio.composeapp.generated.resources.compose_iptv_hub_add_provider
import nuvio.composeapp.generated.resources.compose_iptv_hub_empty_checked_note
import nuvio.composeapp.generated.resources.compose_iptv_hub_empty_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_empty_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_epg_next
import nuvio.composeapp.generated.resources.compose_iptv_hub_epg_no_information
import nuvio.composeapp.generated.resources.compose_iptv_hub_blocked_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_blocked_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_error_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_error_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_no_section_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_no_series_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_refused_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_all_favorites
import nuvio.composeapp.generated.resources.compose_iptv_hub_favorites
import nuvio.composeapp.generated.resources.compose_iptv_hub_no_provider_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_no_provider_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_playlist_fallback
import nuvio.composeapp.generated.resources.compose_iptv_hub_playlists_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_recent
import nuvio.composeapp.generated.resources.compose_iptv_hub_recently_added_movies
import nuvio.composeapp.generated.resources.compose_iptv_hub_recently_updated_series
import nuvio.composeapp.generated.resources.compose_iptv_hub_section_live
import nuvio.composeapp.generated.resources.compose_livetv_pinned_channel
import nuvio.composeapp.generated.resources.compose_settings_page_iptv_add_playlist
import nuvio.composeapp.generated.resources.library_other
import nuvio.composeapp.generated.resources.home_view_all
import nuvio.composeapp.generated.resources.media_movies
import nuvio.composeapp.generated.resources.media_series
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import nuvio.composeapp.generated.resources.compose_iptv_hub_disabled_title
import nuvio.composeapp.generated.resources.compose_iptv_hub_disabled_message
import nuvio.composeapp.generated.resources.compose_iptv_hub_disabled_action

/**
 * Top-level IPTV browse surface: an account selector, Movies/Series section chips, and lazily
 * loaded category rows of posters. Posters open Nuvio's native detail (via the Xtream meta
 * short-circuit) and play through the normal streams -> player pipeline. Live TV is its own
 * guide (P5).
 *
 * Visually this is home's shelf system: NuvioShelfSection rows with the responsive section
 * padding, poster cards sized by the user's poster-style setting, shimmer skeletons while
 * loading, and the same safe bottom inset so the floating nav pill never covers the last row.
 */
@Composable
fun XtreamHubScreen(
    onPosterClick: (MetaPreview) -> Unit,
    onPlayLiveChannel: (String) -> Unit,
    onFavoriteLiveChannel: (String) -> Unit,
    onAddProvider: () -> Unit,
    modifier: Modifier = Modifier,
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
    onEnterSetupCode: () -> Unit = {},
) {
    val state by XtreamHubRepository.uiState.collectAsStateWithLifecycle()
    val localLibraryItems by LibraryRepository.localItems.collectAsStateWithLifecycle()
    val liveRecents by XtreamLiveRecents.recents.collectAsStateWithLifecycle()
    val pinState by PinSuggestions.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        LibraryRepository.ensureLoaded()
        XtreamLiveRecents.ensureLoaded()
        PinSuggestions.store.ensureLoaded()
    }
    // The tab stays composed after its first visit, so a one-shot load here went stale (a playlist
    // added in Settings never showed until restart). Follow the playlist store while visible instead.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { XtreamHubRepository.followAccounts() }
    }

    // DR-40: a playlist just added or paired lands here on its Live TV tab.
    val requestedHub by com.nuvio.app.navigation.IptvHubRequest.request.collectAsStateWithLifecycle()
    LaunchedEffect(requestedHub, state.accounts) {
        val id = com.nuvio.app.navigation.IptvHubRequest.freshAccountId() ?: return@LaunchedEffect
        if (state.accounts.none { it.id == id }) return@LaunchedEffect
        XtreamHubRepository.selectAccount(id)
        XtreamHubRepository.selectSection(XtreamHubSection.LIVE)
        com.nuvio.app.navigation.IptvHubRequest.consume()
    }

    // Only a LOADED empty list means "no playlists": the first composition happens before the
    // LaunchedEffect above runs ensureLoaded, and painting the add-a-playlist state over a
    // populated hub for that beat read as data loss (field-reported flash).
    if (state.accounts.isEmpty()) {
        if (state.accountsLoaded) {
            XtreamHubNoPlaylistState(hasConfiguredAccounts = state.hasConfiguredAccounts, onAddProvider = onAddProvider, onEnterSetupCode = onEnterSetupCode, modifier = modifier)
        }
        return
    }

    val isLive = state.section == XtreamHubSection.LIVE
    val onTileClick: (MetaPreview) -> Unit = if (isLive) {
        { meta -> onPlayLiveChannel(meta.id) }
    } else {
        onPosterClick
    }
    // UX36: long-press on a channel opens the same Favourite / Hide menu as the Live TV guide.
    var channelMenu by remember { mutableStateOf<ChannelMenuTarget?>(null) }
    fun longClickFor(categoryId: String): ((MetaPreview) -> Unit)? = if (isLive) {
        { meta -> channelMenu = ChannelMenuTarget(meta, inPersonalRail = categoryId.startsWith(SPECIAL_CATEGORY_PREFIX), categoryId = categoryId) }
    } else {
        null
    }
    val epgMap by XtreamHubRepository.epg.collectAsStateWithLifecycle()

    // Playlist-manager enforcement, all display-level (caches stay intact): disabled content
    // types lose their section chip; category selections filter the visible rows.
    val account = state.accounts.firstOrNull { it.id == state.selectedAccountId }
    val enabledSections = XtreamHubSections.visible(
        typeEnabled = { account?.typeEnabled(it.contentKey) != false },
        seriesAbsent = account?.id in state.seriesUnavailableIds,
        current = state.section,
    )
    // F60: the Recently-added row is the app's own row (its titles are already filtered by the selection), titled here.
    val recentlyAddedTitle = stringResource(
        if (state.section == XtreamHubSection.SERIES) Res.string.compose_iptv_hub_recently_updated_series else Res.string.compose_iptv_hub_recently_added_movies,
    )
    val visibleCategories = if (account == null) state.categories else {
        // A custom group (F02) is the viewer's own row, not a provider category, so selections never hide it.
        state.categories.filter {
            XtreamHubRepository.isCustomGroupRow(it.id) || it.id == IptvRecentlyAddedPolicy.ROW_ID ||
                account.allowsCategory(state.section.contentKey, it.id, it.name)
        }
    }.map { if (it.id == IptvRecentlyAddedPolicy.ROW_ID) it.copy(name = recentlyAddedTitle) else it }
    // A category only collapses once it's confirmed empty; unloaded ones stay (as shimmer rows).
    // Filtering ahead of the LazyColumn keeps the listGap arrangement from stacking gaps for
    // collapsed rows.
    val renderableCategories = visibleCategories.filterNot { it.loaded && it.items.isEmpty() }
    val favoriteTitle = stringResource(Res.string.compose_iptv_hub_favorites)
    val allFavoritesTitle = stringResource(Res.string.compose_iptv_hub_all_favorites)
    val accountIds = state.accounts.map { it.id }
    val recentTitle = stringResource(Res.string.compose_iptv_hub_recent)
    // Both rails are scoped to the SELECTED account: the stores keep one flat profile-wide list
    // across every playlist, and these rails sit inside one provider's hub.
    val accountPrefix = state.selectedAccountId?.let { XtreamItemRegistry.accountPrefix(it) }
    val liveSpecialCategories = remember(isLive, localLibraryItems, liveRecents, favoriteTitle, recentTitle, accountPrefix, accountIds, state.accounts) {
        if (!isLive || accountPrefix == null) {
            emptyList()
        } else {
            buildList {
                // F03 (owner 2026-10-04): one list of the favourites of EVERY playlist, on top, in the
                // synced favourites order — shown when it holds more than this playlist's own row.
                LiveFavouritesRows.allPlaylists(localLibraryItems, accountIds)
                    .takeIf { all -> all.any { !it.id.startsWith(accountPrefix) } }
                    ?.map { it.toMetaPreview().withSavedChannelName(state.accounts) }
                    ?.let { items -> add(XtreamHubCategory(SPECIAL_ALL_FAVORITES_ID, allFavoritesTitle, items, loaded = true)) }
                localLibraryItems
                    .filter { XtreamItemRegistry.isLiveId(it.id) && it.id.startsWith(accountPrefix) }
                    .map { it.toMetaPreview().withSavedChannelName(state.accounts) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { items ->
                        add(XtreamHubCategory(SPECIAL_FAVORITES_ID, favoriteTitle, items, loaded = true))
                    }
                liveRecents
                    .filter { it.contentId.startsWith(accountPrefix) }
                    .map { it.toMetaPreview().withSavedChannelName(state.accounts) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { items ->
                        add(XtreamHubCategory(SPECIAL_RECENT_ID, recentTitle, items, loaded = true))
                    }
            }
        }
    }
    val displayedCategories = liveSpecialCategories + renderableCategories
    // "You keep coming back to these 4": the channels played most, of the selected playlist, that are not pinned yet.
    val pinSuggested = remember(isLive, pinState, localLibraryItems, accountPrefix) {
        if (isLive && accountPrefix != null) PinSuggestions.suggestionsFor(pinState, accountPrefix) else emptyList()
    }
    var openCategoryId by remember(state.selectedAccountId, state.section) { mutableStateOf<String?>(null) }
    val toastScope = rememberCoroutineScope()
    // F48: search inside the selected playlist's Movies / Series. State lives in the controller (thin composable).
    val searchController = remember { XtreamHubSearchController(toastScope) }
    val search by searchController.state.collectAsStateWithLifecycle()
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searchApplies = account != null && IptvHubSearchPolicy.contentTypeFor(state.section) != null
    LaunchedEffect(searchApplies) {
        if (!searchApplies) {
            searchOpen = false
            searchController.clear()
        }
    }
    val screenActive = LocalScreenActive.current
    ModeBackHandler(enabled = IptvHubSearchBackPolicy.consumesBack(searchOpen, searchApplies, screenActive)) {
        searchOpen = false
        searchController.clear()
    }
    // UX5: leaving the hub (another root tab) with a bare search closes it, so the next visit opens on the
    // section, not on an empty input prompt. A real query is kept with its results.
    LaunchedEffect(screenActive) {
        if (!screenActive && searchOpen && !HubEntrySectionPolicy.keepsSearchOnLeave(searchController.state.value.query)) {
            searchOpen = false
            searchController.clear()
        }
    }
    val openCategory =openCategoryId?.let { id -> displayedCategories.firstOrNull { it.id == id } }

    val tokens = MaterialTheme.nuvio
    val listState = rememberLazyListState()
    LaunchedEffect(scrollToTopRequests) {
        scrollToTopRequests.collect { listState.animateScrollToItem(0) }
    }
    // F03 (device pass 2026-10-05): another playlist or section starts at the top. The lazy list
    // otherwise re-anchors on a key both lists share (the Favorites row, category ids reused across
    // sections) and parks the new top row — All favorites — above the viewport. Only on a CHANGE:
    // coming back to the hub keeps its scroll position.
    var shownList by remember { mutableStateOf(state.selectedAccountId to state.section) }
    LaunchedEffect(state.selectedAccountId, state.section) {
        val now = state.selectedAccountId to state.section
        if (now != shownList) {
            shownList = now
            listState.scrollToItem(0)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize().background(tokens.colors.background)) {
        val sectionPadding = homeSectionHorizontalPaddingForWidth(maxWidth.value)
        // In the wide/tablet layout the app's floating top nav bar overlays the top of the content,
        // which would hide this fixed section-chip header — pad it down to clear the bar.
        val tabletTopInset = if (maxWidth >= 768.dp) TABLET_TOP_BAR_INSET else 0.dp
        Column(
            modifier = Modifier.fillMaxSize().statusBarsPadding()
                .padding(top = tabletTopInset + LocalNuvioCornerProfileOverlayPadding.current),
        ) {
            if (openCategory != null) {
                XtreamHubCategoryPage(
                    category = openCategory,
                    live = isLive,
                    epg = if (isLive) epgMap else emptyMap(),
                    sectionPadding = sectionPadding,
                    onBack = { openCategoryId = null },
                    onPosterClick = onTileClick,
                    onPosterLongClick = longClickFor(openCategory.id),
                    loadFromRepository = !openCategory.id.startsWith(SPECIAL_CATEGORY_PREFIX),
                    onHideGroup = if (account != null && !openCategory.id.startsWith(SPECIAL_CATEGORY_PREFIX) &&
                        openCategory.id != IptvRecentlyAddedPolicy.ROW_ID &&
                        !XtreamHubRepository.isCustomGroupRow(openCategory.id)
                    ) {
                        {
                            val hiddenFrom = state.section.contentKey
                            XtreamHubRepository.hideCategory(openCategory.id)?.let { name ->
                                toastScope.launch {
                                    NuvioToastController.show(
                                        getString(Res.string.iptv_group_hidden_toast, name, account.name),
                                        durationMillis = 4000L,
                                        // UX35: at the top it covered the Live TV / Movies / Series tabs.
                                        placement = NuvioToastPlacement.Bottom,
                                        // UX130: channel hide has an Undo; group hide matches it.
                                        actionLabel = getString(Res.string.iptv_toast_undo),
                                        onAction = {
                                            com.nuvio.app.features.iptv.overlay.IptvHiddenItems.unhideGroup(account, hiddenFrom, name)
                                        },
                                    )
                                }
                            }
                            openCategoryId = null
                        }
                    } else {
                        null
                    },
                )
                return@Column
            }

            XtreamHubHeader(
                accounts = state.accounts,
                selectedAccountId = state.selectedAccountId,
                sections = enabledSections,
                section = state.section,
                horizontalPadding = sectionPadding,
                onSelectAccount = { XtreamHubRepository.selectAccount(it) },
                onSelectSection = { XtreamHubRepository.selectSection(it) },
                onAddProvider = onAddProvider,
                onSearch = if (searchApplies && !searchOpen) ({ searchOpen = true }) else null,
                onOpenGuide = if (XtreamHubGuideChip.visible(state.accounts.size) && account != null) {
                    {
                        // DR-39: the Live TV screen carries the guide and opens on a channel of this playlist.
                        val liveIds = if (isLive) state.categories.flatMap { c -> c.items.map { it.id } } else emptyList()
                        val channel = XtreamHubGuideChip.channelToOpen(account.id, liveRecents.map { it.contentId }, liveIds)
                        if (channel != null) onPlayLiveChannel(channel) else XtreamHubRepository.selectSection(XtreamHubSection.LIVE)
                    }
                } else null,
            )

            // F48: while searching, the playlist's own results replace the category rows.
            if (searchOpen && searchApplies && account != null) {
                LaunchedEffect(account.id, state.section) { searchController.onScopeChange(account, state.section) }
                XtreamHubSearchBar(
                    playlistName = account.name,
                    section = state.section,
                    query = search.query,
                    sectionPadding = sectionPadding,
                    onQueryChange = { searchController.onQueryChange(account, state.section, it) },
                    onClose = {
                        searchOpen = false
                        searchController.clear()
                    },
                )
                XtreamHubSearchResults(
                    playlistName = account.name,
                    search = search,
                    live = isLive,
                    epg = epgMap,
                    sectionPadding = sectionPadding,
                    onPosterClick = onTileClick,
                    onRetry = searchController::retry,
                )
                return@Column
            }

            // The wait ends at the load's own deadline even if the work never returns (BoundedLoad).
            val categoriesStatus = rememberEffectiveLoadStatus(state.categoriesLoad)
            val failure = state.loadError
                ?: (categoriesStatus as? LoadStatus.Failed)?.let { IptvLoadFailurePolicy.classify(IptvLoadTimeoutException(LoadSurface.HUB_CATEGORIES, BoundedLoad.stallMs(LoadSurface.HUB_CATEGORIES))) }
            when {
                categoriesStatus is LoadStatus.Loading -> XtreamHubSkeleton(
                    live = isLive,
                    sectionPadding = sectionPadding,
                )

                failure != null -> {
                    // A WAF block and a portal refusal are NOT "the portal is down" — say which.
                    val title = when (failure.kind) {
                        IptvLoadFailurePolicy.Kind.BLOCKED_BY_PROVIDER -> stringResource(Res.string.compose_iptv_hub_blocked_title)
                        IptvLoadFailurePolicy.Kind.REFUSED -> stringResource(Res.string.compose_iptv_hub_refused_title)
                        IptvLoadFailurePolicy.Kind.UNREACHABLE -> stringResource(Res.string.compose_iptv_hub_error_title)
                        // UX164: a provider with no Series section is a fact, not a failure.
                        IptvLoadFailurePolicy.Kind.SECTION_UNAVAILABLE -> stringResource(Res.string.compose_iptv_hub_no_series_title)
                    }
                    val generic = stringResource(Res.string.compose_iptv_hub_error_message)
                    val blocked = stringResource(Res.string.compose_iptv_hub_blocked_message, failure.status ?: 0)
                    val message = when (failure.kind) {
                        IptvLoadFailurePolicy.Kind.BLOCKED_BY_PROVIDER -> blocked
                        // The portal's own reason, already worded with its remedy. A refusal that
                        // arrived without text still beats spinning, so fall back to the generic.
                        IptvLoadFailurePolicy.Kind.REFUSED -> failure.portalText ?: generic
                        IptvLoadFailurePolicy.Kind.UNREACHABLE -> generic
                        IptvLoadFailurePolicy.Kind.SECTION_UNAVAILABLE -> stringResource(Res.string.compose_iptv_hub_no_section_message)
                    }
                    val canRetry = IptvLoadFailurePolicy.offersRetry(failure.kind)
                    // Step 2: a managed playlist's provider is who can fix a refusal, so their contacts sit
                    // under Retry (only the ones they set).
                    val managedProfile = com.nuvio.app.features.profiles.ProfileRepository.activeProfileId
                    val managedMap by ManagedInfoRepository.state.collectAsStateWithLifecycle()
                    val provider = state.selectedAccountId?.let { (managedMap[managedProfile] ?: emptyMap())[it] }
                    XtreamHubMessageCard(
                        title = title,
                        // The breadcrumb rides the message rather than a new card slot: it is then
                        // guaranteed to be in the same screenshot as the error, and the shared
                        // HomeEmptyStateCard vocabulary stays untouched.
                        message = if (IptvLoadFailurePolicy.showsBreadcrumb(failure.kind)) "$message\n\n${failure.detail}" else message,
                        actionLabel = if (canRetry) stringResource(Res.string.action_retry) else null,
                        onAction = if (canRetry) ({ XtreamHubRepository.retryCategories() }) else null,
                        sectionPadding = sectionPadding,
                        footer = provider?.takeIf { !it.support.isEmpty }?.let { info ->
                            {
                                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(NuvioTokens.Space.s10)) {
                                    Text(
                                        text = stringResource(Res.string.provider_hub_contact_label, info.providerName),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.nuvio.colors.textMuted,
                                    )
                                    ProviderContactButtons(info.support.links())
                                }
                            }
                        },
                    )
                }

                displayedCategories.isEmpty() -> {
                    // A slow, half-loaded or misread playlist looks like an empty one, so Retry comes first
                    // (the viewer's own re-ask, never a timer) and "add playlist" is the second way out.
                    val empty = IptvHubEmptyPolicy.view(userRetried = state.emptyRetried)
                    val emptyMessage = stringResource(Res.string.compose_iptv_hub_empty_message)
                    XtreamHubMessageCard(
                        title = stringResource(Res.string.compose_iptv_hub_empty_title),
                        message = if (empty.showsStillEmptyNote) "$emptyMessage\n\n${stringResource(Res.string.compose_iptv_hub_empty_checked_note)}" else emptyMessage,
                        actionLabel = if (empty.offersRetry) stringResource(Res.string.action_retry) else null,
                        onAction = if (empty.offersRetry) ({ XtreamHubRepository.retryEmpty() }) else null,
                        secondaryActionLabel = stringResource(Res.string.compose_settings_page_iptv_add_playlist),
                        onSecondaryAction = onAddProvider,
                        sectionPadding = sectionPadding,
                    )
                }

                else -> {
                    // Xtream panels ship real-world duplicate category ids — duplicate-safe keys.
                    val keyedCategories = displayedCategories.withDuplicateSafeLazyKeys { it.id }
                    // K9: a row restored at the top (its only hidden channel un-hidden) comes back into view.
                    KeepRestoredItemsInView(
                        listState,
                        remember(keyedCategories, pinSuggested.isNotEmpty()) {
                            // The suggestion shelf is the list's first item, so the rows' slots are one further on.
                            listOfNotNull<Any>(PIN_SUGGESTIONS_KEY.takeIf { pinSuggested.isNotEmpty() }) + keyedCategories.map { it.lazyKey }
                        },
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        // Same rhythm and insets as home's NuvioScreen: listGap between shelves and
                        // the nav-aware safe bottom padding (the fixed 24dp before let the floating
                        // nav pill cover the last row).
                        verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
                        contentPadding = PaddingValues(
                            top = NuvioTokens.Space.s4,
                            bottom = nuvioSafeBottomPadding(tokens.spacing.screenBottom),
                        ),
                    ) {
                        if (pinSuggested.isNotEmpty()) {
                            item(key = PIN_SUGGESTIONS_KEY) {
                                PinSuggestionShelf(
                                    suggested = pinSuggested,
                                    sectionPadding = sectionPadding,
                                    onPlay = onPlayLiveChannel,
                                    // Same destination as "add a playlist": the IPTV settings page, where the switch lives.
                                    onOpenSettings = onAddProvider,
                                )
                            }
                        }
                        itemsIndexed(
                            items = keyedCategories,
                            key = { _, entry -> entry.lazyKey },
                        ) { index, entry ->
                            val category = entry.value
                            // Keyed on the account/section too: a category id that survives a
                            // section switch would otherwise keep the effect from re-running.
                            if (!category.id.startsWith(SPECIAL_CATEGORY_PREFIX)) {
                                LaunchedEffect(state.selectedAccountId, state.section, category.id, state.catalogueGeneration) {
                                    XtreamHubRepository.loadCategory(category.id)
                                    // Give the next few rows a head start so they land with boxes and
                                    // names instead of shimmer. The repository caps how many of these
                                    // can actually be in flight and drops the rest.
                                    for (offset in 1..CATEGORY_PREFETCH_LOOKAHEAD) {
                                        val next = keyedCategories.getOrNull(index + offset) ?: break
                                        if (!next.value.id.startsWith(SPECIAL_CATEGORY_PREFIX)) {
                                            XtreamHubRepository.prefetchCategory(next.value.id)
                                        }
                                    }
                                }
                            }
                            XtreamHubCategoryRow(
                                category = category,
                                live = isLive,
                                epg = if (isLive) epgMap else emptyMap(),
                                sectionPadding = sectionPadding,
                                onPosterClick = onTileClick,
                                onPosterLongClick = longClickFor(category.id),
                                onViewAll = { openCategoryId = category.id },
                            )
                        }
                    }
                }
            }
        }

        channelMenu?.let { target ->
            val meta = target.meta
            IptvLiveChannelMenu(
                channel = LiveRecentActionTarget(contentId = meta.id, name = meta.name, logo = meta.logo ?: meta.poster),
                hideTarget = com.nuvio.app.features.iptv.overlay.IptvChannelQuickActionsPolicy.hubHideTarget(
                    XtreamHubRepository.hideTargetFor(meta.id),
                    inPersonalRail = target.inPersonalRail,
                ),
                onToggleFavorite = { onFavoriteLiveChannel(meta.id) },
                onDismiss = { channelMenu = null },
                onMoveEarlier = moveFor(target, displayedCategories, -1),
                onMoveLater = moveFor(target, displayedCategories, +1),
            )
        }
        // F14: the "Choose guide channel" dialog outlives the menu that opened it.
        com.nuvio.app.features.iptv.epg.GuideChannelPickerHost()
    }
}

/**
 * F03: Move earlier / later for the long-pressed card — a favourite on a favourites row (rewrites the
 * synced favourites order), or a pinned channel in a provider row (rewrites the group's pin positions).
 * Null when the card cannot move that way (an end of its list, or not a favourite / pinned card).
 */
private fun moveFor(target: ChannelMenuTarget, rows: List<XtreamHubCategory>, delta: Int): (() -> Unit)? {
    val row = rows.firstOrNull { it.id == target.categoryId } ?: return null
    val id = target.meta.id
    if (target.categoryId == SPECIAL_FAVORITES_ID || target.categoryId == SPECIAL_ALL_FAVORITES_ID) {
        val changes = LiveFavouritesRows.nudge(LibraryRepository.localItems.value, row.items.map { it.id }, id, delta)
        return if (changes.isEmpty()) null else ({ LibraryRepository.setSavedAt(changes) })
    }
    if (target.inPersonalRail || !target.meta.pinned) return null
    val pinned = row.items.filter { it.pinned }.map { it.id }
    val from = pinned.indexOf(id)
    if (from < 0) return null
    val entities = pinned.map { XtreamHubRepository.hideTargetFor(it)?.entityId ?: return null }
    val writes = PinnedChannelOrder.move(entities, entities[from], from + delta)
    if (writes.isEmpty()) return null
    val playlistId = XtreamItemRegistry.parseId(id)?.accountId
    return { com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.setChannelPositions(playlistId, writes) }
}

/** The live card a long-press menu is open for, and whether it sits on a Favorites/Recent rail. */
private data class ChannelMenuTarget(val meta: MetaPreview, val inPersonalRail: Boolean, val categoryId: String = "")

// --- header chrome ---------------------------------------------------------------

@Composable
internal fun XtreamHubHeader(
    accounts: List<XtreamAccount>,
    selectedAccountId: String?,
    sections: List<XtreamHubSection>,
    section: XtreamHubSection,
    horizontalPadding: Dp,
    onSelectAccount: (String) -> Unit,
    onSelectSection: (XtreamHubSection) -> Unit,
    onAddProvider: () -> Unit,
    onSearch: (() -> Unit)? = null,
    onOpenGuide: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = NuvioTokens.Space.s10),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
    ) {
        // The chips take what the search button and playlist picker leave, and scroll inside it: with the
        // DR-39 Guide chip they no longer fit a phone, and a plain row squeezed the picker off the right edge.
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
        ) {
            sections.forEach { s ->
                XtreamHubSectionChip(
                    label = stringResource(s.labelRes),
                    selected = section == s,
                    onClick = { onSelectSection(s) },
                )
            }
            if (onOpenGuide != null) {
                XtreamHubSectionChip(
                    label = stringResource(Res.string.compose_iptv_hub_guide),
                    selected = false,
                    onClick = onOpenGuide,
                )
            }
        }
        if (onSearch != null) {
            NuvioIconActionButton(
                icon = Icons.Filled.Search,
                contentDescription = stringResource(Res.string.compose_iptv_hub_search_open),
                tint = tokens.colors.textSecondary,
                onClick = onSearch,
            )
        }
        // Always a dropdown so it's obvious you can switch playlists (and it lists all of them,
        // plus an "Add Playlist" entry so a second provider is one tap away).
        // Capped so a long playlist name cannot push the chips to nothing; the name ellipsizes.
        XtreamAccountDropdown(accounts, selectedAccountId, onSelectAccount, onAddProvider, Modifier.widthIn(max = PLAYLIST_PICKER_MAX_WIDTH))
    }
}

private val PLAYLIST_PICKER_MAX_WIDTH = 168.dp

private val XtreamHubSection.labelRes: StringResource
    get() = when (this) {
        XtreamHubSection.LIVE -> Res.string.compose_iptv_hub_section_live
        XtreamHubSection.MOVIES -> Res.string.media_movies
        XtreamHubSection.SERIES -> Res.string.media_series
    }

/** Section switch in the app's pill-chip vocabulary (nav pills, tablet top bar). */
@Composable
private fun XtreamHubSectionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .clip(tokens.shapes.chip)
            .background(if (selected) tokens.colors.overlaySelected else tokens.colors.surface)
            .clickable(onClick = onClick)
            .padding(
                horizontal = tokens.components.chipHorizontalPadding,
                vertical = tokens.components.chipVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) tokens.colors.textPrimary else tokens.colors.textMuted,
            maxLines = 1,
        )
    }
}

@Composable
private fun XtreamAccountDropdown(
    accounts: List<XtreamAccount>,
    selectedAccountId: String?,
    onSelectAccount: (String) -> Unit,
    onAddPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fallbackLabel = stringResource(Res.string.compose_iptv_hub_playlist_fallback)
    val addPlaylistLabel = stringResource(Res.string.compose_settings_page_iptv_add_playlist)
    val selectedName = accounts.firstOrNull { it.id == selectedAccountId }?.name
        ?: accounts.firstOrNull()?.name
        ?: fallbackLabel
    NuvioDropdownChip(
        title = stringResource(Res.string.compose_iptv_hub_playlists_title),
        label = selectedName,
        selectedKey = selectedAccountId,
        options = accounts.map { NuvioDropdownOption(key = it.id, label = PlaylistAddress.displayName(it.name)) } +
            NuvioDropdownOption(key = ADD_PLAYLIST_OPTION_KEY, label = addPlaylistLabel),
        onSelected = { option ->
            if (option.key == ADD_PLAYLIST_OPTION_KEY) onAddPlaylist() else onSelectAccount(option.key)
        },
        modifier = modifier,
    )
}

// --- category shelves ------------------------------------------------------------

@Composable
private fun XtreamHubCategoryRow(
    category: XtreamHubCategory,
    live: Boolean,
    epg: Map<String, ChannelEpg>,
    sectionPadding: Dp,
    onPosterClick: (MetaPreview) -> Unit,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    onViewAll: () -> Unit,
) {
    val guideDataGeneration by XtreamHubRepository.guideDataGeneration.collectAsStateWithLifecycle()
    val title = category.name.ifBlank { stringResource(Res.string.library_other) }
    val rowStatus = rememberEffectiveLoadStatus(category.load)
    if (category.items.isEmpty() && rowStatus is LoadStatus.Failed) {
        // The row stays, with Retry: a failure used to read as "empty" and the row vanished.
        NuvioShelfSection(
            title = title,
            entries = remember { listOf(0) },
            headerHorizontalPadding = sectionPadding,
            rowContentPadding = PaddingValues(horizontal = sectionPadding),
            viewAllPillSize = NuvioViewAllPillSize.Compact,
            key = { it },
        ) {
            XtreamHubRowRetryCard(live = live, onClick = { XtreamHubRepository.retryCategory(category.id) })
        }
    } else if (category.items.isEmpty()) {
        // Loading or not-yet-loaded: real title, shimmer tiles with the resolved tiles'
        // exact silhouette so nothing jumps when the row lands.
        val brush = rememberHomeSkeletonBrush()
        NuvioShelfSection(
            title = title,
            entries = remember { (0 until PLACEHOLDER_TILE_COUNT).toList() },
            headerHorizontalPadding = sectionPadding,
            rowContentPadding = PaddingValues(horizontal = sectionPadding),
            viewAllPillSize = NuvioViewAllPillSize.Compact,
            key = { it },
        ) {
            XtreamHubTilePlaceholder(live = live, brush = brush)
        }
    } else {
        // K9: Undo of a hide (or a Settings unhide) restores the card INTO view — the keyed row would
        // otherwise keep the card that became first in place and leave the restored one off-screen.
        val rowState = rememberLazyListState()
        KeepRestoredItemsInView(rowState, remember(category.items) { category.items.map { it.id } })
        NuvioShelfSection(
            title = title,
            entries = category.items,
            state = rowState,
            headerHorizontalPadding = sectionPadding,
            rowContentPadding = PaddingValues(horizontal = sectionPadding),
            viewAllPillSize = NuvioViewAllPillSize.Compact,
            onViewAllClick = onViewAll,
            endContent = { XtreamHubViewAllCard(live = live, onClick = onViewAll) },
            key = { it.id },
        ) { item ->
            // Item-5 window append: composing the LAST loaded tile of a longer category pulls
            // the next window in — endless-scroll inside the row, no whole-category List ever.
            if (category.hasMore && item === category.items.last()) {
                LaunchedEffect(category.id, category.items.size) { XtreamHubRepository.loadMore(category.id) }
            }
            if (live) {
                // Live channel: card + now/next EPG line, fetched lazily as it appears.
                // Re-asked when new guide data lands while this tile still shows no programme (the tile asked
                // before the playlist's XMLTV ingest finished) — see GuideDataRefreshPolicy.
                LaunchedEffect(item.id, GuideDataRefreshPolicy.tileHealKey(epg[item.id]?.now != null, guideDataGeneration)) {
                    XtreamHubRepository.ensureEpg(item.id)
                }
                XtreamLiveChannelTile(
                    item = item,
                    epg = epg[item.id],
                    onClick = { onPosterClick(item) },
                    onLongClick = onPosterLongClick?.let { cb -> { cb(item) } },
                )
            } else {
                // No width override: the card sizes itself from the user's poster-style
                // setting (and follows catalog landscape mode like home's rows do).
                HomePosterCard(
                    item = item,
                    onClick = { onPosterClick(item) },
                    onLongClick = onPosterLongClick?.let { cb -> { cb(item) } },
                )
            }
        }
    }
}

/** A failed row's single tile: the same card as View All, saying it couldn't load and offering Retry. */
@Composable
private fun XtreamHubRowRetryCard(live: Boolean, onClick: () -> Unit) {
    val style = rememberPosterCardStyleUiState()
    NuvioPosterCard(
        title = stringResource(Res.string.compose_iptv_hub_row_failed),
        imageUrl = null,
        shape = if (live || style.catalogLandscapeModeEnabled) NuvioPosterShape.Landscape else NuvioPosterShape.Poster,
        showTitleBelow = false,
        onClick = onClick,
    )
}

@Composable
private fun XtreamHubViewAllCard(live: Boolean, onClick: () -> Unit) {
    val style = rememberPosterCardStyleUiState()
    NuvioPosterCard(
        title = stringResource(Res.string.home_view_all),
        imageUrl = null,
        shape = if (live || style.catalogLandscapeModeEnabled) {
            NuvioPosterShape.Landscape
        } else {
            NuvioPosterShape.Poster
        },
        showTitleBelow = false,
        onClick = onClick,
    )
}

@Composable
private fun XtreamHubCategoryPage(
    category: XtreamHubCategory,
    live: Boolean,
    epg: Map<String, ChannelEpg>,
    sectionPadding: Dp,
    onBack: () -> Unit,
    onPosterClick: (MetaPreview) -> Unit,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
    loadFromRepository: Boolean = true,
    onHideGroup: (() -> Unit)? = null,
) {
    PlatformBackHandler(enabled = true, onBack = onBack)
    val guideDataGeneration by XtreamHubRepository.guideDataGeneration.collectAsStateWithLifecycle()
    val landscape = live || rememberPosterCardStyleUiState().catalogLandscapeModeEnabled
    val title = category.name.ifBlank { stringResource(Res.string.library_other) }

    if (loadFromRepository) {
        LaunchedEffect(category.id) { XtreamHubRepository.loadCategory(category.id) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = sectionPadding, vertical = NuvioTokens.Space.s6),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NuvioIconActionButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.nuvio.colors.textPrimary,
                onClick = onBack,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.nuvio.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onHideGroup != null) {
                NuvioActionLabel(text = "Hide group", modifier = Modifier.padding(horizontal = NuvioTokens.Space.s8), onClick = onHideGroup)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = remember(maxWidth, landscape) {
                xtreamCategoryGridColumns(maxWidth, landscape)
            }
            val gridState = rememberLazyGridState()
            KeepRestoredItemsInView(gridState, remember(category.items) { category.items.map { it.id } })
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = sectionPadding,
                    end = sectionPadding,
                    bottom = nuvioSafeBottomPadding(MaterialTheme.nuvio.spacing.screenBottom),
                ),
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.listGap),
            ) {
            gridItemsIndexed(
                items = category.items,
                key = { _, item -> item.id },
            ) { index, item ->
                if (category.hasMore && index == category.items.lastIndex) {
                    LaunchedEffect(category.id, category.items.size) {
                        XtreamHubRepository.loadMore(category.id)
                    }
                }
                if (live) {
                    // Re-asked when new guide data lands while this tile still shows no programme (the tile asked
                    // before the playlist's XMLTV ingest finished) — see GuideDataRefreshPolicy.
                    LaunchedEffect(item.id, GuideDataRefreshPolicy.tileHealKey(epg[item.id]?.now != null, guideDataGeneration)) {
                        XtreamHubRepository.ensureEpg(item.id)
                    }
                    XtreamLiveChannelTile(
                        item = item,
                        epg = epg[item.id],
                        compact = true,
                        onClick = { onPosterClick(item) },
                        onLongClick = onPosterLongClick?.let { callback -> { callback(item) } },
                    )
                } else {
                    HomePosterCard(
                        item = item,
                        modifier = Modifier.fillMaxWidth(),
                        compact = true,
                        onClick = { onPosterClick(item) },
                        onLongClick = onPosterLongClick?.let { callback -> { callback(item) } },
                    )
                }
            }
            }
        }
    }
}

internal fun xtreamCategoryGridColumns(width: Dp, landscape: Boolean): Int =
    if (landscape) {
        when {
            width >= 1400.dp -> 6
            width >= 1200.dp -> 5
            width >= 840.dp -> 4
            width >= 600.dp -> 3
            else -> 2
        }
    } else {
        when {
            width >= 1400.dp -> 8
            width >= 1200.dp -> 7
            width >= 1000.dp -> 6
            width >= 840.dp -> 5
            width >= 600.dp -> 4
            else -> 3
        }
    }

@Composable
internal fun XtreamLiveChannelTile(
    item: MetaPreview,
    epg: ChannelEpg?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    compact: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    // The card style's natural landscape width — not a hardcoded tile size.
    val tileWidth = landscapePosterWidth(rememberPosterCardStyleUiState().widthDp)
    Column(modifier = if (compact) Modifier.fillMaxWidth() else Modifier.width(tileWidth)) {
        Box {
            HomePosterCard(
                item = item,
                modifier = if (compact) Modifier.fillMaxWidth() else Modifier,
                useLandscapeBackdropMode = true,
                compact = compact,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            // Personalization pin marker — a corner badge on the card artwork, the house pattern for a
            // per-card status marker (mirrors NuvioPosterWatchedOverlay). Top-START so it never collides
            // with the watched badge (top-END). A pin already floats the channel up its category; this is
            // the visible cue. LIVE-only: item.pinned is set on live rows in XtreamHubRepository.
            if (item.pinned) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(NuvioTokens.Space.s6)
                        .size(NuvioTokens.Icon.md)
                        .clip(tokens.shapes.avatar)
                        .background(tokens.colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = stringResource(Res.string.compose_livetv_pinned_channel),
                        tint = tokens.colors.onAccent,
                        modifier = Modifier.size(NuvioTokens.Icon.xs),
                    )
                }
            }
        }
        Text(
            text = epg?.now ?: stringResource(Res.string.compose_iptv_hub_epg_no_information),
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = NuvioTokens.Space.s2, start = NuvioTokens.Space.s2, end = NuvioTokens.Space.s2),
        )
        epg?.next?.let { next ->
            Text(
                text = stringResource(Res.string.compose_iptv_hub_epg_next, next),
                style = MaterialTheme.typography.labelSmall,
                color = tokens.colors.textMuted.copy(alpha = tokens.opacity.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s2),
            )
        }
    }
}

// --- loading / empty / error states ----------------------------------------------

/** Initial category-list load: home-style shimmer shelves instead of a full-screen spinner. */
@Composable
internal fun XtreamHubSkeleton(
    live: Boolean,
    sectionPadding: Dp,
) {
    val tokens = MaterialTheme.nuvio
    val brush = rememberHomeSkeletonBrush()
    Column(
        modifier = Modifier.fillMaxSize().padding(top = NuvioTokens.Space.s4),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
    ) {
        repeat(SKELETON_SHELF_COUNT) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = sectionPadding),
                verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10),
            ) {
                // Title placeholder (same spec as HomeSkeletonRow).
                Box(
                    modifier = Modifier
                        .width(140.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(NuvioTokens.Radius.sm))
                        .background(brush),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10)) {
                    repeat(PLACEHOLDER_TILE_COUNT) {
                        XtreamHubTilePlaceholder(live = live, brush = brush)
                    }
                }
            }
        }
    }
}

/**
 * Shimmer silhouette of one tile, mirroring the real card column (image + optional title line +
 * trailing zero-height box with 6dp gaps — see NuvioPosterCard) plus the live tiles' EPG line,
 * all sized from the user's poster style so pending and resolved rows are the same height.
 */
@Composable
private fun XtreamHubTilePlaceholder(
    live: Boolean,
    brush: Brush,
) {
    val style = rememberPosterCardStyleUiState()
    val landscape = live || style.catalogLandscapeModeEnabled
    val cardWidth = if (landscape) landscapePosterWidth(style.widthDp) else style.widthDp.dp
    val cardHeight = if (landscape) landscapePosterHeightForWidth(cardWidth) else style.heightDp.dp
    val cardShape = RoundedCornerShape(style.cornerRadiusDp.dp)
    Column(modifier = Modifier.width(cardWidth)) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardHeight)
                    .clip(cardShape)
                    .background(brush),
            )
            if (!style.hideLabelsEnabled) {
                // A blank Text with the real title style keeps exactly one line of its height.
                Text(
                    text = " ",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .clip(RoundedCornerShape(NuvioTokens.Radius.sm))
                        .background(brush),
                )
            }
            Box(modifier = Modifier.height(NuvioTokens.Space.none))
        }
        if (live) {
            Text(
                text = " ",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier
                    .padding(top = NuvioTokens.Space.s2, start = NuvioTokens.Space.s2, end = NuvioTokens.Space.s2)
                    .fillMaxWidth(0.5f)
                    .clip(RoundedCornerShape(NuvioTokens.Radius.xs))
                    .background(brush),
            )
        }
    }
}

/** Error / empty vocabulary shared with home: NuvioSurfaceCard + primary action. */
@Composable
internal fun XtreamHubMessageCard(
    title: String,
    message: String,
    sectionPadding: Dp,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = sectionPadding, vertical = NuvioTokens.Space.s8),
    ) {
        HomeEmptyStateCard(
            title = title,
            message = message,
            actionLabel = actionLabel,
            onActionClick = onAction,
            secondaryActionLabel = secondaryActionLabel,
            onSecondaryActionClick = onSecondaryAction,
            footer = footer,
        )
    }
}

@Composable
private fun XtreamHubNoPlaylistState(hasConfiguredAccounts: Boolean, onAddProvider: () -> Unit, onEnterSetupCode: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    BoxWithConstraints(modifier = modifier.fillMaxSize().background(tokens.colors.background)) {
        val sectionPadding = homeSectionHorizontalPaddingForWidth(maxWidth.value)
        val tabletTopInset = if (maxWidth >= 768.dp) TABLET_TOP_BAR_INSET else 0.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = tabletTopInset)
                .padding(horizontal = sectionPadding, vertical = NuvioTokens.Space.s16),
        ) {
            HomeEmptyStateCard(
                title = if (hasConfiguredAccounts) stringResource(Res.string.compose_iptv_hub_disabled_title) else stringResource(Res.string.compose_iptv_hub_no_provider_title),
                message = if (hasConfiguredAccounts) stringResource(Res.string.compose_iptv_hub_disabled_message) else stringResource(Res.string.compose_iptv_hub_no_provider_message),
                actionLabel = if (hasConfiguredAccounts) "Sources on this device" else stringResource(Res.string.compose_iptv_hub_add_provider),
                onActionClick = if (hasConfiguredAccounts) ({ com.nuvio.app.core.sources.DeviceSources.showSettings.value = true }) else onAddProvider,
                secondaryActionLabel = if (hasConfiguredAccounts) stringResource(Res.string.compose_iptv_hub_disabled_action) else stringResource(Res.string.provider_setup_have_code),
                onSecondaryActionClick = if (hasConfiguredAccounts) onAddProvider else onEnterSetupCode,
            )
        }
    }
}

private val TABLET_TOP_BAR_INSET = 72.dp

/**
 * How many rows past the one that just appeared get their items fetched early. Deliberately small:
 * category responses are large, so the win (rows arriving filled in) has to stay cheap. The hard
 * bounds live in XtreamHubRepository, which caps concurrent fetches and drops prefetches once
 * enough are outstanding.
 */
private const val CATEGORY_PREFETCH_LOOKAHEAD = 3
private const val PLACEHOLDER_TILE_COUNT = 6
private const val SKELETON_SHELF_COUNT = 3
private const val ADD_PLAYLIST_OPTION_KEY = "__add_playlist__"
private const val SPECIAL_CATEGORY_PREFIX = "__live_"
private const val SPECIAL_FAVORITES_ID = "${SPECIAL_CATEGORY_PREFIX}favorites__"
private const val PIN_SUGGESTIONS_KEY = "pin_suggestions"
private const val SPECIAL_RECENT_ID = "${SPECIAL_CATEGORY_PREFIX}recent__"
private const val SPECIAL_ALL_FAVORITES_ID = "${SPECIAL_CATEGORY_PREFIX}all_favorites__"

/** F10: a favourite / recent shows the same cleaned name as the playlist's own rows. */
private fun MetaPreview.withSavedChannelName(accounts: List<XtreamAccount>): MetaPreview =
    copy(name = savedChannelDisplayName(name, id, accounts))

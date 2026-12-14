package com.nuvio.app.features.iptv

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Fix 1 (sticky provider): the hub's last on-screen selection — provider id + section tab name —
 * persisted per profile via [XtreamAccountStorage.saveHubSelectionJson] and restored on the next
 * fresh entry (cold start, or any resetForProfile).
 *
 * Deliberately DEVICE-LOCAL UI state: it lives in the local prefs bag, NOT on the [XtreamAccount],
 * precisely so it never rides the account sync — which provider you were browsing on this device
 * is not a fact about the playlist. Category and scroll state stay session-only on purpose.
 */
@Serializable
internal data class XtreamHubSelection(
    val accountId: String? = null,
    val section: String? = null,
)

private val hubSelectionJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** Corrupted or absent storage reads as "nothing remembered", never a throw. */
internal fun parseHubSelection(json: String?): XtreamHubSelection? {
    if (json.isNullOrBlank()) return null
    return try {
        hubSelectionJson.decodeFromString<XtreamHubSelection>(json)
    } catch (e: Exception) {
        null
    }
}

internal fun encodeHubSelection(selection: XtreamHubSelection): String =
    hubSelectionJson.encodeToString(XtreamHubSelection.serializer(), selection)

/**
 * Which account the hub lands on. The in-session choice wins; a fresh entry (current == null)
 * restores the remembered provider — but only while that account still exists AND is enabled.
 * Otherwise the first ENABLED account (the pre-fix behavior): a remembered id whose playlist was
 * deleted or toggled off must fall back, never resurrect. Content-type clamping (a section the
 * account has disabled) stays the caller's job — this only decides WHICH account.
 */
internal fun resolveStickyAccount(
    current: String?,
    remembered: String?,
    accounts: List<XtreamAccount>,
): String? {
    val enabled = accounts.filter { it.availableOnDevice }
    return (current ?: remembered)?.takeIf { id -> enabled.any { it.id == id } }
        ?: enabled.firstOrNull()?.id
}

/**
 * The remembered section tab (stored by name), tolerating junk or names written by other builds —
 * anything unrecognized reads as "nothing remembered" and yields [fallback], never a throw.
 */
internal fun resolveStickySection(remembered: String?, fallback: XtreamHubSection): XtreamHubSection =
    XtreamHubSection.entries.firstOrNull { it.name == remembered } ?: fallback

/**
 * Whether the hub's account snapshot has fallen behind the playlist store and must re-sync.
 *
 * The hub copies the ENABLED playlists into its own state; it never read the store again, and since
 * the root tab host keeps a visited tab composed (upstream "reduce root tab switch stalls"), the
 * screen's one-shot load no longer re-ran on return — so a playlist added from Settings (or
 * removed, or synced in) stayed invisible until an app restart. True when the hub was never loaded
 * or was reset (a removal wipes it), or the enabled list differs; false when nothing changed, so a
 * repeat emission never re-drives the hub.
 */
internal fun hubNeedsAccountSync(hub: XtreamHubUiState, playlists: List<XtreamAccount>): Boolean =
    !hub.accountsLoaded || hub.hasConfiguredAccounts != playlists.isNotEmpty() || hub.accounts != playlists.filter { it.availableOnDevice }

/**
 * UX389 (ported from the TV redesign): where the hub opens. A remembered tab used to be restored without
 * asking whether it had anything, so a playlist with no series reopened on "Nothing here". Pure, so it
 * tests without the repository.
 */
internal object HubEntrySectionPolicy {
    /** Tab order, Live TV first. */
    private val ORDER = listOf(XtreamHubSection.LIVE, XtreamHubSection.MOVIES, XtreamHubSection.SERIES)

    /**
     * The tab a fresh entry opens on: the remembered one while it is enabled and not known to be empty, else the
     * first enabled tab not known to be empty, else the first enabled tab. [knownEmpty] holds only positive
     * evidence (a portal that reported no series), never "not loaded yet".
     */
    fun initial(
        remembered: XtreamHubSection?,
        enabled: Set<XtreamHubSection>,
        knownEmpty: Set<XtreamHubSection>,
    ): XtreamHubSection {
        remembered?.takeIf { it in enabled && it !in knownEmpty }?.let { return it }
        return ORDER.firstOrNull { it in enabled && it !in knownEmpty }
            ?: ORDER.firstOrNull { it in enabled }
            ?: XtreamHubSection.LIVE
    }

    /**
     * UX273 (DR-62): the tab after the viewer picks another playlist. The current tab stays while the new playlist
     * has it enabled and it is not known to be empty; otherwise the first of Live TV, Movies, Series that qualifies.
     * Same rule as entry, so a switch can never strand the viewer on a tab the new playlist lacks.
     */
    fun afterSwitch(
        current: XtreamHubSection,
        enabled: Set<XtreamHubSection>,
        knownEmpty: Set<XtreamHubSection>,
    ): XtreamHubSection = initial(remembered = current, enabled = enabled, knownEmpty = knownEmpty)

    /**
     * UX5 (sim pass 2026-11-16): whether the hub search is still open when the viewer comes back. A bare search
     * (nothing typed, or too short to have searched) is treated like an empty tab: it closes on leave, so the hub
     * reopens on its section instead of a bare input prompt. A real query keeps the viewer's results.
     */
    fun keepsSearchOnLeave(query: String): Boolean = query.trim().length >= IptvHubSearchPolicy.MIN_QUERY_LENGTH

    /** How a Movies/Series tab's load ended, for the entry and after-switch hand-over. */
    enum class EntryOutcome { PENDING, CONTENT, EMPTY, FAILED }

    /**
     * UX273 (DR-62), device pass 2026-12-11: a tab is empty when the viewer would see "Nothing here yet", not only
     * when the category LIST came back empty. A portal can list series categories that each hold nothing; the list
     * then loads fine, every row loads Empty, and the hand-over must still happen. Same predicate as
     * [IptvHubEmptyPolicy.showsEmptyState]: rows that loaded with no items count as nothing. A row still loading
     * keeps the decision PENDING (never cleared early); one row with items is CONTENT; a failed row is FAILED, which
     * shows its Retry and never hands over.
     */
    fun entryOutcome(categoriesLoad: LoadStatus, categories: List<XtreamHubCategory>): EntryOutcome = when (categoriesLoad) {
        is LoadStatus.Empty -> EntryOutcome.EMPTY
        is LoadStatus.Failed -> EntryOutcome.FAILED
        is LoadStatus.Loaded -> when {
            categories.any { it.items.isNotEmpty() } -> EntryOutcome.CONTENT
            categories.any { it.load is LoadStatus.Failed } -> EntryOutcome.FAILED
            categories.all { it.loaded } -> EntryOutcome.EMPTY
            else -> EntryOutcome.PENDING
        }
        else -> EntryOutcome.PENDING
    }

    /** The tab to hand over to when the entry tab [current] proved empty; null once every enabled tab was [tried]. */
    fun advanceFrom(
        current: XtreamHubSection,
        enabled: Set<XtreamHubSection>,
        tried: Set<XtreamHubSection>,
    ): XtreamHubSection? = ORDER.firstOrNull { it in enabled && it != current && it !in tried }
}

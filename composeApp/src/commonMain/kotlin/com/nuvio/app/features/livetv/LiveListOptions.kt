package com.nuvio.app.features.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.overlay.ChannelQuickFilter
import com.nuvio.app.features.iptv.overlay.ChannelSortMode
import com.nuvio.app.features.iptv.overlay.LiveListPrefs
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.livetv_list_clear_filters
import nuvio.composeapp.generated.resources.livetv_list_custom_hint
import nuvio.composeapp.generated.resources.livetv_list_filter_catch_up
import nuvio.composeapp.generated.resources.livetv_list_filter_favourites
import nuvio.composeapp.generated.resources.livetv_list_filter_has_guide
import nuvio.composeapp.generated.resources.livetv_list_filter_remove
import nuvio.composeapp.generated.resources.livetv_list_filtered_empty
import nuvio.composeapp.generated.resources.livetv_list_options_title
import nuvio.composeapp.generated.resources.livetv_list_show_only
import nuvio.composeapp.generated.resources.livetv_list_sort_az
import nuvio.composeapp.generated.resources.livetv_list_sort_button
import nuvio.composeapp.generated.resources.livetv_list_sort_categories
import nuvio.composeapp.generated.resources.livetv_list_sort_channels
import nuvio.composeapp.generated.resources.livetv_list_sort_custom
import nuvio.composeapp.generated.resources.livetv_list_sort_playlist
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * F32 + F3: the Live TV list's "Sort & filter" control. A pill naming the current channel sort opens
 * the options sheet; every active quick filter shows as its own tag with a remove button (F3: a tag
 * shows while a filter is on, so a narrowed list is never a mystery). Render-only: the choices are
 * the caller's ([com.nuvio.app.features.iptv.overlay.IptvOverlayRepository] persists and syncs them).
 *
 * Apple TV draws its own SwiftUI menu, so tvosCore excludes this file.
 */
@Composable
internal fun LiveListOptionsBar(
    prefs: LiveListPrefs,
    activeFilters: List<ChannelQuickFilter>,
    onOpen: () -> Unit,
    onRemoveFilter: (ChannelQuickFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.nuvio.colors
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pill(onClick = onOpen, selected = false) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
            Text(
                stringResource(Res.string.livetv_list_sort_button, stringResource(sortLabel(prefs.channelSort))),
                color = colors.textPrimary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        activeFilters.forEach { filter ->
            val label = stringResource(filterLabel(filter))
            val removeLabel = stringResource(Res.string.livetv_list_filter_remove, label)
            Pill(
                onClick = { onRemoveFilter(filter) },
                selected = true,
                modifier = Modifier.semantics { contentDescription = removeLabel },
            ) {
                Text(label, color = colors.onAccent, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Filled.Close, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun Pill(
    onClick: () -> Unit,
    selected: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(NuvioTokens.Space.s16))
            .background(if (selected) colors.accent else colors.surfaceCard)
            .clickable(onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s6),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** The options sheet: channel sort, category sort, then the quick filters this playlist can offer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveListOptionsSheet(
    prefs: LiveListPrefs,
    offeredFilters: List<ChannelQuickFilter>,
    onChannelSort: (ChannelSortMode) -> Unit,
    onCategorySort: (ChannelSortMode) -> Unit,
    onToggleFilter: (ChannelQuickFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.nuvio.colors
    NuvioModalBottomSheet(
        onDismissRequest = { scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) } },
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = NuvioTokens.Space.s16)) {
            Text(
                stringResource(Res.string.livetv_list_options_title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8),
            )
            SortSection(Res.string.livetv_list_sort_channels, prefs.channelSort, onChannelSort)
            if (prefs.channelSort == ChannelSortMode.CUSTOM) {
                Text(
                    stringResource(Res.string.livetv_list_custom_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s4),
                )
            }
            NuvioBottomSheetDivider()
            SortSection(Res.string.livetv_list_sort_categories, prefs.categorySort, onCategorySort)
            if (offeredFilters.isNotEmpty()) {
                NuvioBottomSheetDivider()
                NuvioSectionLabel(
                    stringResource(Res.string.livetv_list_show_only),
                    modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8),
                )
                offeredFilters.forEach { filter ->
                    val on = filter in prefs.filters
                    NuvioBottomSheetActionRow(
                        title = stringResource(filterLabel(filter)),
                        onClick = { onToggleFilter(filter) },
                        selected = on,
                        icon = if (on) Icons.Filled.Check else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun SortSection(title: StringResource, current: ChannelSortMode, onPick: (ChannelSortMode) -> Unit) {
    NuvioSectionLabel(
        stringResource(title),
        modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8),
    )
    ChannelSortMode.entries.forEach { mode ->
        NuvioBottomSheetActionRow(
            title = stringResource(sortLabel(mode)),
            onClick = { onPick(mode) },
            selected = mode == current,
            icon = if (mode == current) Icons.Filled.Check else null,
        )
    }
}

/** Filters are on and nothing matched: say so and offer the one action that fixes it. */
@Composable
internal fun LiveListFilteredEmpty(onClear: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.nuvio.colors
    Column(
        modifier = modifier.padding(NuvioTokens.Space.s16),
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
    ) {
        Text(stringResource(Res.string.livetv_list_filtered_empty), color = colors.textSecondary)
        Pill(onClick = onClear, selected = true) {
            Text(stringResource(Res.string.livetv_list_clear_filters), color = colors.onAccent, style = MaterialTheme.typography.labelLarge)
        }
    }
}

internal fun sortLabel(mode: ChannelSortMode): StringResource = when (mode) {
    ChannelSortMode.PLAYLIST -> Res.string.livetv_list_sort_playlist
    ChannelSortMode.ALPHABETICAL -> Res.string.livetv_list_sort_az
    ChannelSortMode.CUSTOM -> Res.string.livetv_list_sort_custom
}

internal fun filterLabel(filter: ChannelQuickFilter): StringResource = when (filter) {
    ChannelQuickFilter.FAVOURITES -> Res.string.livetv_list_filter_favourites
    ChannelQuickFilter.HAS_GUIDE -> Res.string.livetv_list_filter_has_guide
    ChannelQuickFilter.CATCH_UP -> Res.string.livetv_list_filter_catch_up
}

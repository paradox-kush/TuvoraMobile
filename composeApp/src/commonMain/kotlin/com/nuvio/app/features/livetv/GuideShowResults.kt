package com.nuvio.app.features.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Action
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Airing
import com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy.Timing
import com.nuvio.app.features.notifications.ProgrammeReminderPolicy
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_livetv_catchup_watch
import nuvio.composeapp.generated.resources.compose_livetv_search_airing_at
import nuvio.composeapp.generated.resources.compose_livetv_search_airing_now
import nuvio.composeapp.generated.resources.compose_livetv_search_airings
import nuvio.composeapp.generated.resources.compose_livetv_search_record
import nuvio.composeapp.generated.resources.compose_livetv_search_remind
import nuvio.composeapp.generated.resources.compose_livetv_search_reminder_set
import nuvio.composeapp.generated.resources.compose_livetv_search_replay
import nuvio.composeapp.generated.resources.compose_livetv_search_shows_count
import nuvio.composeapp.generated.resources.compose_livetv_search_shows_failed
import nuvio.composeapp.generated.resources.compose_livetv_search_shows_none
import nuvio.composeapp.generated.resources.compose_livetv_search_shows_searching
import nuvio.composeapp.generated.resources.compose_livetv_search_tab_channels
import nuvio.composeapp.generated.resources.compose_livetv_search_tab_shows
import nuvio.composeapp.generated.resources.programme_reminder_notifications_off
import nuvio.composeapp.generated.resources.programme_reminder_open_settings
import org.jetbrains.compose.resources.stringResource

/** "Channels (3)" | "Shows in the guide (2)" under the search box. */
@Composable
internal fun GuideSearchTabs(
    channelCount: Int,
    showState: GuideShowSearchState,
    selected: GuideSearchTab,
    onSelect: (GuideSearchTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        Chip(
            label = stringResource(Res.string.compose_livetv_search_tab_channels, channelCount),
            selected = selected == GuideSearchTab.CHANNELS,
            onClick = { onSelect(GuideSearchTab.CHANNELS) },
        )
        Chip(
            label = if (showState.status == LoadStatus.Loaded) {
                stringResource(Res.string.compose_livetv_search_shows_count, showState.groups.size)
            } else {
                stringResource(Res.string.compose_livetv_search_tab_shows)
            },
            selected = selected == GuideSearchTab.SHOWS,
            onClick = { onSelect(GuideSearchTab.SHOWS) },
        )
    }
}

/** Every airing of the matching shows, grouped by show, with what each airing can do now. */
@Composable
internal fun GuideShowResults(
    state: GuideShowSearchState,
    nowMs: Long,
    reminderIds: Set<String>,
    onAction: (Airing, Action) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /** A reminder is set but the OS refuses Tuvora's notifications: say so, with the way to fix it. */
    notificationsBlocked: Boolean = false,
    onOpenNotificationSettings: () -> Unit = {},
) {
    val colors = MaterialTheme.nuvio.colors
    val status = BoundedLoad.effectiveAt(state.status, nowMs)
    if (state.groups.isEmpty()) {
        Column(modifier = modifier.padding(NuvioTokens.Space.s12), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
            when (status) {
                is LoadStatus.Failed -> {
                    Text(stringResource(Res.string.compose_livetv_search_shows_failed), color = colors.textSecondary)
                    Chip(label = stringResource(Res.string.action_retry), selected = false, onClick = onRetry)
                }
                LoadStatus.Empty, LoadStatus.Loaded ->
                    Text(stringResource(Res.string.compose_livetv_search_shows_none, state.query.trim()), color = colors.textSecondary)
                is LoadStatus.Loading ->
                    Text(stringResource(Res.string.compose_livetv_search_shows_searching), color = colors.textSecondary)
                LoadStatus.Idle -> Unit
            }
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4),
    ) {
        if (notificationsBlocked) item(key = "notifications-off") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s4),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
            ) {
                Text(
                    text = stringResource(Res.string.programme_reminder_notifications_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                Chip(label = stringResource(Res.string.programme_reminder_open_settings), selected = false, onClick = onOpenNotificationSettings)
            }
        }
        state.groups.forEach { group ->
            item(key = "g:" + group.key) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        start = NuvioTokens.Space.s12, end = NuvioTokens.Space.s12, top = NuvioTokens.Space.s12,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(Res.string.compose_livetv_search_airings, group.airings.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                }
            }
            items(group.airings, key = { "a:" + group.key + ":" + it.channel.contentId + "@" + it.startMs }) { airing ->
                AiringRow(
                    airing = airing,
                    reminderSet = ProgrammeReminderPolicy.idOf(airing.channel.contentId, airing.startMs) in reminderIds,
                    onAction = { onAction(airing, it) },
                )
            }
        }
    }
}

@Composable
private fun AiringRow(airing: Airing, reminderSet: Boolean, onAction: (Action) -> Unit) {
    val colors = MaterialTheme.nuvio.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = airing.channel.name,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when (airing.timing) {
                    Timing.NOW -> stringResource(Res.string.compose_livetv_search_airing_now, liveClockLabel(airing.endMs))
                    else -> stringResource(Res.string.compose_livetv_search_airing_at, liveDayLabel(airing.startMs), liveClockLabel(airing.startMs))
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (airing.timing == Timing.NOW) colors.textPrimary else colors.textMuted,
                maxLines = 1,
            )
        }
        airing.actions.forEach { action ->
            Chip(
                label = when (action) {
                    Action.WATCH -> stringResource(Res.string.compose_livetv_catchup_watch)
                    Action.REPLAY -> stringResource(Res.string.compose_livetv_search_replay)
                    Action.RECORD -> stringResource(Res.string.compose_livetv_search_record)
                    Action.REMIND -> if (reminderSet) stringResource(Res.string.compose_livetv_search_reminder_set)
                    else stringResource(Res.string.compose_livetv_search_remind)
                },
                selected = action == Action.REMIND && reminderSet,
                onClick = { onAction(action) },
            )
        }
    }
}

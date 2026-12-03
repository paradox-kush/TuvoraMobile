package com.nuvio.app.features.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_livetv_backup_chip
import nuvio.composeapp.generated.resources.compose_livetv_sources_chip
import nuvio.composeapp.generated.resources.compose_livetv_sources_hint
import nuvio.composeapp.generated.resources.compose_livetv_sources_playing
import nuvio.composeapp.generated.resources.compose_livetv_sources_row
import nuvio.composeapp.generated.resources.compose_livetv_sources_title
import org.jetbrains.compose.resources.stringResource

/**
 * F1/F2: the chip under the player that says how many copies the channel has ("Sources · 3"), or — after an automatic
 * failover — which backup is playing ("Backup · Playlist B"). Tapping it opens [LiveChannelSourcesSheet]. Draws
 * nothing for a channel with a single copy that is playing as picked.
 */
@Composable
internal fun LiveSourcesChip(copyCount: Int, backupPlaylist: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val text = when {
        backupPlaylist != null -> stringResource(Res.string.compose_livetv_backup_chip, backupPlaylist)
        copyCount > 1 -> stringResource(Res.string.compose_livetv_sources_chip, copyCount)
        else -> return
    }
    val colors = MaterialTheme.nuvio.colors
    val tint = if (backupPlaylist != null) colors.accent else colors.textSecondary
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(NuvioTokens.Radius.sm))
            .background(colors.surfaceCard)
            .clickable(onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s4),
    )
}

/** F1: every copy of the channel, the one playing marked; picking one tunes it (a viewer's pick restarts failover). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveChannelSourcesSheet(
    channelName: String,
    copies: List<LiveChannelCopy>,
    playingContentId: String,
    onPick: (LiveChannelCopy) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit = {}) {
        then()
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }
    NuvioModalBottomSheet(onDismissRequest = { close() }, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(bottom = nuvioSafeBottomPadding(tokens.spacing.screenHorizontal))) {
            Text(
                text = stringResource(Res.string.compose_livetv_sources_title, channelName),
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8),
            )
            Text(
                text = stringResource(Res.string.compose_livetv_sources_hint),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.colors.textMuted,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s16),
            )
            NuvioBottomSheetDivider()
            copies.forEach { copy ->
                val playing = copy.contentId == playingContentId
                NuvioBottomSheetActionRow(
                    title = stringResource(Res.string.compose_livetv_sources_row, copy.channelName, copy.playlistName),
                    icon = if (playing) Icons.Default.PlayArrow else null,
                    selected = playing,
                    trailingContent = if (playing) {
                        {
                            Text(
                                text = stringResource(Res.string.compose_livetv_sources_playing),
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.colors.accent,
                            )
                        }
                    } else null,
                    onClick = { close { if (!playing) onPick(copy) } },
                )
            }
        }
    }
}

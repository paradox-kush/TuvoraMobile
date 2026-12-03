package com.nuvio.app.features.iptv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.overlay.HiddenItemsUiState
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy.HiddenItem
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy.HiddenKind

/**
 * "Hidden channels & groups" for one playlist (F02): everything hidden on this device or on the
 * website, each with Unhide. Renders [state] only; the controller owns loading and the writes.
 */
@Composable
internal fun IptvHiddenItemsDialog(
    playlistName: String,
    state: HiddenItemsUiState,
    onUnhide: (HiddenItem) -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val status = rememberEffectiveLoadStatus(state.load)
    DialogSurface(onDismissRequest = onDismiss, title = "Hidden in $playlistName") {
        when {
            status is LoadStatus.Loading -> Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                NuvioLoadingIndicator()
            }
            // A failed load is not "nothing hidden" — that told the viewer their hides were gone.
            status is LoadStatus.Failed ->
                Text("Couldn’t load the hidden list.", color = MaterialTheme.nuvio.colors.textSecondary)
            state.items.isEmpty() -> Text(
                "Nothing is hidden in this playlist. To hide a channel, long-press it in the Live TV guide; " +
                    "to hide a group, open it in the IPTV hub and choose Hide group.",
                color = MaterialTheme.nuvio.colors.textSecondary,
            )
            else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(state.items, key = { it.kind.name + it.key }) { item ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.name, color = MaterialTheme.nuvio.colors.textPrimary)
                            Text(hiddenItemKindLabel(item), color = MaterialTheme.nuvio.colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                        NuvioActionLabel(text = "Unhide", modifier = Modifier.padding(start = 12.dp), onClick = { onUnhide(item) })
                    }
                }
            }
        }
        DialogButtons {
            if (status is LoadStatus.Failed) {
                DialogButton(text = "Close", onClick = onDismiss)
                DialogButton(text = "Retry", style = DialogButtonStyle.Primary, onClick = onRetry)
            } else {
                DialogButton(text = "Done", style = DialogButtonStyle.Primary, onClick = onDismiss)
            }
        }
    }
}

internal fun hiddenItemKindLabel(item: HiddenItem): String = when (item.kind) {
    HiddenKind.CHANNEL -> "Channel"
    HiddenKind.GROUP -> when (item.contentType) {
        CONTENT_TYPE_MOVIES -> "Movie group"
        CONTENT_TYPE_SERIES -> "Series group"
        else -> "Channel group"
    }
}

package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.internal.chat.RecentChatsUi
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/**
 * K3 "Recent chats": this profile's chats on this device. A failed read says so with Retry and is never drawn as
 * "No chats yet" (DR-46, §5).
 */
@Composable
internal fun AskRecentChats(
    recent: RecentChatsUi,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    when (recent) {
        RecentChatsUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
        RecentChatsUi.Failed -> Column(Modifier.fillMaxWidth().padding(tokens.spacing.sheetPadding)) {
            NuvioSurfaceCard {
                Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
                    Text(AssistantCopy.RECENT_FAILED, style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
                    NuvioPrimaryButton(text = AssistantCopy.RETRY, onClick = onRetry)
                }
            }
        }
        is RecentChatsUi.Loaded -> LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(tokens.spacing.sheetPadding),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
        ) {
            if (recent.chats.isEmpty()) {
                item { QuietLine(PhoneAskCopy.NO_RECENT_CHATS) }
            }
            items(recent.chats, key = { it.id }) { chat ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(chat.id) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        chat.titleLine(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    NuvioIconActionButton(icon = Icons.Filled.Delete, contentDescription = AssistantCopy.DELETE, onClick = { onDelete(chat.id) })
                }
            }
            if (recent.chats.isNotEmpty()) {
                item { SecondaryButton(AssistantCopy.DELETE_CHATS, onClick = onDeleteAll) }
            }
        }
    }
}

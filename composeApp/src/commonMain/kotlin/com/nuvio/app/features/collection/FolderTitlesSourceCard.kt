package com.nuvio.app.features.collection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_remove
import nuvio.composeapp.generated.resources.collections_editor_titles_source_subtitle
import nuvio.composeapp.generated.resources.source_tmdb
import org.jetbrains.compose.resources.stringResource

/**
 * The folder editor's card for a picked-titles source (discovery bricks, K2). A fork addition kept
 * out of upstream's `CollectionEditorScreen.kt` (DR-29); laid out like upstream's TMDB source card
 * beside it, with upstream's icon button for Remove.
 */
@Composable
internal fun FolderTitlesSourceCard(
    source: CollectionSource,
    onRemove: () -> Unit,
) {
    NuvioSurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = source.title?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.source_tmdb),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        Res.string.collections_editor_titles_source_subtitle,
                        PickedTitlesPolicy.subtitleCount(source.items),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NuvioIconActionButton(
                icon = Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.action_remove),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(36.dp),
                onClick = onRemove,
            )
        }
    }
}

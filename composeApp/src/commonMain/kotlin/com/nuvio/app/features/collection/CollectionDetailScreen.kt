package com.nuvio.app.features.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.landscapePosterWidth
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.home.components.CollectionFolderCard
import com.nuvio.app.navigation.LocalUseNativeNavigation
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.collections_detail_empty
import org.jetbrains.compose.resources.stringResource

/**
 * "See all" for a Home collection row: every folder of the collection as a grid of the same tiles.
 * Pure UI: the caller hands in the collections list; [CollectionRowPolicy] decides what shows.
 */
@Composable
fun CollectionDetailScreen(
    collections: List<Collection>,
    collectionId: String,
    title: String,
    onBack: () -> Unit,
    onFolderClick: (collectionId: String, folderId: String) -> Unit,
) {
    val useNativeNavigation = LocalUseNativeNavigation.current
    val state = remember(collections, collectionId) {
        CollectionRowPolicy.resolve(collections, collectionId)
    }
    val posterCardStyle = rememberPosterCardStyleUiState()
    val tileWidth = if (
        posterCardStyle.catalogLandscapeModeEnabled ||
        (state as? CollectionGridState.Folders)?.folders?.any { it.posterShape == PosterShape.Landscape } == true
    ) {
        landscapePosterWidth(posterCardStyle.widthDp)
    } else {
        posterCardStyle.widthDp.dp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (!useNativeNavigation) {
            NuvioScreenHeader(
                title = title,
                modifier = Modifier.padding(horizontal = 16.dp),
                onBack = onBack,
            )
        }

        when (state) {
            CollectionGridState.Empty -> Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(Res.string.collections_detail_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            is CollectionGridState.Folders -> LazyVerticalGrid(
                // Slightly under the tile width so a phone fits three tiles; tiles fill their cell.
                columns = GridCells.Adaptive(minSize = tileWidth - 10.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 8.dp,
                    bottom = nuvioSafeBottomPadding(16.dp),
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(state.folders, key = { it.id }) { folder ->
                    CollectionFolderCard(
                        folder = folder,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onFolderClick(collectionId, folder.id) },
                    )
                }
            }
        }
    }
}

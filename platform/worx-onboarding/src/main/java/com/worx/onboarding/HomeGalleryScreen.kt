package com.worx.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

enum class HomeGalleryAction {
    NEW_UI_CANVAS,
    NEW_VECTOR_ICON,
    AUDIT_SCREENSHOT,
    IMPORT_OPENCODE_BUNDLE,
    REPLAY_PLAYGROUND,
}

private data class GalleryTileSpec(
    val action: HomeGalleryAction,
    val title: String,
    val subtitle: String,
)

private val DEFAULT_TILES = listOf(
    GalleryTileSpec(
        action = HomeGalleryAction.NEW_UI_CANVAS,
        title = "New UI Canvas",
        subtitle = "Phone, tablet, or web Flex/Grid frame",
    ),
    GalleryTileSpec(
        action = HomeGalleryAction.NEW_VECTOR_ICON,
        title = "New Vector Icon",
        subtitle = "Square kurbo grid artboard",
    ),
    GalleryTileSpec(
        action = HomeGalleryAction.AUDIT_SCREENSHOT,
        title = "Audit Screenshot",
        subtitle = "Locked underlay + Redline mode",
    ),
    GalleryTileSpec(
        action = HomeGalleryAction.IMPORT_OPENCODE_BUNDLE,
        title = "Import OpenCode Bundle",
        subtitle = "Open scene.json + spec.css handoff",
    ),
    GalleryTileSpec(
        action = HomeGalleryAction.REPLAY_PLAYGROUND,
        title = "Replay Playground",
        subtitle = "Interactive 5-step scratch tour",
    ),
)

@Composable
fun HomeGalleryScreen(
    onActionSelected: (HomeGalleryAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "LinoWorx",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 200.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(DEFAULT_TILES, key = { it.action.name }) { tile ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onActionSelected(tile.action) }
                        .semantics { contentDescription = tile.title },
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 3.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = tile.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = tile.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

package com.nuvio.app.features.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTokens
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_livetv_game
import org.jetbrains.compose.resources.stringResource

/**
 * S1b: the live player's Game control — shown only while this channel is confidently showing a known game
 * (NowShowingGamePolicy); opens that game's page over the player. A labelled pill, not an icon: "Game" says what it does.
 */
@Composable
internal fun LiveGameChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(Res.string.compose_livetv_game),
        style = MaterialTheme.typography.labelLarge,
        color = Color.White,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s12, vertical = NuvioTokens.Space.s8),
    )
}

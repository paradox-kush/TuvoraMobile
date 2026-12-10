package com.nuvio.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow

/**
 * The icon-and-label button the Live TV programme sheet uses, shared so other sheets look the same.
 * Built on upstream's dialog-button metrics (DR-29): [NuvioThemeTokens.shapes] button shape, 48 dp
 * minimum height, a small icon and `labelLarge`, so it reads as the same control as [DialogButton].
 */
@Composable
fun NuvioSheetActionButton(
    icon: ImageVector,
    label: String,
    background: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: Color? = null,
) {
    val tokens = MaterialTheme.nuvio
    val shape = tokens.shapes.button
    Row(
        modifier = modifier
            .heightIn(min = NuvioTokens.Space.s48)
            .clip(shape)
            .then(
                if (border != null) {
                    Modifier.border(tokens.borders.thin, border, shape)
                } else {
                    Modifier
                },
            )
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = NuvioTokens.Space.s16),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(tokens.icons.sm))
        Spacer(Modifier.width(NuvioTokens.Space.s8))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

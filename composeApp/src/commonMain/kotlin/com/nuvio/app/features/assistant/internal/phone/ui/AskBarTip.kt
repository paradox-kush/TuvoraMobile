package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

private val MAX_WIDTH = 320.dp
private val SIDE_MARGIN = 16.dp
private val POINTER_WIDTH = 16.dp
private val POINTER_HEIGHT = 8.dp

/**
 * DR-56 E1: the one-time tip over the Compose phone bar, pointing at Search. Neutral surface (gold is for forward
 * buttons only). No timer: it leaves on [onClose], on a tap (which opens Search, [onTap]) or when the shell says the
 * person moved on. [anchorFraction]: where Search's centre sits across the bar, 0 to 1. Thin: Ask decides when it shows.
 */
@Composable
internal fun AskBarTip(anchorFraction: Float, onClose: () -> Unit, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val bubbleWidth: Dp = minOf(maxWidth - SIDE_MARGIN * 2, MAX_WIDTH)
        val anchor = maxWidth * anchorFraction.coerceIn(0f, 1f)
        val left = (anchor - bubbleWidth / 2).coerceIn(SIDE_MARGIN, maxOf(SIDE_MARGIN, maxWidth - bubbleWidth - SIDE_MARGIN))
        Column(Modifier.offset(x = left).width(bubbleWidth)) {
            Surface(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onTap),
                color = tokens.colors.surfaceSheet,
                contentColor = tokens.colors.textPrimary,
                shape = tokens.shapes.card,
                border = BorderStroke(tokens.borders.hairline, tokens.colors.borderSubtle),
                shadowElevation = tokens.elevation.flat,
            ) {
                Row(
                    Modifier.padding(start = tokens.spacing.cardPadding, top = tokens.spacing.controlGap, bottom = tokens.spacing.controlGap),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(PhoneAskCopy.TIP_TITLE, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = tokens.colors.textPrimary)
                        Text(PhoneAskCopy.TIP_BODY, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
                    }
                    NuvioIconActionButton(icon = Icons.Filled.Close, contentDescription = AssistantCopy.CLOSE, onClick = onClose)
                }
            }
            val fill = tokens.colors.surfaceSheet
            Canvas(
                Modifier
                    .offset(x = (anchor - left - POINTER_WIDTH / 2).coerceIn(0.dp, bubbleWidth - POINTER_WIDTH))
                    .width(POINTER_WIDTH)
                    .height(POINTER_HEIGHT),
            ) {
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width / 2f, size.height)
                    close()
                }
                drawPath(path, fill)
            }
        }
    }
}

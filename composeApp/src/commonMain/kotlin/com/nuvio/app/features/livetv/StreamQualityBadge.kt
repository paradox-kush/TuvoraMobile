package com.nuvio.app.features.livetv

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioTokens
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.stream_quality_badge_cd
import org.jetbrains.compose.resources.stringResource

/**
 * F61: the learned quality of a live channel as a small outlined pill (`FHD 50`), or nothing when the channel
 * has not been played (or checked) on this device. Outlined rather than filled so it never competes with the
 * REC / LIVE badges, which are filled. Apple TV draws its own in SwiftUI (tvosCore excludes Compose files).
 */
@Composable
internal fun StreamQualityBadge(contentId: String, color: Color, modifier: Modifier = Modifier, compact: Boolean = false) {
    val badges by StreamQualityBadges.badges.collectAsStateWithLifecycle()
    val quality = badges[contentId] ?: return
    StreamQualityPill(quality, color, modifier, compact)
}

@Composable
internal fun StreamQualityPill(quality: StreamQuality, color: Color, modifier: Modifier = Modifier, compact: Boolean = false) {
    val description = stringResource(Res.string.stream_quality_badge_cd, quality.label)
    Text(
        text = quality.label,
        color = color,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = if (compact) 8.sp else 10.sp, lineHeight = if (compact) 9.sp else 12.sp),
        maxLines = 1,
        modifier = modifier
            .semantics { contentDescription = description }
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(NuvioTokens.Radius.xs))
            .padding(horizontal = if (compact) 2.dp else NuvioTokens.Space.s4, vertical = 0.dp),
    )
}

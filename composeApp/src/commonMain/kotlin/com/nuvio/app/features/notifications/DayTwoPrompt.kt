package com.nuvio.app.features.notifications

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.nuvioBottomNavigationBarInsets
import kotlinx.coroutines.flow.StateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.alert_prompt_change_in_settings
import nuvio.composeapp.generated.resources.alert_prompt_decline
import nuvio.composeapp.generated.resources.day_two_prompt_accept
import nuvio.composeapp.generated.resources.day_two_prompt_body
import nuvio.composeapp.generated.resources.day_two_prompt_title
import org.jetbrains.compose.resources.stringResource

/** The card's reads and writes; [Default] binds [DayTwoNudge]. */
internal class DayTwoPromptController(
    val visible: StateFlow<Boolean>,
    val accept: () -> Unit,
    val decline: () -> Unit,
) {
    companion object {
        val Default = DayTwoPromptController(
            visible = DayTwoNudge.promptVisible,
            accept = DayTwoNudge::accept,
            decline = DayTwoNudge::decline,
        )
    }
}

/**
 * "Want a heads-up tomorrow?" (DR-57 b): shown once, the first time a new phone install leaves Live TV after
 * watching. "Yes" asks the OS for permission right then; "Not now" is final. It never leaves by itself: the
 * viewer answers it. Same look as the end-of-episode alert prompt.
 */
@Composable
internal fun DayTwoPrompt(
    modifier: Modifier = Modifier,
    controller: DayTwoPromptController = DayTwoPromptController.Default,
) {
    val visible by controller.visible.collectAsStateWithLifecycle()
    val navBarBottom = nuvioBottomNavigationBarInsets().asPaddingValues().calculateBottomPadding()

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = navBarBottom + 72.dp)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val shape = RoundedCornerShape(16.dp)
            Column(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Color(0xFF191919).copy(alpha = 0.96f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.day_two_prompt_title),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(Res.string.day_two_prompt_body),
                    color = Color.White.copy(alpha = 0.78f),
                    style = MaterialTheme.typography.bodySmall,
                )
                NuvioPrimaryButton(
                    text = stringResource(Res.string.day_two_prompt_accept),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = controller.accept,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(Res.string.alert_prompt_decline),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = controller.decline)
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        color = Color.White.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Text(
                    text = stringResource(Res.string.alert_prompt_change_in_settings),
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

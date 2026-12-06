package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** After this long on "Waiting for ChatGPT…" the hint to reopen sign-in shows (PATTERN §4.5). */
private const val CONNECTING_SLOW_AFTER_MS = 30_000L

/**
 * K3 "not connected / connect / plan notice": every [ConnectionUi] other than SignedIn. The first-run card states
 * what Ask uses (§4.6, owner decision 2026-12-06: connecting is the consent, asked once here).
 */
@Composable
internal fun AskConnect(chat: AssistantChatController, connection: ConnectionUi, onNotNow: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(MaterialTheme.nuvio.spacing.sheetPadding),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.sectionGap),
    ) {
        when (connection) {
            ConnectionUi.Checking -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
            ConnectionUi.SignedOut -> FirstRun(onConnect = chat::connect, onNotNow = onNotNow)
            is ConnectionUi.Connecting -> Connecting(connection.sinceMs, onCancel = chat::cancelConnect)
            is ConnectionUi.ConnectFailed -> {
                val (title, body) = PhoneAskCopy.connectFailure(connection.reason)
                ConnectCard(title, body) {
                    if (connection.reason == ConnectFailure.NOT_ELIGIBLE) {
                        // E1: no plan with this. Retrying cannot help; the way on is the plans page.
                        // SEE_PLANS takes no turn: the controller only opens ChatGPT's plans page for it.
                        NuvioPrimaryButton(
                            text = AssistantCopy.action(FailureAction.SEE_PLANS),
                            onClick = { chat.failureAction(turnId = "", action = FailureAction.SEE_PLANS) },
                        )
                    } else {
                        NuvioPrimaryButton(text = AssistantCopy.RETRY, onClick = chat::connect)
                    }
                    SecondaryButton(AssistantCopy.NOT_NOW, onClick = onNotNow)
                }
            }
            is ConnectionUi.PlanNotice -> ConnectCard(AssistantCopy.PLAN_NOTICE_TITLE, AssistantCopy.PLAN_NOTICE_BODY) {
                connection.email?.let { QuietLine("${AssistantCopy.SIGNED_IN_AS} $it") }
                NuvioPrimaryButton(text = AssistantCopy.GOT_IT, onClick = chat::dismissPlanNotice)
                NuvioActionLabel(text = AssistantCopy.MANAGE_USAGE, onClick = chat::openManageUsage)
            }
            ConnectionUi.Expired -> ConnectCard(AssistantCopy.EXPIRED_TITLE, PhoneAskCopy.EXPIRED_BODY) {
                NuvioPrimaryButton(text = AssistantCopy.CONTINUE_WITH_CHATGPT, onClick = chat::connect)
            }
            is ConnectionUi.SignedIn -> Unit // the chat draws instead
        }
    }
}

@Composable
private fun FirstRun(onConnect: () -> Unit, onNotNow: () -> Unit) {
    val c = MaterialTheme.nuvio.colors
    ConnectCard(AssistantCopy.CONNECT_TITLE, AssistantCopy.CONNECT_BODY) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6)) {
            PhoneAskCopy.CONNECT_POINTS.forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium, color = c.textPrimary) }
        }
        Text(PhoneAskCopy.DATA_NOTICE, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        NuvioPrimaryButton(text = AssistantCopy.CONTINUE_WITH_CHATGPT, onClick = onConnect)
        SecondaryButton(AssistantCopy.NOT_NOW, onClick = onNotNow)
    }
}

@OptIn(ExperimentalTime::class)
@Composable
private fun Connecting(sinceMs: Long, onCancel: () -> Unit) {
    // One wait to the 30 s mark, never a tick.
    var slow by remember(sinceMs) { mutableStateOf(false) }
    LaunchedEffect(sinceMs) {
        val left = sinceMs + CONNECTING_SLOW_AFTER_MS - Clock.System.now().toEpochMilliseconds()
        if (left > 0) delay(left)
        slow = true
    }
    ConnectCard(PhoneAskCopy.CONNECTING_TITLE, AssistantCopy.CONNECTING_BODY) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
        if (slow) QuietLine(PhoneAskCopy.CONNECTING_SLOW)
        SecondaryButton(AssistantCopy.CANCEL, onClick = onCancel)
    }
}

@Composable
private fun ConnectCard(title: String, body: String, content: @Composable () -> Unit) {
    val c = MaterialTheme.nuvio.colors
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.controlGap)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = c.textPrimary)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
            content()
        }
    }
}

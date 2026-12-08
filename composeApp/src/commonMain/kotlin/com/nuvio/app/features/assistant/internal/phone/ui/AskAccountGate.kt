package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/**
 * F17, owner decision A (ASK_SHEET_POLISH_DESIGN.md §4.4): the page the sheet opens on when this device has no Tuvora
 * session, before the ChatGPT connect page and before any request. No composer and no plan line: there is nothing to
 * send. [chatGptConnected] adds the read-only "ChatGPT · Connected" line. Thin: the decision is `AskAccountGatePolicy`.
 */
@Composable
internal fun AskAccountGate(chatGptConnected: Boolean, onSignIn: () -> Unit, onNotNow: () -> Unit) {
    val c = MaterialTheme.nuvio.colors
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(MaterialTheme.nuvio.spacing.sheetPadding),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.sectionGap),
    ) {
        NuvioSurfaceCard {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.controlGap)) {
                Text(AssistantCopy.NEEDS_ACCOUNT_TITLE, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = c.textPrimary)
                Text(AssistantCopy.NEEDS_ACCOUNT_BODY, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary)
                if (chatGptConnected) QuietLine(PhoneAskCopy.GATE_CHATGPT_CONNECTED)
                QuietLine(PhoneAskCopy.GATE_NOTE)
                NuvioPrimaryButton(text = AssistantCopy.SIGN_IN_TO_TUVORA, onClick = onSignIn)
                SecondaryButton(AssistantCopy.NOT_NOW, onClick = onNotNow)
            }
        }
    }
}

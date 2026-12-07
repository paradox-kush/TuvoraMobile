package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.RelayFailure
import com.nuvio.app.features.assistant.internal.phone.CodeError
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.phone.TvSignerController
import com.nuvio.app.features.assistant.internal.phone.TvSignerState
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * "Connect a TV" on the phone (PAIRING_CONTRACT §1, §4, §5): the open pairings or a typed code, "Connect ChatGPT to
 * ‹TV›?" with the code large, the separate sign-in, then "Sent to your TV". Every step comes from [TvSignerController].
 */
@OptIn(ExperimentalTime::class)
@Composable
internal fun ConnectTvScreens(signer: TvSignerController, onDone: () -> Unit) {
    val state by signer.state.collectAsStateWithLifecycle()
    val tokens = MaterialTheme.nuvio
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(tokens.spacing.sheetPadding),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sectionGap),
    ) {
        when (val s = state) {
            is TvSignerState.Loading -> LoadingWithBackstop(s.status, onRetry = signer::retry)
            is TvSignerState.Choose -> Choose(s, signer)
            is TvSignerState.ListFailed -> {
                val notSignedIn = s.reason == RelayFailure.NOT_SIGNED_IN
                Card(
                    title = if (notSignedIn) PhoneAskCopy.PAIRING_NOT_SIGNED_IN_TITLE else PhoneAskCopy.PAIRING_LIST_FAILED_TITLE,
                    body = if (notSignedIn) PhoneAskCopy.PAIRING_NOT_SIGNED_IN_BODY else PhoneAskCopy.PAIRING_LIST_FAILED_BODY,
                ) {
                    NuvioPrimaryButton(text = AssistantCopy.RETRY, onClick = signer::retry)
                }
            }
            is TvSignerState.Confirm -> ConfirmStep(s.pairing) {
                NuvioPrimaryButton(text = AssistantCopy.CONTINUE_WITH_CHATGPT, onClick = signer::continueWithChatGpt)
                SecondaryButton(AssistantCopy.CANCEL, onClick = signer::cancel)
            }
            is TvSignerState.Authorizing -> ConfirmStep(s.pairing) {
                Busy(PhoneAskCopy.CONNECTING_TITLE)
                SecondaryButton(AssistantCopy.CANCEL, onClick = signer::cancel)
            }
            is TvSignerState.Sending -> ConfirmStep(s.pairing) { Busy(PhoneAskCopy.PAIRING_SENDING) }
            is TvSignerState.Sent -> Card(title = AssistantCopy.PAIRING_SENT, body = s.tvLabel) {
                NuvioPrimaryButton(text = PhoneAskCopy.PAIRING_DONE, onClick = onDone)
            }
            TvSignerState.KeyMismatch -> Card(title = AssistantCopy.PAIRING_KEY_MISMATCH, body = null) {
                SecondaryButton(PhoneAskCopy.PAIRING_BACK_TO_LIST, onClick = signer::cancel)
            }
            TvSignerState.Expired -> Card(title = AssistantCopy.PAIRING_EXPIRED, body = null) {
                SecondaryButton(PhoneAskCopy.PAIRING_BACK_TO_LIST, onClick = signer::cancel)
            }
            is TvSignerState.Failed -> {
                val (title, body) = PhoneAskCopy.signerFailure(s.reason)
                Card(title = title, body = body) {
                    NuvioPrimaryButton(text = AssistantCopy.RETRY, onClick = signer::retry)
                    SecondaryButton(AssistantCopy.CANCEL, onClick = signer::cancel)
                }
            }
        }
    }
}

/** Bounded-load rule 3: the screen ends the wait at the status's own deadline even if the call never returns. */
@OptIn(ExperimentalTime::class)
@Composable
private fun LoadingWithBackstop(status: LoadStatus.Loading, onRetry: () -> Unit) {
    var now by remember(status) { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(status) {
        val left = status.deadlineAtMs - Clock.System.now().toEpochMilliseconds()
        if (left > 0) delay(left)
        now = Clock.System.now().toEpochMilliseconds()
    }
    if (BoundedLoad.effectiveAt(status, now) is LoadStatus.Failed) {
        Card(title = PhoneAskCopy.PAIRING_LIST_FAILED_TITLE, body = PhoneAskCopy.PAIRING_LIST_FAILED_BODY) {
            NuvioPrimaryButton(text = AssistantCopy.RETRY, onClick = onRetry)
        }
    } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { NuvioLoadingIndicator() }
    }
}

@Composable
private fun Choose(s: TvSignerState.Choose, signer: TvSignerController) {
    val tokens = MaterialTheme.nuvio
    Text(PhoneAskCopy.PAIRING_LIST_TITLE, style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
    if (s.pairings.isEmpty()) {
        QuietLine(PhoneAskCopy.PAIRING_LIST_EMPTY)
    } else {
        NuvioSurfaceCard {
            Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap)) {
                s.pairings.forEach { p ->
                    Column(Modifier.fillMaxWidth().clickable { signer.pick(p.id) }.padding(vertical = NuvioTokens.Space.s6)) {
                        Text(p.tvLabel, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary)
                        Text(PhoneAskCopy.pairingRowCode(p.code), style = MaterialTheme.typography.labelMedium, color = tokens.colors.textSecondary)
                    }
                }
            }
        }
    }
    Text(PhoneAskCopy.PAIRING_TYPE_CODE, style = MaterialTheme.typography.titleSmall, color = tokens.colors.textPrimary)
    NuvioInputField(
        value = s.typedCode,
        onValueChange = signer::typeCode,
        placeholder = PhoneAskCopy.PAIRING_CODE_PLACEHOLDER,
        modifier = Modifier.fillMaxWidth(),
    )
    s.codeError?.let {
        Text(
            when (it) {
                CodeError.NOT_A_CODE -> PhoneAskCopy.PAIRING_NOT_A_CODE
                CodeError.NO_SUCH_TV -> PhoneAskCopy.PAIRING_NO_SUCH_TV
            },
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.danger,
        )
    }
    NuvioPrimaryButton(text = PhoneAskCopy.PAIRING_USE_CODE, enabled = s.typedCode.isNotBlank(), onClick = signer::submitCode)
}

/** "Connect ChatGPT to ‹TV›?", the code large, "Check it matches your TV", what it means, then [actions]. */
@Composable
private fun ConfirmStep(pairing: OpenPairing, actions: @Composable () -> Unit) {
    val tokens = MaterialTheme.nuvio
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
            Text(AssistantCopy.pairingConfirmTitle(pairing.tvLabel), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
            Text(
                pairing.code,
                style = MaterialTheme.typography.displayMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(AssistantCopy.PAIRING_CHECK_CODE, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            QuietLine(PhoneAskCopy.PAIRING_OWN_CONNECTION)
            QuietLine(PhoneAskCopy.PAIRING_PRIVACY)
            actions()
        }
    }
}

@Composable
private fun Busy(line: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        NuvioLoadingIndicator()
        QuietLine(line)
    }
}

@Composable
private fun Card(title: String, body: String?, actions: @Composable () -> Unit) {
    val tokens = MaterialTheme.nuvio
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
            body?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary) }
            actions()
        }
    }
}

package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.api.AnswerPhase
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.StopReason
import com.nuvio.app.features.assistant.api.Turn
import com.nuvio.app.features.assistant.internal.AssistantGreetingPolicy
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.phone.NewReplyLinePolicy
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlinx.coroutines.launch

/**
 * The chat (K3 anatomy, PATTERN §4.1 items 2–5), top to bottom: the thread (`weight(1f)`), the "New reply below" line
 * as its OWN row, the newest reply's chips, the composer, the plan line. Nothing here overlays the thread: Desktop's
 * floating line covered the card buttons (live check 12-06b; Desktop's fix `ThreadWithNewReplyLine`).
 */
@Composable
internal fun AskChat(chat: AssistantChatController, state: AssistantPanelState) {
    val tokens = MaterialTheme.nuvio
    val thread = state.thread
    val turns = thread?.turns.orEmpty()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var lineVisible by remember { mutableStateOf(false) }
    val atBottom by remember { derivedStateOf { !list.canScrollForward } }
    // The end marker is the last item: scrolling to it shows the newest card whole, never its foot under the composer.
    val endIndex = turns.size + (if (thread?.earlierTurnsRemoved == true) 1 else 0) + (if (state.dataNoticeBanner) 1 else 0)
    val last = turns.lastOrNull()
    val signature = listOf(
        turns.size, last?.reply?.let { it::class }, (last?.reply as? Reply.Answer)?.blocks?.size,
        (last?.reply as? Reply.Preview)?.status, last?.chips?.size, state.steps.size, state.statusLine,
    )
    LaunchedEffect(signature) {
        if (last == null) return@LaunchedEffect
        val working = last.reply.isRunning
        when (NewReplyLinePolicy.onNewContent(atBottom, working, newMessage = last.reply is Reply.Working && last.message != null)) {
            NewReplyLinePolicy.OnNewContent.Follow -> { list.animateScrollToItem(endIndex); lineVisible = false }
            NewReplyLinePolicy.OnNewContent.ShowLine -> lineVisible = true
        }
    }
    LaunchedEffect(atBottom) { lineVisible = NewReplyLinePolicy.visibleAfterScroll(lineVisible, atBottom) }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (turns.isEmpty()) {
                EmptyChat(state, onChip = chat::chip, onDismissBanner = chat::dismissDataNotice)
            } else {
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
                    contentPadding = PaddingValues(horizontal = tokens.spacing.sheetPadding, vertical = tokens.spacing.controlGap),
                ) {
                    if (state.dataNoticeBanner) {
                        item(key = "data-notice") { DataNoticeBanner(onDismiss = chat::dismissDataNotice) }
                    }
                    if (thread?.earlierTurnsRemoved == true) {
                        item(key = "trimmed") { QuietLine(AssistantCopy.TRIMMED) }
                    }
                    items(turns, key = { it.id }) { turn ->
                        AskTurn(turn, newest = turn.id == last?.id, state = state, chat = chat)
                    }
                    item(key = "end") { Spacer(Modifier.size(NuvioTokens.Space.s1)) }
                }
            }
        }
        if (lineVisible) {
            // Its own row: the thread ends where this line starts (upstream's chip, C5; never selected).
            Box(Modifier.fillMaxWidth().padding(top = NuvioTokens.Space.s6), contentAlignment = Alignment.Center) {
                Chip(
                    label = AssistantCopy.NEW_REPLY_BELOW,
                    selected = false,
                    onClick = {
                        lineVisible = false
                        scope.launch { list.animateScrollToItem(endIndex) }
                    },
                )
            }
        }
        val chips = last?.chips.orEmpty().takeIf { last?.reply?.isRunning != true }.orEmpty()
        if (chips.isNotEmpty()) ChipRow(chips, onChip = chat::chip, modifier = Modifier.padding(horizontal = tokens.spacing.sheetPadding))
        state.toast?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = tokens.colors.textSecondary,
                modifier = Modifier.fillMaxWidth().padding(top = NuvioTokens.Space.s6),
                textAlign = TextAlign.Center,
            )
        }
        Composer(
            draft = thread?.draft.orEmpty(),
            working = thread?.workingTurn != null,
            onDraft = chat::draftChanged,
            onSend = { chat.send() },
            onStop = chat::stop,
        )
        PlanLine(limitReached = state.limitReached, onManageUsage = chat::openManageUsage)
    }
}

/** Empty chat (K3 "empty"): the device's greeting, the reassurance line and up to four starter chips — no request. */
@Composable
private fun EmptyChat(state: AssistantPanelState, onChip: (String) -> Unit, onDismissBanner: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(
        Modifier.fillMaxSize().padding(horizontal = tokens.spacing.sheetPadding, vertical = tokens.spacing.sectionGap),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
    ) {
        if (state.dataNoticeBanner) DataNoticeBanner(onDismiss = onDismissBanner)
        Text(state.greeting, style = MaterialTheme.typography.titleLarge, color = tokens.colors.textPrimary)
        Text(AssistantGreetingPolicy.SUBLINE, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
        ChipRow(AssistantGreetingPolicy.chips, onChip = onChip)
    }
}

/** The one-time notice for a connection made before the connect notice named data use (PATTERN §4.6). */
@Composable
private fun DataNoticeBanner(onDismiss: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    NuvioSurfaceCard {
        Text(PhoneAskCopy.DATA_NOTICE_BANNER_TITLE, style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
        Spacer(Modifier.size(tokens.spacing.controlGap))
        Text(PhoneAskCopy.DATA_NOTICE, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
        Spacer(Modifier.size(tokens.spacing.controlGap))
        SecondaryButton(AssistantCopy.GOT_IT, onClick = onDismiss)
    }
}

/** One message and its reply. Neither takes focus; only the buttons and chips on a card are interactive. */
@Composable
private fun AskTurn(turn: Turn, newest: Boolean, state: AssistantPanelState, chat: AssistantChatController) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.controlGap)) {
        turn.message?.let { UserMessage(it) }
        when (val reply = turn.reply) {
            is Reply.Working -> WorkingLine(state.statusLine, state.steps)
            is Reply.Answer -> {
                AskAnswer(turn.id, reply, state, chat)
                when (val phase = reply.phase) {
                    is AnswerPhase.Streaming -> WorkingLine(state.statusLine, state.steps)
                    is AnswerPhase.Cut -> {
                        QuietLine(AssistantCopy.CUT)
                        SecondaryButton(AssistantCopy.RETRY, onClick = { chat.tryAgain(turn.id) })
                    }
                    AnswerPhase.Complete -> Unit
                }
            }
            is Reply.Question -> QuestionCard(reply, onPick = chat::send)
            is Reply.Preview -> PreviewCardView(turn, reply, state, chat)
            Reply.NothingToDo -> PlainReply(AssistantCopy.NOTHING_TO_DO)
            is Reply.NoMatches -> {
                PlainReply(AssistantCopy.NO_MATCHES_TITLE)
                QuietLine(AssistantCopy.noMatchesBody(reply.criteria))
            }
            is Reply.Failed -> FailureCard(
                model = com.nuvio.app.features.assistant.internal.phone.AskCardPolicy.failure(reply.failure),
                // Only the newest failure's buttons act; an older one is history.
                enabled = newest,
                onAction = { chat.failureAction(turn.id, it) },
            )
            is Reply.Stopped -> {
                QuietLine(if (reply.reason == StopReason.LEFT_APP) AssistantCopy.STOPPED_LEFT else AssistantCopy.STOPPED)
                if (newest && turn.message != null) SecondaryButton(AssistantCopy.ASK_AGAIN, onClick = { chat.askAgain(turn.id) })
            }
        }
    }
}

/** The viewer's message: a right-aligned, read-only block on the surface card (K3; not a hand-built bubble). */
@Composable
private fun UserMessage(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        NuvioSurfaceCard(Modifier.fillMaxWidth(USER_MESSAGE_WIDTH)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.nuvio.colors.textPrimary)
        }
    }
}

private const val USER_MESSAGE_WIDTH = 0.85f

/** K3 status line: the spinner (F1/F2 per the catalog's phone mapping, `NuvioLoadingIndicator`) and one line. */
@Composable
internal fun WorkingLine(line: String?, steps: List<String>) {
    val tokens = MaterialTheme.nuvio
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
        steps.forEach { Text("✓  $it", style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
            NuvioLoadingIndicator(size = NuvioTokens.Space.s20)
            Text(line ?: "", style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
        }
    }
}

@Composable
internal fun PlainReply(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.nuvio.colors.textPrimary)
}

@Composable
internal fun QuietLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.nuvio.colors.textMuted)
}

/** Refine chips, question answers and starter chips: upstream's chip (C5), never shown as selected. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipRow(chips: List<String>, onChip: (String) -> Unit, modifier: Modifier = Modifier, picked: String? = null, enabled: Boolean = true) {
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(top = NuvioTokens.Space.s6),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        chips.forEach { label -> Chip(label = label, selected = label == picked, onClick = { onChip(label) }, enabled = enabled) }
    }
}

/** K3 "question back": the text and its choices as chips; once answered, the pick shows and the rest go quiet. */
@Composable
private fun QuestionCard(reply: Reply.Question, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.controlGap)) {
        PlainReply(reply.text)
        if (!reply.quiet || reply.picked != null) {
            ChipRow(reply.choices, onChip = onPick, picked = reply.picked, enabled = !reply.quiet)
        }
    }
}

/**
 * The composer (C1 + B4): `NuvioInputField` with "Ask Tuvora…", Send when there is text, Stop while a turn works.
 * No mic: system dictation needs a platform port that is not built (hidden, as PATTERN §4.1 says when unavailable).
 */
@Composable
private fun Composer(draft: String, working: Boolean, onDraft: (String) -> Unit, onSend: () -> Unit, onStop: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.sheetPadding).padding(top = tokens.spacing.controlGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioInputField(
            value = draft,
            onValueChange = onDraft,
            placeholder = AssistantCopy.COMPOSER_PLACEHOLDER,
            modifier = Modifier.weight(1f),
            trailingContent = when {
                working -> {
                    { NuvioIconActionButton(icon = Icons.Filled.Stop, contentDescription = AssistantCopy.STOP, onClick = onStop) }
                }
                draft.isNotBlank() -> {
                    { NuvioIconActionButton(icon = Icons.AutoMirrored.Filled.Send, contentDescription = AssistantCopy.SEND, onClick = onSend) }
                }
                else -> null
            },
        )
    }
}

/** "Using ChatGPT plan · Manage usage" under the composer; the link is the one text link (B3). After E2: "Limit reached". */
@Composable
private fun PlanLine(limitReached: Boolean, onManageUsage: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.sheetPadding, vertical = tokens.spacing.controlGap),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${if (limitReached) AssistantCopy.LIMIT_LINE else AssistantCopy.PLAN_LINE} · ",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.colors.textMuted,
        )
        NuvioActionLabel(text = AssistantCopy.MANAGE_USAGE, onClick = onManageUsage)
    }
}

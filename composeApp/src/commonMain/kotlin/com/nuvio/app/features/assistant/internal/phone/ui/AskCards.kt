package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.TableCell
import com.nuvio.app.features.assistant.api.ToolValue
import com.nuvio.app.features.assistant.api.Turn
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.chat.PickTargets
import com.nuvio.app.features.assistant.internal.history.ToolValues
import com.nuvio.app.features.assistant.internal.phone.AskCardPolicy
import com.nuvio.app.features.assistant.internal.phone.FailureModel
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.phone.UndoUi
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlinx.coroutines.delay
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

// ------------------------------------------------------------------ buttons (catalog phone mapping)

/** B2 on phone: upstream's dialog secondary style (the catalog's phone canonical outside dialogs). */
@Composable
internal fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false) {
    DialogButton(text = text, onClick = onClick, modifier = modifier.fillMaxWidth(), style = DialogButtonStyle.Secondary, enabled = enabled, loading = loading)
}

/** B5 on phone: upstream's destructive dialog style (DR-48: a plain destructive confirm, no typed word). */
@Composable
private fun DestructiveButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false) {
    DialogButton(text = text, onClick = onClick, modifier = modifier, style = DialogButtonStyle.Destructive, enabled = enabled, loading = loading)
}

// ------------------------------------------------------------------ answers (PATTERN §3.3)

/** A generated answer: leading text, the card of blocks, trailing text. Every fact is the tool's, never the model's. */
@Composable
internal fun AskAnswer(turnId: String, reply: Reply.Answer, state: AssistantPanelState, chat: AssistantChatController) {
    val firstCard = reply.blocks.indexOfFirst { it !is AnswerBlock.Text && it !is AnswerBlock.Chips }
    val texts = reply.blocks.filterIsInstance<AnswerBlock.Text>()
    val leading = if (firstCard < 0) texts else reply.blocks.take(firstCard).filterIsInstance<AnswerBlock.Text>()
    val trailing = texts - leading.toSet()
    val cardBlocks = reply.blocks.filterNot { it is AnswerBlock.Text || it is AnswerBlock.Chips }
    val chips = reply.blocks.filterIsInstance<AnswerBlock.Chips>().flatMap { it.requests }
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.controlGap)) {
        if (reply.criteria.isNotEmpty()) {
            Text(reply.criteria.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.nuvio.colors.textSecondary, maxLines = 2)
        }
        leading.forEach { PlainReply(it.body) }
        if (cardBlocks.isNotEmpty()) {
            NuvioSurfaceCard {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.nuvio.spacing.listGap)) {
                    cardBlocks.forEach { AnswerBlockView(turnId, it, state, chat) }
                }
            }
        }
        trailing.forEach { PlainReply(it.body) }
        if (chips.isNotEmpty()) ChipRow(chips, onChip = chat::chip)
    }
}

/** Opens a pick's details page; provided by the Ask surface, which closes itself and hands off to the shell. */
internal val LocalAskOpenPick = staticCompositionLocalOf<(String) -> Unit> { {} }

@Composable
private fun AnswerBlockView(turnId: String, block: AnswerBlock, state: AssistantPanelState, chat: AssistantChatController) {
    val c = MaterialTheme.nuvio.colors
    when (block) {
        is AnswerBlock.Text -> PlainReply(block.body)
        is AnswerBlock.Posters -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
            block.name?.let { SectionTitle(it) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                val openPick = LocalAskOpenPick.current
                block.ids.forEach { id ->
                    val art = state.titles[id]
                    // Opens the title's details page; a pick with no known page stays a plain picture.
                    val opens = PickTargets.of(id, art) != null
                    PosterTile(
                        art?.name.orEmpty(),
                        art?.posterUrl,
                        Modifier.width(POSTER_WIDTH).then(
                            if (opens) {
                                Modifier.clip(MaterialTheme.nuvio.shapes.compactCard)
                                    .clickable(onClickLabel = AssistantCopy.openTitle(art?.name.orEmpty())) { openPick(id) }
                            } else {
                                Modifier
                            },
                        ),
                    )
                }
            }
        }
        is AnswerBlock.Stats -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
            block.items.forEach { stat ->
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                    Text(ToolValues.display(stat.fact.value), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = c.textPrimary)
                    Column(Modifier.weight(1f)) {
                        Text(factLabel(stat.fact.ref), style = MaterialTheme.typography.labelMedium, color = c.textSecondary)
                        stat.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = c.textMuted) }
                    }
                }
            }
        }
        is AnswerBlock.ListFromTool -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
            block.title?.let { SectionTitle(it) }
            block.rows.forEach { row ->
                val fields = (row as? ToolValue.Obj)?.fields.orEmpty()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        fields[block.show]?.let(ToolValues::display).orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    block.detail?.let { d -> fields[d]?.let { Text(ToolValues.display(it), style = MaterialTheme.typography.labelMedium, color = c.textMuted) } }
                }
            }
            if (block.moreCount > 0) Text("and ${block.moreCount} more", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
        }
        is AnswerBlock.ListOfWords -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
            block.title?.let { SectionTitle(it) }
            block.items.forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium, color = c.textPrimary) }
            ModelWordsMarker()
        }
        is AnswerBlock.Table -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
            Row(Modifier.fillMaxWidth()) {
                block.columns.forEach {
                    Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = c.textSecondary, modifier = Modifier.weight(1f))
                }
            }
            block.rows.forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { cell ->
                        val text = when (cell) {
                            is TableCell.Fact -> ToolValues.display(cell.fact.value)
                            is TableCell.Words -> cell.text
                        }
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = c.textPrimary, modifier = Modifier.weight(1f), maxLines = 2)
                    }
                }
            }
            if (block.hasModelWords) ModelWordsMarker()
        }
        is AnswerBlock.Guide -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s6)) {
            block.slots.mapNotNull { state.programmes[it] }.forEach { slot ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s10)) {
                    Text("${slot.start}–${slot.end}", style = MaterialTheme.typography.labelMedium, color = c.textMuted)
                    Column(Modifier.weight(1f)) {
                        Text(slot.title, style = MaterialTheme.typography.bodyMedium, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(slot.channel, style = MaterialTheme.typography.labelSmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (slot.now) Text(AssistantCopy.NOW, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = c.accent)
                }
            }
        }
        is AnswerBlock.Progress -> {
            val p = state.progressOf[block.titleId]
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12)) {
                PosterTile(p?.name.orEmpty(), p?.posterUrl, Modifier.width(PROGRESS_POSTER_WIDTH))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
                    Text(p?.name ?: block.titleId, style = MaterialTheme.typography.titleSmall, color = c.textPrimary)
                    if (p != null) {
                        Text(AssistantCopy.progressLine(p), style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                        p.episodesLeft?.let { Text(AssistantCopy.episodesLeft(it), style = MaterialTheme.typography.labelSmall, color = c.textMuted) }
                    }
                }
            }
        }
        AnswerBlock.Sources -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
            state.sources[turnId].orEmpty().forEach { s -> NuvioActionLabel(text = s.title, onClick = { chat.openSource(s.url) }) }
        }
        is AnswerBlock.Chips -> Unit // drawn under the reply (D43)
        is AnswerBlock.SaveAsCollection -> SecondaryButton(
            AssistantCopy.SAVE_AS_COLLECTION,
            onClick = { chat.send(block.name?.let { "Save these as a collection called $it" } ?: "Save these as a collection") },
        )
    }
}

private val POSTER_WIDTH = NuvioTokens.Space.s96
private val PROGRESS_POSTER_WIDTH = NuvioTokens.Space.s56

/** `r2.episodes_left` → "Episodes left": the label is the device's, from the fact's own key. */
internal fun factLabel(ref: String): String {
    val key = ref.split('.').lastOrNull { it.toIntOrNull() == null && !(it.length <= 3 && it.startsWith("r") && it.drop(1).toIntOrNull() != null) } ?: ref
    return key.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.nuvio.colors.textPrimary)
}

@Composable
private fun ModelWordsMarker() {
    Text(PhoneAskCopy.IN_MODEL_WORDS, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.nuvio.colors.textMuted)
}

/** A cover (a pick makes it clickable from outside): the real image when it resolves, else the title on the card surface (never a fake cover). */
@Composable
private fun PosterTile(title: String, imageUrl: String?, modifier: Modifier = Modifier) {
    val tokens = MaterialTheme.nuvio
    Column(modifier, verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s4)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(tokens.shapes.compactCard).background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            if (imageUrl != null) {
                AsyncImage(model = imageUrl, contentDescription = title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Text(title, style = MaterialTheme.typography.labelSmall, color = tokens.colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ------------------------------------------------------------------ preview card (§3.0.1, D44, DR-48, DR-50)

/**
 * K3 preview card: the surface card (D1), title, summary, the real rendering where there is one, the footnote, then
 * the buttons. Every state comes from [AskCardPolicy]; this only draws it.
 */
@OptIn(ExperimentalTime::class)
@Composable
internal fun PreviewCardView(turn: Turn, reply: Reply.Preview, state: AssistantPanelState, chat: AssistantChatController) {
    val tokens = MaterialTheme.nuvio
    val extras = state.previews[turn.id]
    // One wait to the moment Undo lapses (DR-50), then the card is drawn again; never a repeating tick.
    var now by remember(reply) { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    val changeAt = AskCardPolicy.nextChangeAtMs(reply, now)
    LaunchedEffect(changeAt) {
        if (changeAt != null) {
            delay((changeAt - now).coerceAtLeast(0L))
            now = Clock.System.now().toEpochMilliseconds()
        }
    }
    val busy = state.thread?.workingTurn != null || (state.thread?.applyingTurn?.let { it.id != turn.id } ?: false)
    val model = AskCardPolicy.preview(reply, undoOffered = extras?.undoOffered == true, nowMs = now, busy = busy)

    model.staleNotice?.let { (title, body) ->
        PlainReply(title)
        QuietLine(body)
    }
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
            model.badge?.let { Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = tokens.colors.accent) }
            Text(reply.card.caption, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = tokens.colors.textPrimary)
            if (reply.card.summary.isNotEmpty()) {
                Text(reply.card.summary, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
            }
            // The real rendering: the collection's tabs as cover tiles (S1), read-only.
            extras?.collections?.firstOrNull()?.let { collection ->
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                    collection.tabs.forEach { tab ->
                        PosterTile(tab.title, tab.coverImageUrl?.takeUnless { tab.coverRendersOnApply }, Modifier.width(POSTER_WIDTH))
                    }
                }
            }
            extras?.details?.forEach { QuietLine(it) }
            model.statusLine?.let { QuietLine(it) }

            model.primary?.let { primary ->
                if (model.cancelFirst) {
                    // DR-48: Cancel first, then the destructive button (B5). No typed word.
                    Row(horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
                        DialogButton(
                            text = PhoneAskCopy.CANCEL,
                            onClick = { chat.keep(turn.id) },
                            modifier = Modifier.weight(1f),
                            style = DialogButtonStyle.Secondary,
                            enabled = primary.enabled,
                        )
                        DestructiveButton(primary.label, onClick = { chat.apply(turn.id) }, modifier = Modifier.weight(1f), enabled = primary.enabled)
                    }
                } else if (primary.destructive) {
                    DestructiveButton(primary.label, onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = false, loading = primary.busy)
                } else {
                    NuvioPrimaryButton(text = primary.label, enabled = primary.enabled, onClick = { chat.apply(turn.id) })
                }
            }
            model.footnote?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = tokens.colors.textMuted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
            model.done?.let { done ->
                Text("✓  ${done.text}", style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textPrimary)
                when (val undo = done.undo) {
                    is UndoUi.Offered -> SecondaryButton(AssistantCopy.UNDO, onClick = { chat.undo(turn.id) }, enabled = !busy)
                    UndoUi.Undoing -> SecondaryButton(AssistantCopy.UNDO, onClick = {}, enabled = false, loading = true)
                    is UndoUi.Lapsed -> {
                        QuietLine(undo.line + ".")
                        QuietLine(undo.route)
                    }
                    is UndoUi.None -> QuietLine(undo.line)
                    UndoUi.Undone -> Unit
                }
            }
        }
    }
    model.failure?.let { failure ->
        Spacer(Modifier.height(tokens.spacing.controlGap))
        FailureCard(
            model = failure,
            enabled = true,
            onAction = { action ->
                // A failed apply is retried by asking again for a fresh preview (the reducer applies only a live card).
                if (action == FailureAction.RETRY) chat.askAgain(turn.id) else chat.failureAction(turn.id, action)
            },
            retryEnabled = turn.message != null && !busy,
        )
    }
}

// ------------------------------------------------------------------ can't-answer (F5 / F6, DR-46, DR-49)

/** K3 "cannot answer": title, what happened and that nothing was changed, then one way on (Retry first where it helps). */
@Composable
internal fun FailureCard(model: FailureModel, enabled: Boolean, onAction: (FailureAction) -> Unit, retryEnabled: Boolean = true) {
    val tokens = MaterialTheme.nuvio
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap)) {
            Text(model.title, style = MaterialTheme.typography.titleMedium, color = tokens.colors.textPrimary)
            Text(model.body, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
            if (enabled) {
                model.actions.forEach { button ->
                    val on = button.action != FailureAction.RETRY || retryEnabled
                    if (button.primary) {
                        NuvioPrimaryButton(text = button.label, enabled = on, onClick = { onAction(button.action) })
                    } else {
                        SecondaryButton(button.label, onClick = { onAction(button.action) }, enabled = on)
                    }
                }
            }
        }
    }
}

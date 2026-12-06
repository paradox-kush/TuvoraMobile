package com.nuvio.app.features.assistant.internal.phone

import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.PreviewNotice
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.RetryRule
import com.nuvio.app.features.assistant.internal.PreviewCardPolicy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/** What a preview card shows (K3 "Preview card" states), decided without Compose so every state is tested. */
data class PreviewCardModel(
    /** The status word over the card ("Replaced", "Applied"…), null while it can be applied. */
    val badge: String?,
    /** A1: "Something changed while we were looking" + its body, on top of a fresh card. */
    val staleNotice: Pair<String, String>?,
    /** One line under the summary for a settled card ("A newer preview is below.", "Nothing was changed."). */
    val statusLine: String?,
    /** "Nothing changes until you press Apply." (or the delete footnote) while the card can still be applied. */
    val footnote: String?,
    val primary: PrimaryAction?,
    /** A change that removes something: Cancel first, then the destructive button (B5, DR-48). */
    val cancelFirst: Boolean,
    /** After Apply: the Done line and what follows it (D44, DR-50). */
    val done: DoneLine?,
    /** Apply or Undo failed (A2/A3/U1): the failure card under the preview, with its actions. */
    val failure: FailureModel?,
)

data class PrimaryAction(val label: String, val destructive: Boolean, val enabled: Boolean, val busy: Boolean)

data class DoneLine(val text: String, val undo: UndoUi)

sealed interface UndoUi {
    /** The Undo button, offered until [untilMs] (10 minutes, D44). */
    data class Offered(val untilMs: Long) : UndoUi
    /** The inverse is being sent. */
    data object Undoing : UndoUi
    /** DR-50: the time ran out; the button is replaced by this text and the manual route. It never vanishes. */
    data class Lapsed(val line: String, val route: String) : UndoUi
    /** This change never had an Undo; the line says so plainly. */
    data class None(val line: String) : UndoUi
    /** Undone: "Put back. As you were." */
    data object Undone : UndoUi
}

/** A can't-answer card (K3, F5): what happened, that nothing was changed, and one way on, with Retry (DR-46). */
data class FailureModel(val title: String, val body: String, val actions: List<FailureButton>)

data class FailureButton(val action: FailureAction, val label: String, val primary: Boolean)

internal object AskCardPolicy {
    /**
     * [busy]: another turn is working or another write is in flight; Apply waits (the reducer refuses it then).
     * A failed apply is not applied again from the same card: its Retry asks again for a fresh preview (the
     * reducer applies only a LIVE card), so an APPLY_FAILED card shows the failure and no Apply.
     */
    fun preview(reply: Reply.Preview, undoOffered: Boolean, nowMs: Long, busy: Boolean = false): PreviewCardModel {
        val card = reply.card
        val stale = if (reply.notice == PreviewNotice.REFRESHED_AFTER_STALE) AssistantCopy.STALE_TITLE to AssistantCopy.STALE_BODY else null
        val applyLabel = if (card.destructive) AssistantCopy.DELETE else AssistantCopy.APPLY
        val footnote = if (card.destructive) AssistantCopy.DESTRUCTIVE_FOOTNOTE else AssistantCopy.FOOTNOTE
        return when (reply.status) {
            PreviewStatus.LIVE, PreviewStatus.APPLY_FAILED -> PreviewCardModel(
                badge = null,
                staleNotice = stale,
                statusLine = null,
                footnote = footnote.takeIf { reply.status == PreviewStatus.LIVE },
                primary = card.apply?.takeIf { reply.status == PreviewStatus.LIVE }
                    ?.let { PrimaryAction(applyLabel, card.destructive, enabled = !busy, busy = false) },
                cancelFirst = card.destructive && reply.status == PreviewStatus.LIVE && card.apply != null,
                done = null,
                failure = reply.failure?.let { failure(it) },
            )
            PreviewStatus.APPLYING -> PreviewCardModel(
                badge = null,
                staleNotice = stale,
                statusLine = null,
                footnote = footnote,
                primary = PrimaryAction(AssistantCopy.APPLYING, card.destructive, enabled = false, busy = true),
                cancelFirst = false,
                done = null,
                failure = null,
            )
            PreviewStatus.APPLIED, PreviewStatus.UNDOING, PreviewStatus.UNDONE -> PreviewCardModel(
                badge = if (reply.status == PreviewStatus.UNDONE) AssistantCopy.UNDONE else AssistantCopy.APPLIED,
                staleNotice = null,
                statusLine = null,
                footnote = null,
                primary = null,
                cancelFirst = false,
                done = DoneLine(doneText(reply), undo(reply, undoOffered, nowMs)),
                failure = reply.failure?.let { failure(it) },
            )
            PreviewStatus.REPLACED -> settled(AssistantCopy.REPLACED, AssistantCopy.REPLACED_LINE)
            PreviewStatus.KEPT -> settled(AssistantCopy.KEPT, AssistantCopy.KEPT_LINE)
            PreviewStatus.EXPIRED -> settled(AssistantCopy.EXPIRED, AssistantCopy.EXPIRED_LINE)
        }
    }

    /** The Undo part of the Done line at [nowMs]. [undoOffered]: the apply came back with an Undo (D44). */
    fun undo(reply: Reply.Preview, undoOffered: Boolean, nowMs: Long): UndoUi {
        val kind = reply.card.kind
        val until = reply.undoUntilMs
        return when {
            reply.status == PreviewStatus.UNDONE -> UndoUi.Undone
            reply.status == PreviewStatus.UNDOING -> UndoUi.Undoing
            until != null && nowMs < until -> UndoUi.Offered(until)
            undoOffered -> UndoUi.Lapsed(AssistantCopy.UNDO_LAPSED, PreviewCardPolicy.manualRoute(kind))
            else -> UndoUi.None(PreviewCardPolicy.noUndo(kind))
        }
    }

    /**
     * When the card must be drawn again by the clock alone: the moment an offered Undo lapses. One wait, never a
     * repeating tick (null: nothing on this card changes with time).
     */
    fun nextChangeAtMs(reply: Reply.Preview, nowMs: Long): Long? =
        reply.undoUntilMs?.takeIf { reply.status == PreviewStatus.APPLIED && it > nowMs }

    fun failure(failure: AssistantFailure): FailureModel {
        val retryAllowed = failure.retry != RetryRule.Never
        val actions = failure.actions
            .filter { it != FailureAction.RETRY || retryAllowed }
            .distinct()
            .mapIndexed { i, action -> FailureButton(action, AssistantCopy.action(action), primary = i == 0) }
        return FailureModel(
            title = AssistantCopy.failureTitle(failure.copy),
            body = PhoneAskCopy.failureBody(failure.copy, failure),
            actions = actions,
        )
    }

    private fun doneText(reply: Reply.Preview): String =
        if (reply.status == PreviewStatus.UNDONE) AssistantCopy.UNDO_DONE
        else if (PreviewCardPolicy.syncsToOthers(reply.card.kind)) "${AssistantCopy.DONE} ${AssistantCopy.DONE_SYNC}"
        else AssistantCopy.DONE

    private fun settled(badge: String, line: String) = PreviewCardModel(
        badge = badge,
        staleNotice = null,
        statusLine = line,
        footnote = null,
        primary = null,
        cancelFirst = false,
        done = null,
        failure = null,
    )
}

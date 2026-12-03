package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.AnswerPhase
import com.nuvio.app.features.assistant.api.ApplyCall
import com.nuvio.app.features.assistant.api.AssistantThread
import com.nuvio.app.features.assistant.api.CutReason
import com.nuvio.app.features.assistant.api.DropReason
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.api.PreviewCard
import com.nuvio.app.features.assistant.api.PreviewKind
import com.nuvio.app.features.assistant.api.PreviewNotice
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.StopReason
import com.nuvio.app.features.assistant.api.ThreadEffect
import com.nuvio.app.features.assistant.api.ThreadEvent
import com.nuvio.app.features.assistant.api.ThreadStep
import com.nuvio.app.features.assistant.api.TurnResult
import com.nuvio.app.features.assistant.api.ValidatedAnswer
import com.nuvio.app.features.assistant.internal.AssistantErrorPolicy
import com.nuvio.app.features.assistant.internal.AssistantThreadReducer
import com.nuvio.app.features.assistant.internal.AssistantTurnBudget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AssistantThreadReducerTest {
    private val t0 = 1_000_000L

    private fun empty() = AssistantThread(id = "c1", profileId = "p1", createdAtMs = t0, lastActiveAtMs = t0)

    private fun AssistantThread.on(event: ThreadEvent): ThreadStep = AssistantThreadReducer.reduce(this, event)

    private fun card(caption: String, at: Long = t0, destructive: Boolean = false, kind: PreviewKind = PreviewKind.COLLECTION, target: String? = null) =
        PreviewCard(kind, caption, "1 collection created", apply = applyCall(caption, at), destructive = destructive, createdAtMs = at, undoSupported = true, target = target)

    private fun applyCall(caption: String, at: Long) =
        ApplyCall("tuvora_apply_collection_changes", "{\"preview_hash\":\"h-$caption\"}", confirm = "tok-$caption", expiresAtMs = at + 15 * 60_000)

    /** Sends [text] and settles the turn with [result]; returns the thread. */
    private fun AssistantThread.turn(text: String, result: TurnResult, at: Long = t0): AssistantThread {
        val sent = on(ThreadEvent.Send(text, at)).thread
        return sent.on(ThreadEvent.Settled(sent.turns.last().id, result, at + 1)).thread
    }

    private fun AssistantThread.reply(i: Int) = turns[i].reply

    private fun applicableOrWriting(thread: AssistantThread) =
        thread.turns.count { (it.reply as? Reply.Preview)?.status?.let { s -> s.isApplicable || s.isWriting } == true }

    @Test
    fun `send starts one working turn and asks the loop to run it`() {
        val step = empty().on(ThreadEvent.Send("  make a Korean thrillers collection ", t0))
        val turn = step.thread.turns.single()
        assertEquals("make a Korean thrillers collection", turn.message, "message is trimmed")
        assertIs<Reply.Working>(turn.reply)
        assertEquals(listOf<ThreadEffect>(ThreadEffect.StartTurn(turn.id, turn.message!!)), step.effects, "one StartTurn")
        assertEquals("", step.thread.draft, "the box is emptied")
    }

    @Test
    fun `at most one turn works - a second send while working is refused`() {
        val working = empty().on(ThreadEvent.Send("first", t0)).thread
        val step = working.on(ThreadEvent.Send("second", t0 + 10))
        assertSame(working, step.thread, "refused event returns the same thread")
        assertTrue(step.effects.isEmpty(), "nothing is called")
    }

    @Test
    fun `a newer preview replaces the older live one and only the newest can be applied`() {
        val thread = empty()
            .turn("collection of thrillers", TurnResult.Preview(card("A")))
            .turn("what is on tonight", TurnResult.Question("Which country?", listOf("UK", "US")))
            .turn("UK", TurnResult.NothingToDo)
        // Answers and questions in between do not replace a preview (§2.2).
        assertEquals(PreviewStatus.LIVE, (thread.reply(0) as Reply.Preview).status, "still live after a question")

        val after = thread.turn("rearrange home rows", TurnResult.Preview(card("B", kind = PreviewKind.HOME_LAYOUT)))
        assertEquals(PreviewStatus.REPLACED, (after.reply(0) as Reply.Preview).status, "by time not by topic (Q3)")
        assertEquals(PreviewStatus.LIVE, (after.reply(3) as Reply.Preview).status, "newest is live")
        assertEquals(1, applicableOrWriting(after), "one applicable preview")

        val step = after.on(ThreadEvent.Apply(after.turns[0].id, t0 + 100))
        assertSame(after, step.thread, "Apply on a Replaced card changes nothing")
        assertTrue(step.effects.isEmpty(), "and calls nothing")
    }

    @Test
    fun `apply sends the card's apply call and marks the card applying - a stale preview is re-previewed first`() {
        val thread = empty().turn("make it", TurnResult.Preview(card("A")))
        val id = thread.turns[0].id
        val fresh = thread.on(ThreadEvent.Apply(id, t0 + 60_000))
        assertEquals(PreviewStatus.APPLYING, (fresh.thread.reply(0) as Reply.Preview).status, "applying")
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CallApply(id, applyCall("A", t0), rePreviewFirst = false)), fresh.effects, "apply with token")

        val old = thread.on(ThreadEvent.Apply(id, t0 + AssistantThreadReducer.PREVIEW_FRESH_MS + 1))
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CallApply(id, applyCall("A", t0), rePreviewFirst = true)), old.effects, "older than 10 min")
    }

    @Test
    fun `a preview with nothing to apply has no Apply`() {
        val thread = empty().turn("make it", TurnResult.Preview(card("A").copy(apply = null)))
        val step = thread.on(ThreadEvent.Apply(thread.turns[0].id, t0 + 5))
        assertSame(thread, step.thread, "refused")
        assertTrue(step.effects.isEmpty(), "nothing called")
    }

    @Test
    fun `apply is refused while a turn is working and send is refused while applying`() {
        val thread = empty().turn("make it", TurnResult.Preview(card("A")))
        val working = thread.on(ThreadEvent.Send("and another", t0 + 5)).thread
        val refused = working.on(ThreadEvent.Apply(thread.turns[0].id, t0 + 6))
        assertSame(working, refused.thread, "no apply mid-turn")

        val applying = thread.on(ThreadEvent.Apply(thread.turns[0].id, t0 + 5)).thread
        val send = applying.on(ThreadEvent.Send("next", t0 + 6))
        assertSame(applying, send.thread, "Send is off during Applying")
    }

    @Test
    fun `after apply the card is applied with undo for ten minutes`() {
        val thread = empty().turn("make it", TurnResult.Preview(card("A")))
        val id = thread.turns[0].id
        val applied = thread.on(ThreadEvent.Apply(id, t0 + 10)).thread
            .on(ThreadEvent.ApplySucceeded(id, undoAvailable = true, nowMs = t0 + 20)).thread
        val preview = applied.reply(0) as Reply.Preview
        assertEquals(PreviewStatus.APPLIED, preview.status, "applied")
        assertEquals(t0 + 20 + AssistantThreadReducer.UNDO_WINDOW_MS, preview.undoUntilMs, "undo window")

        val undo = applied.on(ThreadEvent.Undo(id, t0 + 30))
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CallUndo(id)), undo.effects, "undo calls the server")
        val undone = undo.thread.on(ThreadEvent.UndoSucceeded(id, t0 + 40)).thread
        assertEquals(PreviewStatus.UNDONE, (undone.reply(0) as Reply.Preview).status, "undone")

        val late = applied.on(ThreadEvent.Undo(id, t0 + 20 + AssistantThreadReducer.UNDO_WINDOW_MS))
        assertSame(applied, late.thread, "undo after the window is refused")
    }

    @Test
    fun `asking something else keeps undo but another change to the same thing ends it`() {
        val first = empty().turn("make it", TurnResult.Preview(card("A", target = "col-1")))
        val id = first.turns[0].id
        val applied = first.on(ThreadEvent.Apply(id, t0 + 10)).thread.on(ThreadEvent.ApplySucceeded(id, true, t0 + 20)).thread
        val chatted = applied.turn("what can you do", TurnResult.NothingToDo, at = t0 + 30)
        assertEquals(PreviewStatus.APPLIED, (chatted.reply(0) as Reply.Preview).status, "an Applied card is never replaced")
        assertTrue((chatted.reply(0) as Reply.Preview).undoUntilMs != null, "chat goes on, undo stays")

        val second = chatted.turn("rename it", TurnResult.Preview(card("B", target = "col-1")), at = t0 + 40)
        val id2 = second.turns.last().id
        val both = second.on(ThreadEvent.Apply(id2, t0 + 50)).thread.on(ThreadEvent.ApplySucceeded(id2, true, t0 + 60)).thread
        assertNull((both.reply(0) as Reply.Preview).undoUntilMs, "same thing changed again: first undo gone")
        assertTrue((both.turns.last().reply as Reply.Preview).undoUntilMs != null, "newest keeps its undo")
    }

    @Test
    fun `a stale apply replaces the card and adds a fresh live one below without a message`() {
        val thread = empty().turn("make it", TurnResult.Preview(card("A")))
        val id = thread.turns[0].id
        val stale = thread.on(ThreadEvent.Apply(id, t0 + 10)).thread
            .on(ThreadEvent.ApplyStale(id, card("A2", at = t0 + 20), t0 + 20)).thread
        assertEquals(PreviewStatus.REPLACED, (stale.reply(0) as Reply.Preview).status, "old card replaced")
        val fresh = stale.turns.last()
        assertNull(fresh.message, "no second copy of a message")
        assertEquals(PreviewNotice.REFRESHED_AFTER_STALE, (fresh.reply as Reply.Preview).notice, "A1 notice on top")
        assertEquals(1, applicableOrWriting(stale), "one applicable preview")
    }

    @Test
    fun `keep it only exists on a destructive card`() {
        val plain = empty().turn("make it", TurnResult.Preview(card("A")))
        assertSame(plain, plain.on(ThreadEvent.Keep(plain.turns[0].id, t0 + 5)).thread, "no Keep on a plain card")
        val destructive = empty().turn("delete the playlist", TurnResult.Preview(card("D", destructive = true, kind = PreviewKind.DELETE)))
        val kept = destructive.on(ThreadEvent.Keep(destructive.turns[0].id, t0 + 5)).thread
        assertEquals(PreviewStatus.KEPT, (kept.reply(0) as Reply.Preview).status, "kept")
        assertTrue(kept.on(ThreadEvent.Apply(kept.turns[0].id, t0 + 6)).effects.isEmpty(), "a Kept card cannot be applied")
    }

    @Test
    fun `stop then a late result leaves stopped and nothing is retried`() {
        val working = empty().on(ThreadEvent.Send("suggest a thriller", t0)).thread
        val id = working.turns[0].id
        val stop = working.on(ThreadEvent.Stop(t0 + 100))
        assertEquals(Reply.Stopped(StopReason.USER), stop.thread.reply(0), "stopped")
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CancelTurn(id)), stop.effects, "cancelled")
        val late = stop.thread.on(ThreadEvent.Settled(id, TurnResult.Preview(card("late")), t0 + 200))
        assertSame(stop.thread, late.thread, "late result ignored")
        val lateBlock = stop.thread.on(ThreadEvent.BlockSettled(id, AnswerBlock.Text("hi"), t0 + 200))
        assertSame(stop.thread, lateBlock.thread, "late block ignored")
    }

    @Test
    fun `leaving the app stops a working turn`() {
        val working = empty().on(ThreadEvent.Send("suggest a thriller", t0)).thread
        val left = working.on(ThreadEvent.AppBackgrounded(t0 + 5)).thread
        assertEquals(Reply.Stopped(StopReason.LEFT_APP), left.reply(0), "stopped when you left")
    }

    @Test
    fun `try again re-runs the same turn in place without adding a message`() {
        val working = empty().on(ThreadEvent.Send("suggest a thriller", t0)).thread
        val id = working.turns[0].id
        val failed = working.on(ThreadEvent.TurnFailed(id, AssistantErrorPolicy.offline(), t0 + 5)).thread
        val retry = failed.on(ThreadEvent.TryAgain(id, t0 + 10))
        assertEquals(1, retry.thread.turns.size, "no second message")
        assertIs<Reply.Working>(retry.thread.reply(0))
        assertEquals(listOf<ThreadEffect>(ThreadEffect.StartTurn(id, "suggest a thriller")), retry.effects, "same message re-run")
    }

    @Test
    fun `try again is not offered when retrying cannot help`() {
        val working = empty().on(ThreadEvent.Send("hi", t0)).thread
        val id = working.turns[0].id
        val notEligible = (AssistantErrorPolicy.onModelError(403, "subscription_sharing_user_not_eligible")
            as com.nuvio.app.features.assistant.internal.ErrorDecision.Show).failure
        val failed = working.on(ThreadEvent.TurnFailed(id, notEligible, t0 + 5)).thread
        assertSame(failed, failed.on(ThreadEvent.TryAgain(id, t0 + 10)).thread, "E1 has no Try again")
    }

    @Test
    fun `a stall ends the turn as failed never as a spinner`() {
        val working = empty().on(ThreadEvent.Send("hi", t0)).thread
        val id = working.turns[0].id
        assertSame(working, working.on(ThreadEvent.Tick(t0 + 24_999)).thread, "still within 25 s")
        val stalled = working.on(ThreadEvent.Tick(t0 + 25_000))
        assertEquals(FailureCopy.E6_STALLED, (stalled.thread.reply(0) as Reply.Failed).failure.copy, "E6")
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CancelTurn(id)), stalled.effects, "work cancelled")
    }

    @Test
    fun `progress restarts the stall but never the 120 s cap`() {
        var thread = empty().on(ThreadEvent.Send("hi", t0)).thread
        val id = thread.turns[0].id
        var now = t0
        while (now + 20_000 < t0 + AssistantTurnBudget.WHOLE_TURN_CAP_MS) {
            now += 20_000
            thread = thread.on(ThreadEvent.Progress(id, now)).thread
            assertIs<Reply.Working>(thread.on(ThreadEvent.Tick(now + 1)).thread.reply(0), "alive at $now")
        }
        val capped = thread.on(ThreadEvent.Tick(t0 + AssistantTurnBudget.WHOLE_TURN_CAP_MS)).thread
        assertEquals(FailureCopy.E7_TOO_BIG, (capped.reply(0) as Reply.Failed).failure.copy, "E7 at the cap")
    }

    @Test
    fun `a stall after some blocks keeps them and cuts the answer`() {
        val working = empty().on(ThreadEvent.Send("overview", t0)).thread
        val id = working.turns[0].id
        val streaming = working.on(ThreadEvent.BlockSettled(id, AnswerBlock.Text("Here you go."), t0 + 1_000)).thread
        val answer = streaming.reply(0) as Reply.Answer
        assertIs<AnswerPhase.Streaming>(answer.phase, "working ends at the first settled block")
        val cutThread = streaming.on(ThreadEvent.Tick(t0 + 1_000 + 25_000)).thread
        val cut = cutThread.reply(0) as Reply.Answer
        assertEquals(AnswerPhase.Cut(CutReason.STALLED), cut.phase, "That's as far as it got")
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("Here you go.")), cut.blocks, "blocks stay")
        assertTrue(cutThread.on(ThreadEvent.TryAgain(id, t0 + 27_000)).effects.isNotEmpty(), "Try again offered")
    }

    @Test
    fun `an answer with nothing valid ends as G1 never as an empty answer`() {
        val working = empty().on(ThreadEvent.Send("overview", t0)).thread
        val id = working.turns[0].id
        val ended = working.on(ThreadEvent.AnswerEnded(id, ValidatedAnswer.Unusable(listOf(DropReason.UNKNOWN_COMPONENT)), nowMs = t0 + 5)).thread
        assertEquals(FailureCopy.G1_SCRAMBLED, (ended.reply(0) as Reply.Failed).failure.copy, "G1")
    }

    @Test
    fun `the ninth tool call finishes with what it has and a tenth fails as too big`() {
        var thread = empty().on(ThreadEvent.Send("suggest Korean thrillers", t0)).thread
        val id = thread.turns[0].id
        repeat(AssistantTurnBudget.MAX_TOOL_CALLS) { i ->
            val step = thread.on(ThreadEvent.ToolCallRequested(id, t0 + i))
            assertEquals(listOf<ThreadEffect>(ThreadEffect.RunTool(id)), step.effects, "call ${i + 1} runs")
            thread = step.thread
        }
        val finish = thread.on(ThreadEvent.ToolCallRequested(id, t0 + 100))
        assertEquals(listOf<ThreadEffect>(ThreadEffect.FinishWithoutTools(id)), finish.effects, "cap: answer with what it has")
        assertTrue((finish.thread.reply(0) as Reply.Working).finishing, "finishing")
        val over = finish.thread.on(ThreadEvent.ToolCallRequested(id, t0 + 200))
        assertEquals(FailureCopy.E7_TOO_BIG, (over.thread.reply(0) as Reply.Failed).failure.copy, "E7")
        assertEquals(listOf<ThreadEffect>(ThreadEffect.CancelTurn(id)), over.effects, "cancelled")
    }

    @Test
    fun `a pick closes the question with a tick and chips stay under the newest reply only`() {
        val asked = empty().turn("what's on", TurnResult.Question("Which country?", listOf("UK", "US")))
        val withChips = asked.copy(turns = asked.turns.map { it.copy(chips = listOf("Only films")) })
        val next = withChips.on(ThreadEvent.Send("UK", t0 + 10)).thread
        val question = next.reply(0) as Reply.Question
        assertTrue(question.quiet, "card goes quiet")
        assertEquals("UK", question.picked, "pick shown with a tick")
        assertTrue(next.turns[0].chips.isEmpty(), "earlier chips removed")

        val other = asked.on(ThreadEvent.Send("never mind", t0 + 10)).thread.reply(0) as Reply.Question
        assertTrue(other.quiet && other.picked == null, "a message that is not a pick just closes it")
    }

    @Test
    fun `chips blocks of an earlier answer are removed when a new turn starts`() {
        val working = empty().on(ThreadEvent.Send("overview", t0)).thread
        val id = working.turns[0].id
        val answered = working.on(
            ThreadEvent.AnswerEnded(
                id,
                ValidatedAnswer.Laid(listOf(AnswerBlock.Text("Done."), AnswerBlock.Chips(listOf("More"))), emptyList()),
                nowMs = t0 + 5,
            ),
        ).thread
        val next = answered.on(ThreadEvent.Send("more", t0 + 10)).thread
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("Done.")), (next.reply(0) as Reply.Answer).blocks, "chips gone")
    }
}

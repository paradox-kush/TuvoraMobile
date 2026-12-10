package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.AnswerPhase
import com.nuvio.app.features.assistant.api.ApplyCall
import com.nuvio.app.features.assistant.api.AssistantThread
import com.nuvio.app.features.assistant.api.PreviewCard
import com.nuvio.app.features.assistant.api.PreviewKind
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.StoredCardKind
import com.nuvio.app.features.assistant.api.StoredChat
import com.nuvio.app.features.assistant.api.StoredTurn
import com.nuvio.app.features.assistant.api.ThreadEvent
import com.nuvio.app.features.assistant.api.Turn
import com.nuvio.app.features.assistant.api.TurnDeadline
import com.nuvio.app.features.assistant.internal.AccountEvent
import com.nuvio.app.features.assistant.internal.AssistantThreadReducer
import com.nuvio.app.features.assistant.internal.AssistantTurnBudget
import com.nuvio.app.features.assistant.internal.ChatHistoryPolicy
import com.nuvio.app.features.assistant.internal.HistoryWrite
import com.nuvio.app.features.assistant.internal.ReopenDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatHistoryPolicyTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day

    private fun chat(id: String, usedAt: Long, messageAt: Long = usedAt, turns: Int = 1, text: String = "hello") = StoredChat(
        id = id, profileId = "p1", title = id, createdAtMs = 0, lastMessageAtMs = messageAt, lastUsedAtMs = usedAt,
        turns = List(turns) { StoredTurn("$text $it", "reply", null) },
    )

    @Test
    fun `keeps the 20 chats used most recently`() {
        val chats = (1..23).map { chat("c$it", usedAt = now - it * 1000) }
        val result = ChatHistoryPolicy.trim(chats, now)
        assertEquals(20, result.kept.size, "20 per profile")
        assertEquals(listOf("c21", "c22", "c23"), result.removedIds.sorted(), "used longest ago go first")
    }

    @Test
    fun `drops chats whose last message is 30 days old`() {
        val result = ChatHistoryPolicy.trim(listOf(chat("new", now - day), chat("old", now - day, messageAt = now - 30 * day)), now)
        assertEquals(listOf("new"), result.kept.map { it.id }, "age counts from the last message")
    }

    @Test
    fun `keeps the newest 50 turns of a long chat and says so`() {
        val long = chat("long", now, turns = 60)
        val kept = ChatHistoryPolicy.trim(listOf(long), now).kept.single()
        assertEquals(50, kept.turns.size, "50 turns")
        assertEquals("hello 10", kept.turns.first().message, "oldest turns leave")
        assertTrue(kept.earlierTurnsRemoved, "Earlier messages were removed to save space")
    }

    @Test
    fun `size cap drops the chat used longest ago until the profile fits 2 MB`() {
        val big = "x".repeat(20_000)
        // Each chat ~ 50 turns x 20 kB = ~1 MB.
        val chats = listOf(chat("a", now - 3, turns = 50, text = big), chat("b", now - 2, turns = 50, text = big), chat("c", now - 1, turns = 50, text = big))
        val result = ChatHistoryPolicy.trim(chats, now)
        assertEquals(listOf("a"), result.removedIds, "least recently used goes")
        assertTrue(result.kept.sumOf { ChatHistoryPolicy.estimatedBytes(it) } <= ChatHistoryPolicy.MAX_BYTES_PER_PROFILE, "fits")
    }

    @Test
    fun `trims by count before age`() {
        // 21 chats: the least used one is fresh, the most used one is 31 days old by message.
        val chats = (1..20).map { chat("c$it", usedAt = now - it * 1000) } + chat("stale", usedAt = now, messageAt = now - 31 * day)
        val result = ChatHistoryPolicy.trim(chats, now)
        assertEquals(listOf("c20", "stale"), result.removedIds, "count removes c20 first, then age removes stale")
    }

    private fun threadWithLivePreview(): AssistantThread {
        val card = PreviewCard(PreviewKind.LIVE_TV, "Hide shopping channels", "214 hidden", apply = ApplyCall("tuvora_apply_live_tv_changes", "{\"preview_hash\":\"secret-hash\"}", confirm = "secret-confirm-token", expiresAtMs = now + 900_000), destructive = false, createdAtMs = now, undoSupported = true)
        val working = Reply.Working(TurnDeadline(com.nuvio.app.features.iptv.BoundedLoad.begin(com.nuvio.app.features.iptv.LoadSurface.ASSISTANT_TURN, now), now + 1))
        return AssistantThread(
            id = "c1", profileId = "p1", createdAtMs = now, lastActiveAtMs = now,
            turns = listOf(
                Turn("t1", "hide the shopping channels please", Reply.Preview(card, PreviewStatus.LIVE)),
                Turn("t2", "and a short answer", Reply.Answer(listOf(AnswerBlock.Text("Sure."), AnswerBlock.Chips(listOf("More"))), AnswerPhase.Complete)),
                Turn("t3", "still going", working),
            ),
        )
    }

    @Test
    fun `history off writes nothing`() {
        assertEquals(HistoryWrite.Nothing, ChatHistoryPolicy.onChatChanged(false, threadWithLivePreview(), emptyList(), now), "nothing written")
    }

    @Test
    fun `a stored chat holds no hash and no applicable preview`() {
        val write = ChatHistoryPolicy.onChatChanged(true, threadWithLivePreview(), emptyList(), now)
        val stored = assertIs<HistoryWrite.ReplaceAll>(write).chats.single()
        assertFalse(stored.toString().contains("secret-hash"), "preview_hash is never stored")
        assertFalse(stored.toString().contains("secret-confirm-token"), "the confirm token is never stored")
        assertNull((ChatHistoryPolicy.restore(stored, now).turns[0].reply as Reply.Preview).card.apply, "a restored card has no apply call")
        assertEquals(PreviewStatus.EXPIRED, stored.turns[0].card?.previewStatus, "a live preview is stored as expired")
        assertEquals(PreviewKind.LIVE_TV, stored.turns[0].card?.previewKind, "kind kept for drawing")
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("Sure.")), stored.turns[1].card?.blocks, "no chips stored")
        assertEquals(StoredCardKind.STOPPED, stored.turns[2].card?.kind, "a running reply is stored as stopped")
        assertEquals("hide the shopping channels please", stored.title, "title is the first message")
    }

    @Test
    fun `a restored chat has no live preview and cannot be applied`() {
        val stored = ChatHistoryPolicy.snapshot(threadWithLivePreview())!!
        val restored = ChatHistoryPolicy.restore(stored, now + day)
        assertTrue(restored.turns.none { (it.reply as? Reply.Preview)?.status?.isApplicable == true }, "no applicable preview")
        assertNull(restored.workingTurn, "nothing running")
        val step = AssistantThreadReducer.reduce(restored, ThreadEvent.Apply("t1", now + day))
        assertTrue(step.effects.isEmpty(), "Apply calls nothing")
        // The user can carry on typing in it.
        val next = AssistantThreadReducer.reduce(restored, ThreadEvent.Send("ask again", now + day))
        assertEquals("t4", next.thread.turns.last().id, "new turn ids continue")
    }

    @Test
    fun `an empty chat is never stored`() {
        val empty = AssistantThread(id = "c", profileId = "p1", createdAtMs = now, lastActiveAtMs = now)
        assertEquals(HistoryWrite.Nothing, ChatHistoryPolicy.onChatChanged(true, empty, emptyList(), now), "nothing to keep")
    }

    @Test
    fun `reopening within ten minutes returns the same chat and later a new one`() {
        val thread = AssistantThread(id = "c", profileId = "p1", createdAtMs = now, lastActiveAtMs = now)
        assertEquals(ReopenDecision.SAME_CHAT, ChatHistoryPolicy.onReopen(thread, now + 9 * 60_000), "inside 10 min")
        assertEquals(ReopenDecision.NEW_CHAT, ChatHistoryPolicy.onReopen(thread, now + 10 * 60_000), "after 10 min")
        assertEquals(ReopenDecision.NEW_CHAT, ChatHistoryPolicy.onReopen(null, now), "no chat yet")
    }

    @Test
    fun `the title is the first message cut to 60 characters`() {
        val title = ChatHistoryPolicy.title("make me a collection of every Korean thriller from the last ten years on Netflix please")
        assertTrue(title.length <= 61, "60 + ellipsis")
        assertTrue(title.endsWith("…"), "marked as cut")
        assertEquals("short one", ChatHistoryPolicy.title("  short   one "), "whitespace tidied")
    }

    @Test
    fun `chats go with the profile or Tuvora sign-out but not with a ChatGPT disconnect`() {
        assertTrue(ChatHistoryPolicy.deletesChats(AccountEvent.PROFILE_DELETED), "profile deleted")
        assertTrue(ChatHistoryPolicy.deletesChats(AccountEvent.SIGNED_OUT_OF_TUVORA), "signed out")
        assertTrue(ChatHistoryPolicy.deletesChats(AccountEvent.DELETE_CHATS_PRESSED), "delete chats")
        assertFalse(ChatHistoryPolicy.deletesChats(AccountEvent.CHATGPT_DISCONNECTED), "disconnect keeps them (Q7)")
    }

    @Test
    fun `the turn stall is the house BoundedLoad deadline of 25 s`() {
        val deadline = AssistantTurnBudget.start(now)
        assertEquals(now + 25_000, deadline.stall.deadlineAtMs, "25 s stall")
        assertEquals(now + 120_000, deadline.capAtMs, "120 s cap")
    }
}

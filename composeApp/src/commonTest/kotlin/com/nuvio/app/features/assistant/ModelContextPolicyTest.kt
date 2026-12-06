package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.ApplyCall
import com.nuvio.app.features.assistant.api.AssistantThread
import com.nuvio.app.features.assistant.api.PreviewCard
import com.nuvio.app.features.assistant.api.PreviewKind
import com.nuvio.app.features.assistant.api.ThreadEvent
import com.nuvio.app.features.assistant.api.TurnResult
import com.nuvio.app.features.assistant.internal.AssistantThreadReducer
import com.nuvio.app.features.assistant.internal.ModelContextPolicy
import com.nuvio.app.features.assistant.internal.ModelRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** S3 (nuvio-web confirm.ts): the server's confirm token is device-only — never in model-bound input. */
class ModelContextPolicyTest {
    private val t0 = 1_000_000L
    private val token = "eyJ2IjoxfQ.c2lnbmF0dXJl-confirm"

    private fun thread(previews: Int): AssistantThread {
        var thread = AssistantThread(id = "c1", profileId = "p1", createdAtMs = t0, lastActiveAtMs = t0)
        repeat(previews) { i ->
            thread = AssistantThreadReducer.reduce(thread, ThreadEvent.Send("make collection $i", t0 + i * 10L)).thread
            val card = PreviewCard(
                PreviewKind.COLLECTION, "Korean thrillers $i", "1 collection created",
                apply = ApplyCall("tuvora_apply_collection_changes", "{\"preview_hash\":\"ph-$i\"}", confirm = "$token-$i", expiresAtMs = t0 + 900_000),
                destructive = false, createdAtMs = t0, undoSupported = true,
            )
            thread = AssistantThreadReducer.reduce(thread, ThreadEvent.Settled(thread.turns.last().id, TurnResult.Preview(card), t0 + i * 10L + 1)).thread
        }
        return thread
    }

    @Test
    fun `the confirm token never appears in model-bound input`() {
        val thread = thread(previews = 2)
        val history = ModelContextPolicy.history(thread)
        val everything = history.joinToString("\n") { it.text }
        assertFalse(everything.contains(token), "no confirm token in history")
        assertFalse(everything.contains("ph-"), "no apply arguments in history")
        assertTrue(everything.contains("Korean thrillers 1"), "the newest preview is described in full")
        assertTrue(everything.contains("previewed: Korean thrillers 0 — replaced"), "older card as one line")

        // Even if a tool output echoed a token by mistake, it is withheld before it reaches the model.
        val echoed = """{"ok":true,"note":"confirm $token-1"}"""
        val forModel = ModelContextPolicy.toolOutputForModel(echoed, thread)
        assertFalse(forModel.contains(token), "token withheld from function_call_output")
        assertTrue(forModel.contains(ModelContextPolicy.WITHHELD), "marked withheld")
    }

    @Test
    fun `the apply call never prints its token`() {
        val call = ApplyCall("tuvora_apply_collection_changes", "{}", confirm = token, expiresAtMs = t0)
        assertFalse(call.toString().contains(token), "toString withholds the token (logs, crash reports)")
    }

    @Test
    fun `only the last 20 user messages go in full`() {
        var thread = AssistantThread(id = "c1", profileId = "p1", createdAtMs = t0, lastActiveAtMs = t0)
        repeat(25) { i ->
            thread = AssistantThreadReducer.reduce(thread, ThreadEvent.Send("message $i", t0 + i)).thread
            thread = AssistantThreadReducer.reduce(thread, ThreadEvent.Settled(thread.turns.last().id, TurnResult.NothingToDo, t0 + i)).thread
        }
        val users = ModelContextPolicy.history(thread).filter { it.role == ModelRole.USER }.map { it.text }
        assertEquals(20, users.size, "20 user messages")
        assertEquals("message 5", users.first(), "oldest five left out")
    }
}

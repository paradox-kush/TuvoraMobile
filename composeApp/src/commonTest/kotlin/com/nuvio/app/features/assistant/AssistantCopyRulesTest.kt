package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The owner's copy decisions of 2026-12-06 (DR-46, DR-48, DR-49, DR-51), checked on every failure the panel can show. */
class AssistantCopyRulesTest {

    private val failureTexts: List<String> = FailureCopy.entries.flatMap { copy ->
        listOf(AssistantCopy.failureTitle(copy), AssistantCopy.failureBody(copy, AssistantFailure(copy, emptyList(), reason = "test")))
    } + ConnectFailure.entries.flatMap { AssistantCopy.connectFailure(it).toList() } +
        FailureAction.entries.map(AssistantCopy::action)

    @Test
    fun `a failure offers Retry and never says try again`() {
        assertEquals("Retry", AssistantCopy.action(FailureAction.RETRY))
        failureTexts.forEach { assertFalse(it.contains("try again", ignoreCase = true), "DR-46: \"$it\"") }
    }

    @Test
    fun `error titles carry no jokes`() {
        val playful = listOf("tiger", "no worries", "having a moment", "went quiet", "scrambled", "turned us away", "on us", "in the way")
        failureTexts.forEach { text -> playful.forEach { assertFalse(text.contains(it, ignoreCase = true), "DR-49: \"$text\"") } }
    }

    @Test
    fun `on screen the assistant is called Ask`() {
        assertEquals("Ask", AssistantCopy.PANEL_TITLE)
        assertEquals("Ask", AssistantCopy.ENTRY_LABEL)
        (failureTexts + AssistantCopy.CONNECT_TITLE + AssistantCopy.CONNECT_BODY).forEach {
            assertFalse(it.contains("Tuvora Assistant"), "DR-51: \"$it\"")
        }
    }

    @Test
    fun `a delete is a plain confirm with no typed word`() {
        assertEquals("Delete", AssistantCopy.DELETE)
        assertFalse(AssistantCopy.DESTRUCTIVE_FOOTNOTE.contains("type", ignoreCase = true), "DR-48: no typed word")
        assertTrue(AssistantCopy.DESTRUCTIVE_FOOTNOTE.contains("Delete"))
    }

    @Test
    fun `a failed Undo does not send people to one screen, since it can follow a playlist delete`() {
        val body = AssistantCopy.failureBody(FailureCopy.U1_UNDO_CHANGED, null)
        assertFalse(body.contains("Collections"), body)
        assertTrue(body.contains("Nothing was changed"), body)
    }
}

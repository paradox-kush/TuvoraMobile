package com.nuvio.app.features.assistant.phone

import com.nuvio.app.features.assistant.api.ApplyCall
import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.api.PreviewCard
import com.nuvio.app.features.assistant.api.PreviewKind
import com.nuvio.app.features.assistant.api.PreviewNotice
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.RetryRule
import com.nuvio.app.features.assistant.internal.PreviewCardPolicy
import com.nuvio.app.features.assistant.api.ToolsError
import com.nuvio.app.features.assistant.internal.ConnectionFailurePolicy
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.phone.AskAccountGatePolicy
import com.nuvio.app.features.assistant.internal.phone.AskChatPage
import com.nuvio.app.features.assistant.internal.phone.AskCardPolicy
import com.nuvio.app.features.assistant.internal.phone.AskDialog
import com.nuvio.app.features.assistant.internal.phone.AskEntryPolicy
import com.nuvio.app.features.assistant.internal.phone.AskNav
import com.nuvio.app.features.assistant.internal.phone.AskVisibilityPolicy
import com.nuvio.app.features.assistant.internal.phone.AskPage
import com.nuvio.app.features.assistant.internal.phone.NewReplyLinePolicy
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.phone.SignerFailure
import com.nuvio.app.features.assistant.internal.phone.UndoUi
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AskPhonePoliciesTest {
    private val now = 5_000_000L
    private val apply = ApplyCall("tuvora_apply_collection_changes", "{}", "token", expiresAtMs = now + 900_000L)

    private fun card(destructive: Boolean = false, kind: PreviewKind = PreviewKind.COLLECTION, withApply: Boolean = true) =
        PreviewCard(kind, "New collection", "1 collection created", if (withApply) apply else null, destructive, now, undoSupported = true)

    private fun preview(status: PreviewStatus, card: PreviewCard = card(), undoUntil: Long? = null, failure: AssistantFailure? = null, notice: PreviewNotice? = null) =
        Reply.Preview(card, status, appliedAtMs = if (undoUntil != null) now else null, undoUntilMs = undoUntil, failure = failure, notice = notice)

    private val retryable = AssistantFailure(FailureCopy.T2_TUVORA_DOWN, listOf(FailureAction.RETRY), reason = "t2")

    // ------------------------------------------------------------------ preview card (K3 states)

    @Test
    fun `a live preview offers Apply with the footnote and no Cancel`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.LIVE), undoOffered = false, nowMs = now)
        assertEquals(AssistantCopy.APPLY, m.primary?.label)
        assertEquals(AssistantCopy.FOOTNOTE, m.footnote)
        assertFalse(m.cancelFirst)
        assertNull(m.badge)
    }

    @Test
    fun `a destructive preview puts Cancel first and the destructive button second DR-48`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.LIVE, card(destructive = true, kind = PreviewKind.DELETE)), false, now)
        assertTrue(m.cancelFirst)
        assertEquals(AssistantCopy.DELETE, m.primary?.label)
        assertEquals(true, m.primary?.destructive)
        assertEquals(AssistantCopy.DESTRUCTIVE_FOOTNOTE, m.footnote)
    }

    @Test
    fun `a preview with nothing to apply shows no button`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.LIVE, card(withApply = false)), false, now)
        assertNull(m.primary)
        assertFalse(m.cancelFirst)
    }

    @Test
    fun `applying shows Saving and cannot be pressed again`() {
        val p = AskCardPolicy.preview(preview(PreviewStatus.APPLYING), false, now).primary
        assertEquals(AssistantCopy.APPLYING, p?.label)
        assertEquals(false, p?.enabled)
        assertEquals(true, p?.busy)
    }

    @Test
    fun `applied inside the window offers Undo until its time`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.APPLIED, undoUntil = now + 600_000L), undoOffered = true, nowMs = now)
        assertEquals(AssistantCopy.APPLIED, m.badge)
        assertEquals(UndoUi.Offered(now + 600_000L), m.done?.undo)
        assertEquals(now + 600_000L, AskCardPolicy.nextChangeAtMs(preview(PreviewStatus.APPLIED, undoUntil = now + 600_000L), now))
    }

    @Test
    fun `after the window Undo is replaced by text and never vanishes DR-50`() {
        val reply = preview(PreviewStatus.APPLIED, undoUntil = now + 600_000L)
        val undo = AskCardPolicy.undo(reply, undoOffered = true, nowMs = now + 600_000L)
        val lapsed = assertIs<UndoUi.Lapsed>(undo)
        assertEquals(AssistantCopy.UNDO_LAPSED, lapsed.line)
        assertEquals(PreviewCardPolicy.manualRoute(PreviewKind.COLLECTION), lapsed.route)
        assertNull(AskCardPolicy.nextChangeAtMs(reply, now + 600_000L), "nothing left to wait for")
    }

    @Test
    fun `Undo cleared by a later change on the same thing also reads as lapsed`() {
        val undo = AskCardPolicy.undo(preview(PreviewStatus.APPLIED, undoUntil = null), undoOffered = true, nowMs = now)
        assertIs<UndoUi.Lapsed>(undo)
    }

    @Test
    fun `a change that never had Undo says so plainly`() {
        val undo = AskCardPolicy.undo(preview(PreviewStatus.APPLIED, card(kind = PreviewKind.HOME_LAYOUT)), undoOffered = false, nowMs = now)
        assertEquals(UndoUi.None(PreviewCardPolicy.noUndo(PreviewKind.HOME_LAYOUT)), undo)
    }

    @Test
    fun `undoing and undone`() {
        assertEquals(UndoUi.Undoing, AskCardPolicy.undo(preview(PreviewStatus.UNDOING), true, now))
        val m = AskCardPolicy.preview(preview(PreviewStatus.UNDONE), true, now)
        assertEquals(AssistantCopy.UNDONE, m.badge)
        assertEquals(AssistantCopy.UNDO_DONE, m.done?.text)
        assertEquals(UndoUi.Undone, m.done?.undo)
    }

    @Test
    fun `replaced kept and expired cards say why and offer nothing`() {
        val replaced = AskCardPolicy.preview(preview(PreviewStatus.REPLACED), false, now)
        assertEquals(AssistantCopy.REPLACED_LINE, replaced.statusLine)
        assertNull(replaced.primary)
        assertEquals(AssistantCopy.KEPT_LINE, AskCardPolicy.preview(preview(PreviewStatus.KEPT), false, now).statusLine)
        assertEquals(AssistantCopy.EXPIRED_LINE, AskCardPolicy.preview(preview(PreviewStatus.EXPIRED), false, now).statusLine)
    }

    @Test
    fun `a failed apply shows the failure with Retry and no Apply on the old card`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.APPLY_FAILED, failure = retryable), false, now)
        assertNull(m.primary, "the reducer applies only a live card: Retry asks again for a fresh preview")
        assertEquals(listOf(FailureAction.RETRY), m.failure?.actions?.map { it.action })
        assertEquals(AssistantCopy.RETRY, m.failure?.actions?.first()?.label)
    }

    @Test
    fun `Apply waits while another turn works`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.LIVE), false, now, busy = true)
        assertEquals(false, m.primary?.enabled)
    }

    @Test
    fun `a fresh card after a stale apply carries the notice`() {
        val m = AskCardPolicy.preview(preview(PreviewStatus.LIVE, notice = PreviewNotice.REFRESHED_AFTER_STALE), false, now)
        assertEquals(AssistantCopy.STALE_TITLE to AssistantCopy.STALE_BODY, m.staleNotice)
    }

    // ------------------------------------------------------------------ can't-answer cards

    @Test
    fun `a failure that retrying cannot help has no Retry`() {
        val e1 = AssistantFailure(FailureCopy.E1_NOT_ELIGIBLE, listOf(FailureAction.SEE_PLANS, FailureAction.RETRY), RetryRule.Never, reason = "e1")
        assertEquals(listOf(FailureAction.SEE_PLANS), AskCardPolicy.failure(e1).actions.map { it.action })
    }

    @Test
    fun `every can't-answer body on a phone says nothing was changed and never says this computer K3`() {
        val connectOnly = setOf(FailureCopy.E1_NOT_ELIGIBLE, FailureCopy.T5_NOT_EDITABLE, FailureCopy.T6_TOO_MUCH, FailureCopy.T7_NOT_IN_REGION)
        for (copy in FailureCopy.entries) {
            val body = PhoneAskCopy.failureBody(copy, null)
            assertFalse("this computer" in body, "$copy")
            assertFalse("the assistant" in body.lowercase(), "$copy names the assistant on screen (DR-51)")
            if (copy !in connectOnly) assertTrue("Nothing was changed" in body, "$copy must say nothing was changed")
        }
    }

    @Test
    fun `the first action of a failure is the primary one`() {
        val e2 = AssistantFailure(FailureCopy.E2_USAGE_LIMIT, listOf(FailureAction.MANAGE_USAGE, FailureAction.RETRY), reason = "e2")
        val buttons = AskCardPolicy.failure(e2).actions
        assertEquals(listOf(true, false), buttons.map { it.primary })
    }

    // ------------------------------------------------------------------ entry, new-reply line, navigation

    @Test
    fun `Ask is offered only on a grown-up profile on Tuvoras own backend`() {
        assertTrue(AskEntryPolicy.available(activeProfileIsKids = false, onTuvoraBackend = true))
        assertFalse(AskEntryPolicy.available(activeProfileIsKids = true, onTuvoraBackend = true), "kids profiles get no Ask")
        assertFalse(AskEntryPolicy.available(activeProfileIsKids = false, onTuvoraBackend = false), "self-hosted gets no Ask")
        assertFalse(AskEntryPolicy.available(activeProfileIsKids = null, onTuvoraBackend = true), "no profile yet")
    }

    @Test
    fun `the Assistant switch hides every entry point only where Ask is available`() {
        assertTrue(AskVisibilityPolicy.inNavigation(available = true, shownOnDevice = true))
        assertFalse(AskVisibilityPolicy.inNavigation(available = true, shownOnDevice = false), "switch off hides Ask")
        assertFalse(AskVisibilityPolicy.inNavigation(available = false, shownOnDevice = true), "kids or self-hosted: never")
        assertFalse(AskVisibilityPolicy.inNavigation(available = false, shownOnDevice = false))
    }

    @Test
    fun `the way back to the switch stays open while Ask is hidden`() {
        assertTrue(AskVisibilityPolicy.settingsReachable(available = true), "Settings › Integrations › Assistant still opens")
        assertFalse(AskVisibilityPolicy.settingsReachable(available = false), "no settings page where Ask is not offered")
    }

    @Test
    fun `new content follows a reader at the bottom and shows the line to one who scrolled up`() {
        assertEquals(NewReplyLinePolicy.OnNewContent.Follow, NewReplyLinePolicy.onNewContent(atBottom = true, working = true, newMessage = false))
        assertEquals(NewReplyLinePolicy.OnNewContent.ShowLine, NewReplyLinePolicy.onNewContent(atBottom = false, working = true, newMessage = false))
        assertEquals(NewReplyLinePolicy.OnNewContent.Follow, NewReplyLinePolicy.onNewContent(atBottom = false, working = true, newMessage = true), "their own message brings them down")
        assertFalse(NewReplyLinePolicy.visibleAfterScroll(visible = true, atBottom = true), "back at the bottom: the line goes")
        assertTrue(NewReplyLinePolicy.visibleAfterScroll(visible = true, atBottom = false))
    }

    @Test
    fun `Back closes a confirm then a page then the sheet one step at a time`() {
        var nav = AskNav().openAt(AskPage.Chat).show(AskPage.Settings).ask(AskDialog.Disconnect)
        nav = nav.back()
        assertEquals(AskNav(open = true, page = AskPage.Settings), nav)
        nav = nav.back()
        assertEquals(AskNav(open = true, page = AskPage.Chat), nav)
        nav = nav.back()
        assertFalse(nav.open)
    }

    @Test
    fun `closing and opening again lands on the chat`() {
        val nav = AskNav().openAt(AskPage.RecentChats).close().openAt()
        assertEquals(AskNav(open = true, page = AskPage.Chat), nav)
    }

    // ------------------------------------------------------------------ copy rules (DR-46, DR-49, DR-51)

    @Test
    fun `phone copy never says this computer keychain or the assistant on screen`() {
        val lines = PhoneAskCopy.CONNECT_POINTS + listOf(
            PhoneAskCopy.CONNECTING_TITLE, PhoneAskCopy.CONNECTING_SLOW, PhoneAskCopy.TIMED_OUT_BODY, PhoneAskCopy.NO_SECURE_STORAGE_BODY,
            PhoneAskCopy.EXPIRED_BODY, PhoneAskCopy.DISCONNECT_TITLE, PhoneAskCopy.DISCONNECT_BODY, PhoneAskCopy.DELETE_CHATS_TITLE,
            PhoneAskCopy.NO_RECENT_CHATS, PhoneAskCopy.DATA_NOTICE, PhoneAskCopy.DATA_NOTICE_BANNER_TITLE, PhoneAskCopy.IN_MODEL_WORDS,
            PhoneAskCopy.PAIRING_LIST_EMPTY, PhoneAskCopy.PAIRING_LIST_FAILED_BODY, PhoneAskCopy.PAIRING_NOT_SIGNED_IN_BODY,
            PhoneAskCopy.PAIRING_SEND_FAILED_BODY, PhoneAskCopy.PAIRING_PRIVACY,
        ) + ConnectFailure.entries.flatMap { PhoneAskCopy.connectFailure(it).toList() } +
            SignerFailure.entries.flatMap { PhoneAskCopy.signerFailure(it).toList() }
        for (line in lines) {
            val lower = line.lowercase()
            assertFalse("this computer" in lower, line)
            assertFalse("keychain" in lower, line)
            assertFalse("in your browser" in lower, line)
            assertFalse("the assistant" in lower, "DR-51: $line")
            assertFalse("try again" in lower, "DR-46: $line")
        }
    }

    @Test
    fun `the phone timed-out line states the phone deadline`() {
        assertEquals(PhoneAskCopy.TIMED_OUT_BODY, PhoneAskCopy.connectFailure(ConnectFailure.TIMED_OUT).second)
        assertNotNull(PhoneAskCopy.connectFailure(ConnectFailure.CANCELLED).second.takeIf { "Nothing was connected" in it })
    }

    @Test
    fun `the code path claims only what it can prove - PAIRING_CONTRACT 4`() {
        val lower = PhoneAskCopy.PAIRING_PRIVACY.lowercase()
        assertFalse("can't read" in lower || "cannot read" in lower, "the code path trusts our server")
    }

    // ---- DR-56 F17: Ask is offered without a Tuvora account, and says what is needed before it spends a request

    @Test
    fun `no Tuvora session shows the gate whatever the ChatGPT connection is`() {
        assertEquals(AskChatPage.Gate, AskAccountGatePolicy.page(false, ConnectionUi.SignedOut))
        assertEquals(AskChatPage.Gate, AskAccountGatePolicy.page(false, ConnectionUi.SignedIn("me@example.com")))
    }

    @Test
    fun `a Tuvora session goes on to connect or chat as before`() {
        assertEquals(AskChatPage.Connect, AskAccountGatePolicy.page(true, ConnectionUi.SignedOut))
        assertEquals(AskChatPage.Chat, AskAccountGatePolicy.page(true, ConnectionUi.SignedIn("me@example.com")))
    }

    @Test
    fun `a missing Tuvora session is its own failure - not Tuvora being down and never Retry`() {
        val failure = ConnectionFailurePolicy.tools(ToolsError.NotSignedInToTuvora)
        assertEquals(FailureCopy.T9_NEEDS_TUVORA_ACCOUNT, failure.copy, "the old mapping said T2 Tuvora is down")
        assertEquals(listOf(FailureAction.SIGN_IN_TO_TUVORA), failure.actions)
        assertEquals(RetryRule.Never, failure.retry)
    }
}

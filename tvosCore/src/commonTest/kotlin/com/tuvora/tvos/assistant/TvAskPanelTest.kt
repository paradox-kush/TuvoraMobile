package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.AnswerPhase
import com.nuvio.app.features.assistant.api.ApplyCall
import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.AssistantThread
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.api.PreviewCard
import com.nuvio.app.features.assistant.api.PreviewKind
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.StopReason
import com.nuvio.app.features.assistant.api.Turn
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.chat.OpenTitle
import com.nuvio.app.features.assistant.internal.chat.PanelScreen
import com.nuvio.app.features.assistant.internal.chat.TitleArt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Ask panel as values (kit K3, TV column; DR-12/46/48/50). */
class TvAskPanelTest {
    private val now = 1_000_000L
    private val signedIn = AssistantPanelState(open = true, connection = ConnectionUi.SignedIn("viewer@example.test"))

    private fun thread(vararg turns: Turn) = AssistantThread(id = "c1", profileId = "1", turns = turns.toList(), createdAtMs = now, lastActiveAtMs = now)

    private fun card(destructive: Boolean = false, kind: PreviewKind = PreviewKind.COLLECTION) = PreviewCard(
        kind = kind,
        caption = "Friday films",
        summary = "1 collection created",
        apply = ApplyCall("apply_collection", "{}", "token", now + 900_000),
        destructive = destructive,
        createdAtMs = now,
        undoSupported = true,
    )

    private fun state(vararg turns: Turn) = signedIn.copy(thread = thread(*turns))

    private fun cardRow(ui: TvAskUi, key: String) = ui.rows.filterIsInstance<TvAskRow.Card>().single { it.key == key }

    // ---------------------------------------------------------------- screens

    @Test
    fun eachConnectionStateHasItsScreen() {
        assertEquals(TvAskScreen.CHECKING, TvAskProjection.screenOf(AssistantPanelState()), "checking")
        assertEquals(TvAskScreen.INTRO, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.SignedOut)), "intro")
        assertEquals(TvAskScreen.PAIRING, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.Connecting(0))), "pairing")
        assertEquals(TvAskScreen.PLAN_NOTICE, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.PlanNotice(null))), "plan notice")
        assertEquals(TvAskScreen.EXPIRED, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.Expired)), "expired")
        assertEquals(TvAskScreen.CHAT, TvAskProjection.screenOf(signedIn), "chat")
        assertEquals(TvAskScreen.SETTINGS, TvAskProjection.screenOf(signedIn.copy(screen = PanelScreen.Settings)), "settings")
    }

    @Test
    fun theIntroFocusesContinueAndSaysTheSignInStaysOnThisDevice() {
        val ui = TvAskProjection.project(AssistantPanelState(connection = ConnectionUi.SignedOut), now)
        val sheet = ui.sheet!!
        assertEquals(TvAskCopy.CONTINUE_WITH_CHATGPT, sheet.buttons.single { it.focusFirst }.label, "Continue is focused")
        assertTrue(sheet.points.last().endsWith("Your ChatGPT sign-in stays on this device."), "kit K3 TV intro")
    }

    @Test
    fun aConnectFailureOffersRetryInTvWords() {
        val ui = TvAskProjection.project(AssistantPanelState(connection = ConnectionUi.ConnectFailed(ConnectFailure.NO_SECURE_STORAGE)), now)
        val sheet = ui.sheet!!
        assertTrue(sheet.body!!.startsWith("This TV's keychain"), "said on a TV")
        assertEquals(TvAskCopy.RETRY, sheet.buttons.last().label, "Retry (DR-46)")
        assertEquals(TvAskActionKind.CONNECT, sheet.buttons.last().action.kind, "Retry pairs again")
    }

    @Test
    fun theDisconnectConfirmPutsTheSafeChoiceFirstAndFocused() {
        val ui = TvAskProjection.project(signedIn.copy(screen = PanelScreen.ConfirmDisconnect), now)
        val buttons = ui.sheet!!.buttons
        assertEquals(listOf(TvAskCopy.DISCONNECT_KEEP, TvAskCopy.DISCONNECT_CONFIRM), buttons.map { it.label }, "Cancel first, then the verb (DR-48)")
        assertTrue(buttons[0].focusFirst, "the safe choice is focused")
        assertEquals(TvAskButtonStyle.DESTRUCTIVE, buttons[1].style, "the verb is destructive")
    }

    @Test
    fun anEmptyChatShowsTheGreetingAndStarterChips() {
        val ui = TvAskProjection.project(signedIn.copy(greeting = "Evening. What can I help with?"), now)
        assertEquals("Evening. What can I help with?", ui.greeting, "greeting")
        val chips = ui.rows.single() as TvAskRow.Buttons
        assertTrue(chips.buttons.all { it.style == TvAskButtonStyle.CHIP && it.action.kind == TvAskActionKind.CHIP }, "starter chips")
    }

    // ---------------------------------------------------------------- the thread

    @Test
    fun messagesAreReadOnlyRowsAndOnlyButtonsTakeFocus() {
        val ui = TvAskProjection.project(state(Turn("t1", "Hi", Reply.Answer(listOf(AnswerBlock.Text("Hello.")), AnswerPhase.Complete))), now)
        assertEquals(TvAskRow.UserMessage("t1.m", "Hi"), ui.rows[0], "the message")
        assertEquals(TvAskRow.Words("t1.b0", "Hello."), ui.rows[1], "the reply's words")
    }

    @Test
    fun aPickCarriesWhereItOpensAndOneWithNoKnownPageDoesNot() {
        // Owner report 12-07: picks in an answer could not be opened.
        val answer = Reply.Answer(listOf(AnswerBlock.Posters(listOf("m603", "tt5753856", "tt0000001"), "Tonight's picks", null)), AnswerPhase.Complete)
        val s = state(Turn("t1", "Pick something", answer)).copy(
            titles = mapOf(
                "m603" to TitleArt("The Matrix", "https://img/603.jpg"),
                "tt5753856" to TitleArt("Dark", null, type = "series"),
                "tt0000001" to TitleArt("Unknown", null),
            ),
        )
        val row = TvAskProjection.project(s, now).rows.filterIsInstance<TvAskRow.Posters>().single()
        assertEquals("Tonight's picks", row.title, "the row's title")
        assertEquals(OpenTitle("movie", "tmdb:603", "The Matrix"), row.items[0].opens, "a discovered movie opens its details page")
        assertEquals("https://img/603.jpg", row.items[0].posterUrl, "the cover is kept")
        assertEquals(OpenTitle("series", "tt5753856", "Dark"), row.items[1].opens, "a history title opens with its own id and type")
        assertNull(row.items[2].opens, "no type: a plain picture, not a button")
    }

    @Test
    fun aLivePreviewOffersApplyFocusedWithItsFootnote() {
        val ui = TvAskProjection.project(state(Turn("t1", "Make it", Reply.Preview(card(), PreviewStatus.LIVE))), now)
        val row = cardRow(ui, "t1.p")
        assertEquals(listOf("Apply"), row.buttons.map { it.label }, "Apply")
        assertTrue(row.buttons.single().focusFirst, "focused")
        assertEquals(listOf("Nothing changes until you press Apply."), row.notes, "footnote")
    }

    @Test
    fun aDestructivePreviewPutsKeepItFirstThenDelete() {
        val ui = TvAskProjection.project(state(Turn("t1", "Delete it", Reply.Preview(card(destructive = true, kind = PreviewKind.DELETE), PreviewStatus.LIVE))), now)
        val row = cardRow(ui, "t1.p")
        assertEquals(listOf("Keep it", "Delete"), row.buttons.map { it.label }, "Keep first (DR-48)")
        assertTrue(row.buttons[0].focusFirst, "the safe choice is focused")
        assertEquals(TvAskButtonStyle.DESTRUCTIVE, row.buttons[1].style, "Delete is destructive")
    }

    @Test
    fun savingShowsASpinnerLineAndNoButtons() {
        val ui = TvAskProjection.project(state(Turn("t1", "Make it", Reply.Preview(card(), PreviewStatus.APPLYING))), now)
        val row = cardRow(ui, "t1.p")
        assertEquals("Saving…", row.busy, "Saving…")
        assertEquals(emptyList(), row.buttons, "nothing to press while saving")
        assertFalse(ui.composerEnabled, "the composer waits too")
    }

    @Test
    fun undoShowsUntilItsTimeThenSaysItIsNoLongerAvailable() {
        val applied = Reply.Preview(card(), PreviewStatus.APPLIED, appliedAtMs = now, undoUntilMs = now + 600_000)
        val s = state(Turn("t1", "Make it", applied))

        val before = TvAskProjection.project(s, now)
        assertEquals(listOf("Undo"), cardRow(before, "t1.p").buttons.map { it.label }, "Undo while offered")
        assertEquals(now + 600_000, before.nextChangeAtMs, "the one instant the frame changes by itself")

        val after = TvAskProjection.project(s, now + 600_000)
        val row = cardRow(after, "t1.p")
        assertEquals(emptyList(), row.buttons, "Undo is gone")
        assertTrue("Undo is no longer available." in row.notes, "it never vanishes silently (DR-50)")
        assertNull(after.nextChangeAtMs, "nothing left to wait for")
    }

    @Test
    fun aFailureSaysWhatHappenedWithRetryLastAndFocused() {
        val failure = AssistantFailure(FailureCopy.E3_UNAVAILABLE, listOf(FailureAction.RETRY, FailureAction.EDIT_REQUEST), reason = "e3")
        val ui = TvAskProjection.project(state(Turn("t1", "Hi", Reply.Failed(failure))), now)
        val row = cardRow(ui, "t1.f")
        assertEquals("ChatGPT isn't answering", row.title, "the §6 title")
        assertEquals(listOf("Edit request", "Retry"), row.buttons.map { it.label }, "secondary first, Retry last")
        assertEquals(TvAskButtonStyle.PRIMARY, row.buttons.last().style, "Retry is primary")
        assertTrue(row.buttons.last().focusFirst, "Retry is focused")
    }

    @Test
    fun anOlderFailureLosesItsRetry() {
        val failure = AssistantFailure(FailureCopy.E3_UNAVAILABLE, listOf(FailureAction.RETRY), reason = "e3")
        val ui = TvAskProjection.project(
            state(Turn("t1", "Hi", Reply.Failed(failure)), Turn("t2", "Again", Reply.Stopped(StopReason.USER))),
            now,
        )
        assertEquals(emptyList(), cardRow(ui, "t1.f").buttons, "only the newest reply offers Retry")
    }

    @Test
    fun aSignedOutFailureSaysThisTv() {
        assertTrue(TvAskCopy.failureBody(FailureCopy.E4_SIGNED_OUT, null).contains("on this TV"), "E4 on a TV")
    }

    @Test
    fun aStoppedReplyOffersAskAgain() {
        val ui = TvAskProjection.project(state(Turn("t1", "Hi", Reply.Stopped(StopReason.USER))), now)
        val again = ui.rows.filterIsInstance<TvAskRow.Buttons>().single()
        assertEquals(TvAskAction(TvAskActionKind.ASK_AGAIN, "t1"), again.buttons.single().action, "Ask again")
    }

    @Test
    fun chipsShowOnlyUnderTheNewestReply() {
        val ui = TvAskProjection.project(
            state(
                Turn("t1", "A", Reply.NothingToDo, chips = listOf("Old chip")),
                Turn("t2", "B", Reply.NothingToDo, chips = listOf("New chip")),
            ),
            now,
        )
        val chips = ui.rows.filterIsInstance<TvAskRow.Buttons>().flatMap { it.buttons }.map { it.label }
        assertEquals(listOf("New chip"), chips, "D43")
    }

    @Test
    fun theToastIsNeverDrawnUnlessLatched() {
        val ui = TvAskProjection.project(signedIn.copy(toast = "Deleted."), now)
        assertNull(ui.notice, "the controller's timed toast is not a frame field")
    }

    // ---------------------------------------------------------------- latch and dispatch

    @Test
    fun theLatchHoldsANoticeUntilThePersonActs() {
        val latch = TvAskNoticeLatch()
        latch.observe("Deleted.")
        latch.observe(null) // the controller's 3 s timer cleared it
        assertEquals("Deleted.", latch.notice, "it stays (DR-12/DR-50)")
        latch.clear()
        assertNull(latch.notice, "the next action clears it")
        latch.observe(null)
        assertNull(latch.notice, "a clear does not bring it back")
        latch.observe("Deleted.")
        assertEquals("Deleted.", latch.notice, "the same text latches again after a clear")
    }

    // ---------------------------------------------------------------- DR-56 F17: the account gate

    @Test
    fun aTvWithNoTuvoraAccountOpensOnTheGateWhateverChatGptIs() {
        assertEquals(TvAskScreen.NEEDS_ACCOUNT, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.SignedOut), signedInToTuvora = false), "signed out of ChatGPT")
        assertEquals(TvAskScreen.NEEDS_ACCOUNT, TvAskProjection.screenOf(signedIn, signedInToTuvora = false), "connected to ChatGPT")
        assertEquals(TvAskScreen.INTRO, TvAskProjection.screenOf(AssistantPanelState(connection = ConnectionUi.SignedOut), signedInToTuvora = true), "with an account it is the connect page")
    }

    @Test
    fun theGateSaysWhatIsNeededAndOffersSignInFirstFocusedAndNotNow() {
        val sheet = TvAskProjection.project(signedIn, now, signedInToTuvora = false).sheet!!
        assertEquals("Ask needs a Tuvora account", sheet.title, "title")
        assertEquals(listOf(TvAskCopy.NOT_NOW, TvAskCopy.SIGN_IN_TO_TUVORA), sheet.buttons.map { it.label }, "two buttons, no Retry")
        val primary = sheet.buttons.single { it.focusFirst }
        assertEquals(TvAskActionKind.SIGN_IN_TO_TUVORA, primary.action.kind, "Sign in is focused")
        assertEquals(TvAskActionKind.CLOSE_PANEL, sheet.buttons.first().action.kind, "Not now closes")
    }

    @Test
    fun signInReachesTheTarget() {
        val t = Recording()
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.SIGN_IN_TO_TUVORA), t)
        assertEquals(listOf("signIn"), t.calls, "dispatch")
    }

    private class Recording : TvAskTarget {
        val calls = mutableListOf<String>()
        override fun connect() { calls += "connect" }
        override fun close() { calls += "close" }
        override fun dismissPlanNotice() { calls += "dismissPlanNotice" }
        override fun backToConnect() { calls += "backToConnect" }
        override fun send(text: String) { calls += "send:$text" }
        override fun chip(text: String) { calls += "chip:$text" }
        override fun stop() { calls += "stop" }
        override fun tryAgain(turnId: String) { calls += "tryAgain:$turnId" }
        override fun failureAction(turnId: String, action: FailureAction) { calls += "failure:$turnId:$action" }
        override fun askAgain(turnId: String) { calls += "askAgain:$turnId" }
        override fun apply(turnId: String) { calls += "apply:$turnId" }
        override fun keep(turnId: String) { calls += "keep:$turnId" }
        override fun undo(turnId: String) { calls += "undo:$turnId" }
        override fun openSource(url: String) { calls += "source:$url" }
        override fun newChat() { calls += "newChat" }
        override fun showRecentChats() { calls += "recent" }
        override fun openChat(chatId: String) { calls += "openChat:$chatId" }
        override fun deleteChat(chatId: String) { calls += "deleteChat:$chatId" }
        override fun retryRecentChats() { calls += "retryRecent" }
        override fun askDeleteChats() { calls += "askDeleteChats" }
        override fun confirmDeleteChats() { calls += "confirmDeleteChats" }
        override fun askDisconnect() { calls += "askDisconnect" }
        override fun confirmDisconnect() { calls += "confirmDisconnect" }
        override fun backToChat() { calls += "backToChat" }
        override fun showSettings() { calls += "settings" }
        override fun setWatchSharing(on: Boolean) { calls += "watch:$on" }
        override fun openManageUsage() { calls += "manageUsage" }
        override fun dismissDataNotice() { calls += "dismissDataNotice" }
        override fun signInToTuvora() { calls += "signIn" }
    }

    @Test
    fun everyActionReachesItsControllerCall() {
        val t = Recording()
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.APPLY, "t1"), t)
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.FAILURE_ACTION, "t2", failure = FailureAction.MANAGE_USAGE), t)
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.SAVE_AS_COLLECTION, text = "Friday"), t)
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.SET_WATCH_SHARING, flag = false), t)
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.OPEN_SOURCE, text = "https://example.test"), t)
        TvAskDispatch.perform(TvAskAction(TvAskActionKind.APPLY), t) // no turn: nothing
        assertEquals(
            listOf("apply:t1", "failure:t2:MANAGE_USAGE", "send:Save these as a collection called Friday", "watch:false", "source:https://example.test"),
            t.calls,
            "dispatch",
        )
    }

    // ---------------------------------------------------------------- copy

    @Test
    fun tvCopyNeverSaysThisComputer() {
        val lines = TvAskCopy.CONNECT_POINTS + listOf(
            TvAskCopy.DISCONNECT_TITLE,
            TvAskCopy.DELETE_CHATS_TITLE,
            TvAskCopy.NO_RECENT_CHATS,
            TvAskCopy.EXPIRED_BODY,
            TvAskCopy.failureBody(FailureCopy.E4_SIGNED_OUT, null),
        ) + ConnectFailure.entries.map { TvAskCopy.connectFailure(it).second }
        lines.filter { it.contains("this computer") }.let { assertEquals(emptyList(), it, "said as this TV / this device") }
    }

    @Test
    fun theCountdownReadsMinutesAndSeconds() {
        assertEquals("Good for 4:32", TvAskCopy.goodFor(272), "kit wording")
        assertEquals("Good for 0:05", TvAskCopy.goodFor(5), "padded seconds")
        assertEquals("Good for 0:00", TvAskCopy.goodFor(-3), "never negative")
    }

    @Test
    fun failuresNeverSayTryAgain() {
        val lines = TvAskCopy.run {
            listOf(PAIRING_LOST_TITLE, PAIRING_LOST_BODY, PAIRING_CREATE_FAILED_TITLE) +
                TvPairingCreateRefusal.entries.map { pairingCreateFailed(it) }
        }
        assertTrue(lines.none { it.contains("Try again", ignoreCase = true) }, "DR-46: the action is Retry")
        assertTrue(lines.filter { it.endsWith(".") }.all { it.contains("Nothing was connected") || it.contains("Retry") }, "says nothing happened")
    }

    @Test
    fun factLabelsComeFromTheFactsOwnKey() {
        assertEquals("Episodes left", TvAskFacts.label("r2.episodes_left"), "Desktop factLabel")
        assertIs<String>(TvAskFacts.label("x"), "any ref")
    }
}

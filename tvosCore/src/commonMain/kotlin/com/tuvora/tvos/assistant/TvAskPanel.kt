package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.AnswerPhase
import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.api.PreviewNotice
import com.nuvio.app.features.assistant.api.PreviewStatus
import com.nuvio.app.features.assistant.api.Reply
import com.nuvio.app.features.assistant.api.RetryRule
import com.nuvio.app.features.assistant.api.StopReason
import com.nuvio.app.features.assistant.api.TableCell
import com.nuvio.app.features.assistant.api.ToolValue
import com.nuvio.app.features.assistant.api.Turn
import com.nuvio.app.features.assistant.internal.AssistantGreetingPolicy
import com.nuvio.app.features.assistant.internal.PreviewCardPolicy
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.chat.OpenTitle
import com.nuvio.app.features.assistant.internal.chat.PanelScreen
import com.nuvio.app.features.assistant.internal.chat.PickTargets
import com.nuvio.app.features.assistant.internal.chat.RecentChatsUi
import com.nuvio.app.features.assistant.internal.history.ToolValues
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/**
 * The Ask panel on Apple TV as plain values (kit K3, TV column). The SwiftUI views draw a [TvAskUi] and send back
 * [TvAskAction]s; every decision about what shows, in what order and with which buttons lives here, tested, so the
 * views do no logic (house rule: no I/O and no decisions in views).
 *
 * TV-specific rules carried by the model:
 *  - Nothing leaves by itself (DR-12/DR-50): the controller's timed toast is never drawn as a toast; [TvAskNoticeLatch]
 *    holds it as a line until the person's next action. An Undo that runs out becomes "Undo is no longer available".
 *  - Messages never take focus: only [TvAskButton]s, and a pick that opens a title ([TvAskPoster.opens]), are
 *    focusable; a row without them is read-only.
 *  - Links are QR hand-offs: a link action goes to the host's `openInBrowser`, which the TV draws as a QR.
 *  - Destructive previews: Keep it first, then Delete (DR-48). Failures say what happened and offer Retry (DR-46).
 */
enum class TvAskScreen { NEEDS_ACCOUNT, CHECKING, INTRO, PAIRING, PLAN_NOTICE, CONNECT_FAILED, EXPIRED, CHAT, RECENT_CHATS, CONFIRM_DELETE_CHATS, CONFIRM_DISCONNECT, SETTINGS }

enum class TvAskActionKind {
    CONNECT, CLOSE_PANEL, SIGN_IN_TO_TUVORA, DISMISS_PLAN_NOTICE, BACK_TO_CONNECT,
    SEND, CHIP, STOP, TRY_AGAIN, FAILURE_ACTION, ASK_AGAIN, APPLY, KEEP, UNDO, SAVE_AS_COLLECTION, OPEN_SOURCE,
    NEW_CHAT, SHOW_RECENT_CHATS, OPEN_CHAT, DELETE_CHAT, RETRY_RECENT_CHATS, ASK_DELETE_CHATS, CONFIRM_DELETE_CHATS,
    ASK_DISCONNECT, CONFIRM_DISCONNECT, BACK_TO_CHAT, SHOW_SETTINGS, SET_WATCH_SHARING, MANAGE_USAGE, DISMISS_DATA_NOTICE,
}

/** One thing the person can do. [turnId] names the turn, [text] a chip/message/chat id/url, [flag] a toggle's new value. */
data class TvAskAction(
    val kind: TvAskActionKind,
    val turnId: String? = null,
    val text: String? = null,
    val failure: FailureAction? = null,
    val flag: Boolean = false,
)

enum class TvAskButtonStyle { PRIMARY, SECONDARY, DESTRUCTIVE, CHIP }

data class TvAskButton(
    val label: String,
    val action: TvAskAction,
    val style: TvAskButtonStyle = TvAskButtonStyle.SECONDARY,
    val enabled: Boolean = true,
    /** Where focus lands when this group appears (kit: Close on the waiting dialog, New code when expired). */
    val focusFirst: Boolean = false,
)

/**
 * A cover. [opens] is where a pick in an answer leads (that title's details page, via `PickTargets`): the view draws
 * it as a focusable button that closes Ask and opens the page. Null = a plain picture, never focusable (a preview's
 * tiles, a pick with no known page).
 */
data class TvAskPoster(val name: String, val posterUrl: String?, val opens: OpenTitle? = null)

/** A line of a list, guide or table: [primary] left, [secondary] under it, [trailing] right. */
data class TvAskLine(val primary: String, val secondary: String? = null, val trailing: String? = null)

/** The rows of the chat, top to bottom. [key] is stable across frames (SwiftUI identity). */
sealed interface TvAskRow {
    val key: String

    data class UserMessage(override val key: String, val text: String) : TvAskRow
    /** A reply's words, or a quiet note ("Stopped. Nothing was changed.", "Earlier messages were removed…"). */
    data class Words(override val key: String, val text: String, val quiet: Boolean = false, val title: String? = null) : TvAskRow
    data class Posters(override val key: String, val title: String?, val items: List<TvAskPoster>) : TvAskRow
    /** Stats, tool lists, model lists, tables and guides as lines. [modelWords]: "In the assistant's words." */
    data class Lines(
        override val key: String,
        val title: String?,
        val lines: List<TvAskLine>,
        val more: String? = null,
        val modelWords: Boolean = false,
    ) : TvAskRow
    data class Progress(override val key: String, val name: String, val posterUrl: String?, val line: String?, val percent: Int?, val left: String?) : TvAskRow
    /** The working line with its finished steps; Stop is the one button. */
    data class Working(override val key: String, val line: String, val steps: List<String>, val stop: TvAskButton) : TvAskRow
    /**
     * A card: preview, failure, question, a settled preview's small card. [status] is a status word (Applied,
     * Kept, Replaced, Expired, Undone); [busy] a spinner line (Saving…, Putting it back…); [notes] quiet lines under it.
     */
    data class Card(
        override val key: String,
        val title: String,
        val body: String? = null,
        val status: String? = null,
        val busy: String? = null,
        val warnings: List<String> = emptyList(),
        val tiles: List<TvAskPoster> = emptyList(),
        val notes: List<String> = emptyList(),
        val buttons: List<TvAskButton> = emptyList(),
        val quiet: Boolean = false,
        val warning: Boolean = false,
        /** The status word is good news (Applied): drawn in the success colour. */
        val positive: Boolean = false,
    ) : TvAskRow
    /** Chips, sources, "Save as a collection": a row of buttons. */
    data class Buttons(override val key: String, val title: String?, val buttons: List<TvAskButton>) : TvAskRow
}

/** A dialog-shaped screen: intro, plan notice, connect failure, expired, the two confirms. */
data class TvAskSheet(
    val title: String,
    val body: String? = null,
    val points: List<String> = emptyList(),
    val buttons: List<TvAskButton> = emptyList(),
)

data class TvAskRecent(
    val loading: Boolean,
    val failed: Boolean,
    val chats: List<TvAskButton>,
    val emptyLine: String?,
    val buttons: List<TvAskButton>,
)

data class TvAskSettings(
    val signedInAs: String?,
    val watchSharingOn: Boolean,
    val toggle: TvAskButton,
    val buttons: List<TvAskButton>,
)

data class TvAskUi(
    val screen: TvAskScreen,
    /** "Using ChatGPT plan" or "Limit reached"; null when not signed in. */
    val planLine: String? = null,
    val manageUsage: TvAskButton? = null,
    val sheet: TvAskSheet? = null,
    val greeting: String? = null,
    val greetingSub: String? = null,
    val rows: List<TvAskRow> = emptyList(),
    val draft: String = "",
    /** False while a turn works or an apply saves: the field is read-only, Stop is on the working row. */
    val composerEnabled: Boolean = false,
    val dataNotice: TvAskSheet? = null,
    /** The latched "Deleted." line (never a fading toast) with its OK. */
    val notice: String? = null,
    val recent: TvAskRecent? = null,
    val settings: TvAskSettings? = null,
    /** The More menu (Recent chats, New chat, Assistant settings), present once signed in. */
    val more: List<TvAskButton> = emptyList(),
    /** The next instant the frame changes by itself (an Undo running out): re-project then. One wait, no ticking. */
    val nextChangeAtMs: Long? = null,
)

object TvAskProjection {
    fun project(s: AssistantPanelState, nowMs: Long, latchedNotice: String? = null, signedInToTuvora: Boolean = true): TvAskUi {
        val screen = screenOf(s, signedInToTuvora)
        return when (screen) {
            TvAskScreen.NEEDS_ACCOUNT -> TvAskUi(
                screen,
                sheet = TvAskSheet(
                    TvAskCopy.NEEDS_ACCOUNT_TITLE,
                    TvAskCopy.NEEDS_ACCOUNT_BODY,
                    buttons = listOf(
                        TvAskButton(TvAskCopy.NOT_NOW, TvAskAction(TvAskActionKind.CLOSE_PANEL)),
                        TvAskButton(TvAskCopy.SIGN_IN_TO_TUVORA, TvAskAction(TvAskActionKind.SIGN_IN_TO_TUVORA), TvAskButtonStyle.PRIMARY, focusFirst = true),
                    ),
                ),
            )
            TvAskScreen.CHECKING -> TvAskUi(screen)
            TvAskScreen.INTRO -> TvAskUi(screen, sheet = intro())
            TvAskScreen.PAIRING -> TvAskUi(screen)
            TvAskScreen.PLAN_NOTICE -> TvAskUi(
                screen,
                sheet = TvAskSheet(
                    TvAskCopy.PLAN_NOTICE_TITLE,
                    TvAskCopy.PLAN_NOTICE_BODY,
                    points = listOf(TvAskCopy.DATA_NOTICE),
                    buttons = listOf(
                        TvAskButton(TvAskCopy.MANAGE_USAGE, TvAskAction(TvAskActionKind.MANAGE_USAGE)),
                        TvAskButton(TvAskCopy.GOT_IT, TvAskAction(TvAskActionKind.DISMISS_PLAN_NOTICE), TvAskButtonStyle.PRIMARY, focusFirst = true),
                    ),
                ),
            )
            TvAskScreen.CONNECT_FAILED -> {
                val (title, body) = TvAskCopy.connectFailure((s.connection as ConnectionUi.ConnectFailed).reason)
                TvAskUi(
                    screen,
                    sheet = TvAskSheet(
                        title,
                        body,
                        buttons = listOf(
                            TvAskButton(TvAskCopy.CLOSE, TvAskAction(TvAskActionKind.BACK_TO_CONNECT)),
                            TvAskButton(TvAskCopy.RETRY, TvAskAction(TvAskActionKind.CONNECT), TvAskButtonStyle.PRIMARY, focusFirst = true),
                        ),
                    ),
                )
            }
            TvAskScreen.EXPIRED -> TvAskUi(
                screen,
                sheet = TvAskSheet(
                    TvAskCopy.EXPIRED_TITLE,
                    TvAskCopy.EXPIRED_BODY,
                    buttons = listOf(
                        TvAskButton(TvAskCopy.NOT_NOW, TvAskAction(TvAskActionKind.CLOSE_PANEL)),
                        TvAskButton(TvAskCopy.CONTINUE_WITH_CHATGPT, TvAskAction(TvAskActionKind.CONNECT), TvAskButtonStyle.PRIMARY, focusFirst = true),
                    ),
                ),
            )
            else -> signedIn(s, screen, nowMs, latchedNotice)
        }
    }

    fun screenOf(s: AssistantPanelState, signedInToTuvora: Boolean = true): TvAskScreen =
        if (TvAskGatePolicy.needsAccount(signedInToTuvora)) TvAskScreen.NEEDS_ACCOUNT else connectionScreen(s)

    private fun connectionScreen(s: AssistantPanelState): TvAskScreen = when (s.connection) {
        ConnectionUi.Checking -> TvAskScreen.CHECKING
        ConnectionUi.SignedOut -> TvAskScreen.INTRO
        is ConnectionUi.Connecting -> TvAskScreen.PAIRING
        is ConnectionUi.ConnectFailed -> TvAskScreen.CONNECT_FAILED
        is ConnectionUi.PlanNotice -> TvAskScreen.PLAN_NOTICE
        ConnectionUi.Expired -> TvAskScreen.EXPIRED
        is ConnectionUi.SignedIn -> when (s.screen) {
            PanelScreen.Chat -> TvAskScreen.CHAT
            PanelScreen.RecentChats -> TvAskScreen.RECENT_CHATS
            PanelScreen.ConfirmDeleteChats -> TvAskScreen.CONFIRM_DELETE_CHATS
            PanelScreen.ConfirmDisconnect -> TvAskScreen.CONFIRM_DISCONNECT
            PanelScreen.Settings -> TvAskScreen.SETTINGS
        }
    }

    private fun intro() = TvAskSheet(
        TvAskCopy.CONNECT_TITLE,
        TvAskCopy.CONNECT_BODY,
        points = TvAskCopy.CONNECT_POINTS,
        buttons = listOf(
            TvAskButton(TvAskCopy.NOT_NOW, TvAskAction(TvAskActionKind.CLOSE_PANEL)),
            TvAskButton(TvAskCopy.CONTINUE_WITH_CHATGPT, TvAskAction(TvAskActionKind.CONNECT), TvAskButtonStyle.PRIMARY, focusFirst = true),
        ),
    )

    private fun signedIn(s: AssistantPanelState, screen: TvAskScreen, nowMs: Long, latchedNotice: String?): TvAskUi {
        val email = (s.connection as? ConnectionUi.SignedIn)?.email
        val thread = s.thread
        val busy = thread?.workingTurn != null || thread?.applyingTurn != null
        val rows = if (screen == TvAskScreen.CHAT) chatRows(s, nowMs) else emptyList()
        val empty = thread == null || thread.turns.isEmpty()
        return TvAskUi(
            screen = screen,
            planLine = if (s.limitReached) TvAskCopy.LIMIT_LINE else TvAskCopy.PLAN_LINE,
            manageUsage = TvAskButton(TvAskCopy.MANAGE_USAGE, TvAskAction(TvAskActionKind.MANAGE_USAGE)),
            sheet = when (screen) {
                TvAskScreen.CONFIRM_DELETE_CHATS -> TvAskSheet(
                    TvAskCopy.DELETE_CHATS_TITLE,
                    AssistantCopy.deleteChatsBody((s.recent as? RecentChatsUi.Loaded)?.chats?.size ?: 0, s.profileName),
                    buttons = listOf(
                        TvAskButton(TvAskCopy.KEEP_THEM, TvAskAction(TvAskActionKind.SHOW_RECENT_CHATS), focusFirst = true),
                        TvAskButton(TvAskCopy.DELETE_CHATS, TvAskAction(TvAskActionKind.CONFIRM_DELETE_CHATS), TvAskButtonStyle.DESTRUCTIVE),
                    ),
                )
                TvAskScreen.CONFIRM_DISCONNECT -> TvAskSheet(
                    TvAskCopy.DISCONNECT_TITLE,
                    TvAskCopy.DISCONNECT_BODY,
                    buttons = listOf(
                        TvAskButton(TvAskCopy.DISCONNECT_KEEP, TvAskAction(TvAskActionKind.SHOW_SETTINGS), focusFirst = true),
                        TvAskButton(TvAskCopy.DISCONNECT_CONFIRM, TvAskAction(TvAskActionKind.CONFIRM_DISCONNECT), TvAskButtonStyle.DESTRUCTIVE),
                    ),
                )
                else -> null
            },
            greeting = if (screen == TvAskScreen.CHAT && empty) s.greeting.ifBlank { null } else null,
            greetingSub = if (screen == TvAskScreen.CHAT && empty) AssistantGreetingPolicy.SUBLINE else null,
            rows = rows,
            draft = thread?.draft.orEmpty(),
            composerEnabled = !busy,
            dataNotice = if (s.dataNoticeBanner) {
                TvAskSheet(
                    TvAskCopy.DATA_NOTICE_BANNER_TITLE,
                    TvAskCopy.DATA_NOTICE,
                    buttons = listOf(
                        TvAskButton(TvAskCopy.SETTINGS, TvAskAction(TvAskActionKind.SHOW_SETTINGS)),
                        TvAskButton(TvAskCopy.GOT_IT, TvAskAction(TvAskActionKind.DISMISS_DATA_NOTICE), TvAskButtonStyle.PRIMARY),
                    ),
                )
            } else {
                null
            },
            notice = latchedNotice,
            recent = if (screen == TvAskScreen.RECENT_CHATS) recent(s) else null,
            settings = if (screen == TvAskScreen.SETTINGS) {
                TvAskSettings(
                    signedInAs = email?.let { "${TvAskCopy.SIGNED_IN_AS} $it" },
                    watchSharingOn = s.watchSharingOn,
                    toggle = TvAskButton(TvAskCopy.SETTINGS_WATCH_TITLE, TvAskAction(TvAskActionKind.SET_WATCH_SHARING, flag = !s.watchSharingOn), focusFirst = true),
                    buttons = listOf(
                        TvAskButton(TvAskCopy.MANAGE_USAGE, TvAskAction(TvAskActionKind.MANAGE_USAGE)),
                        TvAskButton(TvAskCopy.DISCONNECT, TvAskAction(TvAskActionKind.ASK_DISCONNECT), TvAskButtonStyle.DESTRUCTIVE),
                        TvAskButton(TvAskCopy.BACK_TO_CHAT, TvAskAction(TvAskActionKind.BACK_TO_CHAT)),
                    ),
                )
            } else {
                null
            },
            more = listOf(
                TvAskButton(TvAskCopy.NEW_CHAT, TvAskAction(TvAskActionKind.NEW_CHAT)),
                TvAskButton(TvAskCopy.RECENT_CHATS, TvAskAction(TvAskActionKind.SHOW_RECENT_CHATS)),
                TvAskButton(TvAskCopy.SETTINGS, TvAskAction(TvAskActionKind.SHOW_SETTINGS)),
            ),
            nextChangeAtMs = thread?.turns?.mapNotNull { (it.reply as? Reply.Preview)?.undoUntilMs }?.filter { it > nowMs }?.minOrNull(),
        )
    }

    private fun recent(s: AssistantPanelState): TvAskRecent {
        val back = TvAskButton(TvAskCopy.BACK_TO_CHAT, TvAskAction(TvAskActionKind.BACK_TO_CHAT))
        return when (val r = s.recent) {
            RecentChatsUi.Loading -> TvAskRecent(loading = true, failed = false, chats = emptyList(), emptyLine = null, buttons = listOf(back))
            RecentChatsUi.Failed -> TvAskRecent(
                loading = false,
                failed = true,
                chats = emptyList(),
                emptyLine = TvAskCopy.RECENT_FAILED,
                buttons = listOf(back, TvAskButton(TvAskCopy.RETRY, TvAskAction(TvAskActionKind.RETRY_RECENT_CHATS), TvAskButtonStyle.PRIMARY, focusFirst = true)),
            )
            is RecentChatsUi.Loaded -> TvAskRecent(
                loading = false,
                failed = false,
                chats = r.chats.mapIndexed { i, c -> TvAskButton(c.title, TvAskAction(TvAskActionKind.OPEN_CHAT, text = c.id), focusFirst = i == 0) },
                emptyLine = if (r.chats.isEmpty()) TvAskCopy.NO_RECENT_CHATS else null,
                buttons = listOfNotNull(
                    back,
                    if (r.chats.isNotEmpty()) TvAskButton(TvAskCopy.DELETE_CHATS, TvAskAction(TvAskActionKind.ASK_DELETE_CHATS), TvAskButtonStyle.DESTRUCTIVE) else null,
                ),
            )
        }
    }

    // ---------------------------------------------------------------- the chat

    fun chatRows(s: AssistantPanelState, nowMs: Long): List<TvAskRow> {
        val thread = s.thread ?: return starterChips()
        if (thread.turns.isEmpty()) return starterChips()
        val rows = mutableListOf<TvAskRow>()
        if (thread.earlierTurnsRemoved) rows += TvAskRow.Words("trimmed", AssistantCopy.TRIMMED, quiet = true)
        val busy = thread.workingTurn != null || thread.applyingTurn != null
        val newestId = thread.turns.last().id
        thread.turns.forEach { turn ->
            val newest = turn.id == newestId
            turn.message?.let { rows += TvAskRow.UserMessage("${turn.id}.m", it) }
            rows += replyRows(turn, newest, busy, s, nowMs)
            if (newest && !turn.reply.isRunning) {
                val chips = turn.chips + ((turn.reply as? Reply.Answer)?.blocks?.filterIsInstance<AnswerBlock.Chips>()?.flatMap { it.requests }.orEmpty())
                if (chips.isNotEmpty()) {
                    rows += TvAskRow.Buttons("${turn.id}.chips", null, chips.distinct().map { TvAskButton(it, TvAskAction(TvAskActionKind.CHIP, text = it), TvAskButtonStyle.CHIP, enabled = !busy) })
                }
            }
        }
        return rows
    }

    private fun starterChips(): List<TvAskRow> = listOf(
        TvAskRow.Buttons("starters", null, AssistantGreetingPolicy.chips.map { TvAskButton(it, TvAskAction(TvAskActionKind.CHIP, text = it), TvAskButtonStyle.CHIP) }),
    )

    private fun replyRows(turn: Turn, newest: Boolean, busy: Boolean, s: AssistantPanelState, nowMs: Long): List<TvAskRow> {
        val id = turn.id
        val askAgain: List<TvAskRow> = if (newest && turn.message != null) {
            listOf(TvAskRow.Buttons("$id.again", null, listOf(TvAskButton(AssistantCopy.ASK_AGAIN, TvAskAction(TvAskActionKind.ASK_AGAIN, id), TvAskButtonStyle.CHIP, enabled = !busy))))
        } else {
            emptyList()
        }
        return when (val r = turn.reply) {
            is Reply.Working -> listOf(working(id, s))
            is Reply.Question -> listOf(
                TvAskRow.Card(
                    "$id.q",
                    r.text,
                    status = if (r.quiet) r.picked else null,
                    buttons = if (r.quiet) emptyList() else r.choices.map { TvAskButton(it, TvAskAction(TvAskActionKind.SEND, text = it), TvAskButtonStyle.CHIP, enabled = !busy) },
                    quiet = r.quiet,
                ),
            )
            is Reply.Answer -> {
                val out = r.blocks.flatMapIndexed { i, b -> blockRows("$id.b$i", id, b, s) }.toMutableList()
                if (r.criteria.isNotEmpty()) out.add(0, TvAskRow.Words("$id.criteria", r.criteria.joinToString(" · "), quiet = true))
                when (r.phase) {
                    is AnswerPhase.Streaming -> out += working(id, s)
                    is AnswerPhase.Cut -> {
                        out += TvAskRow.Words("$id.cut", AssistantCopy.CUT, quiet = true)
                        if (newest) out += TvAskRow.Buttons("$id.cutRetry", null, listOf(TvAskButton(TvAskCopy.RETRY, TvAskAction(TvAskActionKind.TRY_AGAIN, id), TvAskButtonStyle.PRIMARY, enabled = !busy)))
                    }
                    AnswerPhase.Complete -> Unit
                }
                out
            }
            is Reply.Preview -> previewRows(turn, r, newest, busy, s, nowMs)
            Reply.NothingToDo -> listOf(TvAskRow.Words("$id.nothing", AssistantCopy.NOTHING_TO_DO))
            is Reply.NoMatches -> listOf(TvAskRow.Card("$id.none", AssistantCopy.NO_MATCHES_TITLE, AssistantCopy.noMatchesBody(r.criteria)))
            is Reply.Failed -> listOf(failureCard("$id.f", id, r.failure, newest, busy))
            is Reply.Stopped -> listOf(
                TvAskRow.Words("$id.stopped", if (r.reason == StopReason.LEFT_APP) AssistantCopy.STOPPED_LEFT else AssistantCopy.STOPPED, quiet = true),
            ) + askAgain
        }
    }

    private fun working(turnId: String, s: AssistantPanelState) = TvAskRow.Working(
        "$turnId.working",
        s.statusLine ?: "",
        s.steps,
        TvAskButton(TvAskCopy.STOP, TvAskAction(TvAskActionKind.STOP), TvAskButtonStyle.SECONDARY),
    )

    private fun blockRows(key: String, turnId: String, b: AnswerBlock, s: AssistantPanelState): List<TvAskRow> = when (b) {
        is AnswerBlock.Text -> listOf(TvAskRow.Words(key, b.body))
        is AnswerBlock.Posters -> listOf(
            TvAskRow.Posters(key, b.name, b.ids.map { id -> s.titles[id].let { a -> TvAskPoster(a?.name.orEmpty(), a?.posterUrl, PickTargets.of(id, a)) } }),
        )
        is AnswerBlock.Stats -> listOf(
            TvAskRow.Lines(key, null, b.items.map { TvAskLine(ToolValues.display(it.fact.value), TvAskFacts.label(it.fact.ref), it.note) }),
        )
        is AnswerBlock.ListFromTool -> listOf(
            TvAskRow.Lines(
                key,
                b.title,
                b.rows.map { row ->
                    val f = (row as? ToolValue.Obj)?.fields.orEmpty()
                    TvAskLine(f[b.show]?.let(ToolValues::display).orEmpty(), trailing = b.detail?.let { d -> f[d]?.let(ToolValues::display) })
                },
                more = if (b.moreCount > 0) "and ${b.moreCount} more" else null,
            ),
        )
        is AnswerBlock.ListOfWords -> listOf(TvAskRow.Lines(key, b.title, b.items.map { TvAskLine(it) }, modelWords = true))
        is AnswerBlock.Table -> listOf(
            TvAskRow.Lines(
                key,
                b.columns.joinToString(" · ").ifBlank { null },
                b.rows.map { row ->
                    TvAskLine(row.joinToString(" · ") { c -> if (c is TableCell.Fact) ToolValues.display(c.fact.value) else (c as TableCell.Words).text })
                },
                modelWords = b.hasModelWords,
            ),
        )
        is AnswerBlock.Guide -> listOf(
            TvAskRow.Lines(key, null, b.slots.mapNotNull { s.programmes[it] }.map { TvAskLine(it.title, it.channel, if (it.now) AssistantCopy.NOW else "${it.start}–${it.end}") }),
        )
        is AnswerBlock.Progress -> {
            val p = s.progressOf[b.titleId]
            listOf(TvAskRow.Progress(key, p?.name ?: b.titleId, p?.posterUrl, p?.let(AssistantCopy::progressLine), p?.percent, p?.episodesLeft?.let(AssistantCopy::episodesLeft)))
        }
        // Sources: each a QR hand-off (no browser on a TV).
        AnswerBlock.Sources -> s.sources[turnId].orEmpty().takeIf { it.isNotEmpty() }?.let { src ->
            listOf(TvAskRow.Buttons(key, TvAskCopy.SOURCES, src.map { TvAskButton(it.title, TvAskAction(TvAskActionKind.OPEN_SOURCE, text = it.url)) }))
        }.orEmpty()
        is AnswerBlock.Chips -> emptyList() // drawn under the newest reply (D43)
        is AnswerBlock.SaveAsCollection -> listOf(
            TvAskRow.Buttons(key, null, listOf(TvAskButton(AssistantCopy.SAVE_AS_COLLECTION, TvAskAction(TvAskActionKind.SAVE_AS_COLLECTION, text = b.name)))),
        )
    }

    private fun previewRows(turn: Turn, r: Reply.Preview, newest: Boolean, busy: Boolean, s: AssistantPanelState, nowMs: Long): List<TvAskRow> {
        val id = turn.id
        val card = r.card
        val extras = s.previews[id]
        val summary = card.summary.ifEmpty { null }
        return when (r.status) {
            PreviewStatus.REPLACED -> listOf(TvAskRow.Card("$id.p", card.caption, summary, status = AssistantCopy.REPLACED, notes = listOf(AssistantCopy.REPLACED_LINE), quiet = true))
            PreviewStatus.KEPT -> listOf(TvAskRow.Card("$id.p", card.caption, status = AssistantCopy.KEPT, notes = listOf(AssistantCopy.KEPT_LINE), quiet = true))
            PreviewStatus.EXPIRED -> listOfNotNull(
                TvAskRow.Card("$id.p", card.caption, summary, status = AssistantCopy.EXPIRED, notes = listOf(AssistantCopy.EXPIRED_LINE), quiet = true),
                if (newest && turn.message != null) {
                    TvAskRow.Buttons("$id.again", null, listOf(TvAskButton(AssistantCopy.ASK_AGAIN, TvAskAction(TvAskActionKind.ASK_AGAIN, id), TvAskButtonStyle.CHIP, enabled = !busy)))
                } else {
                    null
                },
            )
            PreviewStatus.APPLIED, PreviewStatus.UNDOING, PreviewStatus.UNDONE -> {
                val undone = r.status == PreviewStatus.UNDONE
                val done = if (undone) AssistantCopy.UNDO_DONE else AssistantCopy.DONE + if (PreviewCardPolicy.syncsToOthers(card.kind)) " " + AssistantCopy.DONE_SYNC else ""
                val undoOpen = r.undoUntilMs?.let { nowMs < it } == true && r.failure?.copy != FailureCopy.U1_UNDO_CHANGED
                val notes = mutableListOf(done)
                val buttons = mutableListOf<TvAskButton>()
                var spinner: String? = null
                when {
                    r.status == PreviewStatus.UNDOING -> spinner = PUTTING_BACK
                    r.status == PreviewStatus.APPLIED && undoOpen ->
                        buttons += TvAskButton(AssistantCopy.UNDO, TvAskAction(TvAskActionKind.UNDO, id), enabled = !busy)
                    r.status == PreviewStatus.APPLIED -> {
                        // DR-50: an Undo that was offered never vanishes; it says it ran out, then the manual route.
                        val offered = extras?.undoOffered == true || r.undoUntilMs != null
                        if (offered) notes += AssistantCopy.UNDO_LAPSED + "."
                        notes += PreviewCardPolicy.doneFollowUp(card.kind, undoWasOffered = offered)
                    }
                    else -> Unit
                }
                val out = mutableListOf<TvAskRow>(
                    TvAskRow.Card(
                        "$id.p",
                        card.caption,
                        summary,
                        status = if (undone) AssistantCopy.UNDONE else AssistantCopy.APPLIED,
                        busy = spinner,
                        notes = notes,
                        buttons = buttons,
                        quiet = true,
                        positive = !undone,
                    ),
                )
                if (r.status == PreviewStatus.APPLIED) r.failure?.let { out += failureCard("$id.pf", id, it, newest = false, busy = busy, compact = true) }
                out
            }
            PreviewStatus.LIVE, PreviewStatus.APPLYING, PreviewStatus.APPLY_FAILED -> {
                val applying = r.status == PreviewStatus.APPLYING
                val othersBusy = s.thread?.workingTurn != null || (s.thread?.applyingTurn != null && !applying)
                val buttons = when {
                    r.status == PreviewStatus.APPLY_FAILED ->
                        listOf(TvAskButton(TvAskCopy.RETRY, TvAskAction(TvAskActionKind.ASK_AGAIN, id), TvAskButtonStyle.PRIMARY, enabled = turn.message != null && !othersBusy, focusFirst = true))
                    card.destructive -> listOf(
                        TvAskButton(AssistantCopy.KEEP_IT, TvAskAction(TvAskActionKind.KEEP, id), enabled = !applying, focusFirst = true),
                        TvAskButton(AssistantCopy.DELETE, TvAskAction(TvAskActionKind.APPLY, id), TvAskButtonStyle.DESTRUCTIVE, enabled = !othersBusy && !applying),
                    )
                    applying -> emptyList()
                    else -> listOf(
                        TvAskButton(AssistantCopy.APPLY, TvAskAction(TvAskActionKind.APPLY, id), TvAskButtonStyle.PRIMARY, enabled = !othersBusy && card.apply != null, focusFirst = true),
                    )
                }
                val notes = when {
                    r.status == PreviewStatus.APPLY_FAILED -> emptyList()
                    card.destructive -> listOf(AssistantCopy.DESTRUCTIVE_FOOTNOTE)
                    applying -> emptyList()
                    else -> listOf(AssistantCopy.FOOTNOTE)
                }
                val out = mutableListOf<TvAskRow>()
                if (r.notice == PreviewNotice.REFRESHED_AFTER_STALE) out += TvAskRow.Words("$id.stale", AssistantCopy.STALE_BODY, title = AssistantCopy.STALE_TITLE)
                out += TvAskRow.Card(
                    "$id.p",
                    card.caption,
                    summary,
                    busy = if (applying) AssistantCopy.APPLYING else null,
                    warnings = extras?.details.orEmpty(),
                    tiles = extras?.collections?.firstOrNull()?.tabs?.map { TvAskPoster(it.title, it.coverImageUrl.takeUnless { _ -> it.coverRendersOnApply }) }.orEmpty(),
                    notes = notes,
                    buttons = buttons,
                )
                r.failure?.let { out += failureCard("$id.pf", id, it, newest = false, busy = busy, compact = true) }
                out
            }
        }
    }

    /** A §6 row as a card. Secondary actions first, the main one last and primary (the dialog order). */
    fun failureCard(key: String, turnId: String, f: AssistantFailure, newest: Boolean, busy: Boolean, compact: Boolean = false): TvAskRow.Card {
        val actions = if (compact) emptyList() else f.actions.filter { newest || it != FailureAction.RETRY }
        val buttons = if (actions.isEmpty()) {
            emptyList()
        } else {
            actions.drop(1).map { TvAskButton(TvAskCopy.action(it), TvAskAction(TvAskActionKind.FAILURE_ACTION, turnId, failure = it), enabled = !busy) } +
                TvAskButton(
                    TvAskCopy.action(actions.first()),
                    TvAskAction(TvAskActionKind.FAILURE_ACTION, turnId, failure = actions.first()),
                    if (newest && f.retry != RetryRule.Never) TvAskButtonStyle.PRIMARY else TvAskButtonStyle.SECONDARY,
                    enabled = !busy,
                    focusFirst = newest,
                )
        }
        return TvAskRow.Card(key, TvAskCopy.failureTitle(f.copy), TvAskCopy.failureBody(f.copy, f), buttons = buttons, warning = true)
    }

    /** Desktop's undo spinner line (not in AssistantCopy). */
    const val PUTTING_BACK = "Putting it back…"
}

/** `r2.episodes_left` → "Episodes left": the label is the device's, from the fact's own key (Desktop `factLabel`). */
object TvAskFacts {
    fun label(ref: String): String {
        val key = ref.split('.').lastOrNull { it.toIntOrNull() == null && !(it.length <= 3 && it.startsWith("r") && it.drop(1).toIntOrNull() != null) } ?: ref
        return key.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

/**
 * DR-12/DR-50 on a TV: the controller clears its toast after 3 s; a TV never lets a line leave by itself. The latch
 * keeps the last toast until the person's next action (or OK), and ignores the controller clearing it.
 */
class TvAskNoticeLatch {
    var notice: String? = null
        private set
    private var lastSeen: String? = null

    /** Feed every new panel state. Only a NEW toast text (non-null, changed) latches. */
    fun observe(toast: String?) {
        if (toast != null && toast != lastSeen) notice = toast
        lastSeen = toast
    }

    /** Any action by the person clears it. */
    fun clear() {
        notice = null
    }
}

/** What the views' actions call. The app's implementation is [ControllerAskTarget]; tests record. */
interface TvAskTarget {
    fun connect()
    fun close()
    fun dismissPlanNotice()
    fun backToConnect()
    fun send(text: String)
    fun chip(text: String)
    fun stop()
    fun tryAgain(turnId: String)
    fun failureAction(turnId: String, action: FailureAction)
    /** F17: leave Ask and open the TV's Tuvora sign-in. */
    fun signInToTuvora()
    fun askAgain(turnId: String)
    fun apply(turnId: String)
    fun keep(turnId: String)
    fun undo(turnId: String)
    fun openSource(url: String)
    fun newChat()
    fun showRecentChats()
    fun openChat(chatId: String)
    fun deleteChat(chatId: String)
    fun retryRecentChats()
    fun askDeleteChats()
    fun confirmDeleteChats()
    fun askDisconnect()
    fun confirmDisconnect()
    fun backToChat()
    fun showSettings()
    fun setWatchSharing(on: Boolean)
    fun openManageUsage()
    fun dismissDataNotice()
}

object TvAskDispatch {
    fun perform(a: TvAskAction, t: TvAskTarget) {
        when (a.kind) {
            TvAskActionKind.CONNECT -> t.connect()
            TvAskActionKind.CLOSE_PANEL -> t.close()
            TvAskActionKind.SIGN_IN_TO_TUVORA -> t.signInToTuvora()
            TvAskActionKind.DISMISS_PLAN_NOTICE -> t.dismissPlanNotice()
            TvAskActionKind.BACK_TO_CONNECT -> t.backToConnect()
            TvAskActionKind.SEND -> a.text?.let(t::send)
            TvAskActionKind.CHIP -> a.text?.let(t::chip)
            TvAskActionKind.STOP -> t.stop()
            TvAskActionKind.TRY_AGAIN -> a.turnId?.let(t::tryAgain)
            TvAskActionKind.FAILURE_ACTION -> {
                val id = a.turnId
                val f = a.failure
                if (id != null && f != null) t.failureAction(id, f)
            }
            TvAskActionKind.ASK_AGAIN -> a.turnId?.let(t::askAgain)
            TvAskActionKind.APPLY -> a.turnId?.let(t::apply)
            TvAskActionKind.KEEP -> a.turnId?.let(t::keep)
            TvAskActionKind.UNDO -> a.turnId?.let(t::undo)
            TvAskActionKind.SAVE_AS_COLLECTION -> t.send(a.text?.let { "Save these as a collection called $it" } ?: "Save these as a collection")
            TvAskActionKind.OPEN_SOURCE -> a.text?.let(t::openSource)
            TvAskActionKind.NEW_CHAT -> t.newChat()
            TvAskActionKind.SHOW_RECENT_CHATS -> t.showRecentChats()
            TvAskActionKind.OPEN_CHAT -> a.text?.let(t::openChat)
            TvAskActionKind.DELETE_CHAT -> a.text?.let(t::deleteChat)
            TvAskActionKind.RETRY_RECENT_CHATS -> t.retryRecentChats()
            TvAskActionKind.ASK_DELETE_CHATS -> t.askDeleteChats()
            TvAskActionKind.CONFIRM_DELETE_CHATS -> t.confirmDeleteChats()
            TvAskActionKind.ASK_DISCONNECT -> t.askDisconnect()
            TvAskActionKind.CONFIRM_DISCONNECT -> t.confirmDisconnect()
            TvAskActionKind.BACK_TO_CHAT -> t.backToChat()
            TvAskActionKind.SHOW_SETTINGS -> t.showSettings()
            TvAskActionKind.SET_WATCH_SHARING -> t.setWatchSharing(a.flag)
            TvAskActionKind.MANAGE_USAGE -> t.openManageUsage()
            TvAskActionKind.DISMISS_DATA_NOTICE -> t.dismissDataNotice()
        }
    }
}

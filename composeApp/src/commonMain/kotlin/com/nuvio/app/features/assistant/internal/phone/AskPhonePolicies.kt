package com.nuvio.app.features.assistant.internal.phone

import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.ui.ThreadScrollPolicy

/**
 * Whether this phone or tablet offers "Ask" right now (mirrors NuvioTV's `AssistantEntryPolicy`). Kids profiles have
 * no assistant (D52); a self-hosted backend has none either, because the assistant's tools and the TV pairing relay
 * exist only on Tuvora's own backend. An unknown profile (null: before one is chosen) offers nothing. Pure.
 */
internal object AskEntryPolicy {
    fun available(activeProfileIsKids: Boolean?, onTuvoraBackend: Boolean): Boolean =
        onTuvoraBackend && activeProfileIsKids == false
}

/**
 * The device's "Assistant" switch (PATTERN §7 first row, DR-55): "Off hides Ask everywhere on this device." It hides
 * entry points only. Settings › Integrations › Assistant and the Ask settings page stay reachable while Ask is
 * [AskEntryPolicy.available], so the switch can always be turned back on; the chat, its history and the ChatGPT
 * connection are kept. Pure.
 */
internal object AskVisibilityPolicy {
    /**
     * Ask's entry points (the bar item, "Ask…" items, the Search row) are drawn, and a tap on one opens the chat
     * (re-checked at the tap, so a stale bar cannot open it). Feeds `PhoneNavPolicy`'s flag.
     */
    fun inNavigation(available: Boolean, shownOnDevice: Boolean): Boolean = available && shownOnDevice

    /**
     * The way back: Settings › Integrations › Assistant opens the Ask settings page whenever Ask is available. The
     * switch is deliberately not an input: hiding Ask must never hide the place that brings it back.
     */
    fun settingsReachable(available: Boolean): Boolean = available
}

/** What the chat page of the Ask sheet shows (DR-56 F17). */
internal enum class AskChatPage {
    /** "Ask needs a Tuvora account": no composer, no connect page, nothing sent anywhere. */
    Gate,
    /** The ChatGPT connect page (first run, connecting, failed, expired). */
    Connect,
    /** The chat. */
    Chat,
}

/**
 * Owner decision A (ASK_SHEET_POLISH_DESIGN.md §4.4): a profile with no Tuvora account is still offered Ask, and the
 * sheet says so at the door, before the ChatGPT connect page and before any request. Without a Tuvora session the
 * tools cannot be reached, so a request would spend the viewer's ChatGPT plan on a question that cannot be answered.
 * Pure.
 */
internal object AskAccountGatePolicy {
    fun page(signedInToTuvora: Boolean, connection: ConnectionUi): AskChatPage = when {
        !signedInToTuvora -> AskChatPage.Gate
        connection is ConnectionUi.SignedIn -> AskChatPage.Chat
        else -> AskChatPage.Connect
    }
}

/**
 * The "New reply below" line (PATTERN §4.1): its OWN ROW between the thread and the composer, never an overlay
 * (Desktop's overlay covered the card buttons, live check 12-06b). This decides only when it shows. Pure.
 */
internal object NewReplyLinePolicy {
    sealed interface OnNewContent {
        /** Scroll to the newest content; the line stays hidden. */
        data object Follow : OnNewContent
        /** The reader scrolled up: leave them there and show the line. */
        data object ShowLine : OnNewContent
    }

    /** New content arrived (a reply, a card, a status change). [newMessage]: the person just sent something. */
    fun onNewContent(atBottom: Boolean, working: Boolean, newMessage: Boolean): OnNewContent =
        if (ThreadScrollPolicy.followNewContent(atBottom, working, newMessage)) OnNewContent.Follow else OnNewContent.ShowLine

    /** The line goes once the reader is back at the bottom (by scrolling or by tapping the line). */
    fun visibleAfterScroll(visible: Boolean, atBottom: Boolean): Boolean = visible && !atBottom
}

/** The pages of the Ask sheet on a phone. The chat is the root; everything else opens over it. */
enum class AskPage { Chat, RecentChats, Settings, ConnectTv }

/** The E2 confirm dialogs, drawn over the page they came from (K3, PATTERN §7). */
enum class AskDialog { DeleteChats, Disconnect }

/** The sheet's own navigation: which page shows and which confirm is open. Pure, so Back is tested. */
data class AskNav(val open: Boolean = false, val page: AskPage = AskPage.Chat, val dialog: AskDialog? = null) {
    fun openAt(page: AskPage = AskPage.Chat): AskNav = AskNav(open = true, page = page, dialog = null)

    fun show(page: AskPage): AskNav = copy(page = page, dialog = null)

    fun ask(dialog: AskDialog): AskNav = copy(dialog = dialog)

    fun dismissDialog(): AskNav = copy(dialog = null)

    /**
     * One step per Back (PATTERN §2.3): a confirm closes; a page returns to the chat; the chat closes the sheet. The
     * chat and its draft are kept; nothing is applied or discarded; a working turn keeps running in its deadlines.
     */
    fun back(): AskNav = when {
        dialog != null -> copy(dialog = null)
        page != AskPage.Chat -> copy(page = AskPage.Chat)
        else -> copy(open = false)
    }

    /** Swiping the sheet down or the close button: the sheet closes, and next time it opens on the chat. */
    fun close(): AskNav = AskNav(open = false)
}

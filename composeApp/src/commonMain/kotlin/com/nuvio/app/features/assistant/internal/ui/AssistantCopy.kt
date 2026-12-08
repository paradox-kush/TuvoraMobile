package com.nuvio.app.features.assistant.internal.ui

import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure

/**
 * The words of PATTERN §4.1, §5 and §6. Tone (D45, DR-49): small talk and empty states may smile; errors never do —
 * they say what happened, that nothing was changed, and what to do next. On screen the assistant is "Ask" (DR-51);
 * "Assistant" only in Settings and help text; never "Tuvora Assistant". A failure offers Retry, never "Retry" (DR-46).
 * English only for now (the Assistant is held for release; strings move to resources with the copy review).
 */
internal object AssistantCopy {
    const val PANEL_TITLE = "Ask"

    /** Screen-reader label for a pick in an answer: tapping it opens the title. */
    fun openTitle(name: String) = if (name.isBlank()) "Open title" else "Open $name"
    const val ENTRY_LABEL = "Ask"
    const val COMPOSER_PLACEHOLDER = "Ask Tuvora…"
    const val PLAN_LINE = "Using ChatGPT plan"
    const val MANAGE_USAGE = "Manage usage"
    const val LIMIT_LINE = "Limit reached"
    const val NEW_CHAT = "New chat"
    const val RECENT_CHATS = "Recent chats"
    const val CLOSE = "Close"
    const val WIDEN = "Full width"
    const val NARROW = "Side panel"
    const val SEND = "Send"
    const val STOP = "Stop"

    // Connect (§4.1 first run, §4.2 sign-in)
    const val CONNECT_TITLE = "Ask about anything you watch"
    const val CONNECT_BODY = "Tell Tuvora what you want — a collection, a tidier Home, a Live TV clean-up — and it sets it up. You check every change before it's saved."
    val CONNECT_POINTS = listOf(
        "Runs on your own ChatGPT plan. Tuvora doesn't charge for it.",
        "Needs a paid ChatGPT plan (Plus or Pro).",
        "Your request and the lists it reads go to OpenAI. Your ChatGPT sign-in stays on this computer.",
    )
    const val CONTINUE_WITH_CHATGPT = "Continue with ChatGPT"
    const val NOT_NOW = "Not now"
    const val CONNECTING_TITLE = "Finish signing in in your browser"
    const val CONNECTING_BODY = "We'll wait here. Nothing is connected until ChatGPT sends you back."
    const val CONNECTING_SLOW = "Browser didn't come back? Press Cancel, then Continue with ChatGPT to reopen the sign-in page."
    const val CANCEL = "Cancel"
    const val RETRY = "Retry"
    const val PLAN_NOTICE_TITLE = "You're using your ChatGPT plan"
    const val PLAN_NOTICE_BODY = "Requests from Tuvora count toward your ChatGPT plan's usage, the same as ChatGPT itself. You can check it any time under Manage usage."
    const val GOT_IT = "Got it"

    /** The data-use notice (§4.6, owner decision 2026-12-06): stated once at connect; connecting is the consent. */
    const val DATA_NOTICE =
        "To answer, the assistant uses the current profile's watch history, progress and collections. Only what a question " +
            "needs is sent to ChatGPT, on your plan. You can turn this off any time in Assistant settings."
    const val DATA_NOTICE_BANNER_TITLE = "The assistant now uses what you watch"
    const val SETTINGS = "Assistant settings"
    const val SETTINGS_WATCH_TITLE = "Use this profile's watch history"
    const val SETTINGS_WATCH_BODY =
        "Lets the assistant use the current profile's watch history and progress to pick and answer. Off: it never reads them."
    const val SIGNED_IN_AS = "Signed in as"
    const val DISCONNECT = "Disconnect ChatGPT"
    const val EXPIRED_TITLE = "ChatGPT signed you out"
    const val EXPIRED_BODY = "The connection on this computer expired or was removed in ChatGPT. Reconnect and you can carry on; your chats are still here."

    /**
     * [waitMinutes] is this surface's connect deadline (DR-53: phone 3, desktop and TV pairing 5,
     * `AssistantDeadlines.connectWaitMs`), so the timed-out line states the wait this device really used.
     */
    fun connectFailure(reason: ConnectFailure, waitMinutes: Long): Pair<String, String> = when (reason) {
        ConnectFailure.CANCELLED -> "Sign-in cancelled" to "You closed the ChatGPT sign-in. Nothing was connected."
        ConnectFailure.TIMED_OUT -> "Sign-in timed out" to "We stopped waiting after $waitMinutes minutes. Nothing was connected."
        ConnectFailure.NOT_ELIGIBLE -> failureTitle(FailureCopy.E1_NOT_ELIGIBLE) to failureBody(FailureCopy.E1_NOT_ELIGIBLE, null)
        ConnectFailure.PORT_IN_USE -> "A sign-in port is in use" to "The sign-in needs a local port that another app is using right now. Close other sign-ins, then press Retry. Nothing was connected."
        ConnectFailure.BROWSER_UNAVAILABLE -> "Couldn't open your browser" to "The sign-in happens in your own browser, and none opened. Nothing was connected."
        ConnectFailure.NO_SECURE_STORAGE -> "Couldn't store the sign-in safely" to "This computer's keychain didn't let us store it, and we never keep it in plain text. Nothing was connected."
        ConnectFailure.FAILED -> "Couldn't connect ChatGPT" to "ChatGPT's sign-in didn't finish on our side. Nothing was connected."
    }

    // Disconnect / Delete chats: upstream's confirm dialog (E2), the safe choice first
    const val DISCONNECT_TITLE = "Disconnect ChatGPT from this computer?"
    const val DISCONNECT_BODY = "The assistant stops working here until you connect again. Your collections, changes and chats stay."
    const val DISCONNECT_CONFIRM = "Disconnect"
    const val DISCONNECT_KEEP = "Keep connected"
    const val DELETE_CHATS = "Delete chats"
    const val DELETE_CHATS_TITLE = "Delete all chats on this computer?"
    fun deleteChatsBody(count: Int, profile: String?): String =
        "This removes $count ${if (count == 1) "chat" else "chats"}${profile?.let { " for $it" }.orEmpty()}. Changes you already applied stay."
    const val KEEP_THEM = "Keep them"
    const val NO_RECENT_CHATS = "No chats yet. They're kept on this computer only."
    const val RECENT_FAILED = "Couldn't open your earlier chats."
    const val DELETE_THIS_CHAT = "Delete this chat"
    const val BACK_TO_CHAT = "Back to chat"

    // Thread (§2.2, §3.0, §5)
    const val STOPPED = "Stopped. Nothing was changed."
    const val STOPPED_LEFT = "Stopped when you left. Nothing was changed."
    const val ASK_AGAIN = "Ask again"
    const val NOTHING_TO_DO = "Already sorted. That's how it is right now, so there's nothing to change."
    const val NO_MATCHES_TITLE = "Nothing fits all of that"
    fun noMatchesBody(criteria: List<String>) =
        "We looked for ${criteria.joinToString(" · ").ifBlank { "that" }} and no real title matched every part. Loosen one and ask again."
    const val CUT = "That's as far as it got."
    const val TRIMMED = "Earlier messages were removed to save space."
    const val NEW_REPLY_BELOW = "New reply below"
    const val IN_ASSISTANTS_WORDS = "In the assistant's words."
    const val SAVE_AS_COLLECTION = "Save as a collection"

    // Preview (§3.0.1)
    const val APPLY = "Apply"
    const val APPLYING = "Saving…"
    const val FOOTNOTE = "Nothing changes until you press Apply."
    /** DR-48: a plain confirm; Undo follows on the Done line when the server offers it. */
    const val DESTRUCTIVE_FOOTNOTE = "Nothing is deleted until you press Delete."
    const val DELETE = "Delete"
    const val KEEP_IT = "Keep it"
    const val REPLACED = "Replaced"
    const val REPLACED_LINE = "A newer preview is below."
    const val KEPT = "Kept"
    const val KEPT_LINE = "Nothing was changed."
    const val EXPIRED = "Expired"
    const val EXPIRED_LINE = "This preview is from an earlier chat and can't be applied. Ask again for a fresh one."
    const val APPLIED = "Applied"
    const val UNDONE = "Undone"
    const val DONE = "Done. It's on all your devices."
    const val DONE_SYNC = "Give the others a moment to sync."
    const val UNDO = "Undo"
    /** DR-50: after the 10-minute Undo window the button is replaced by this line; it never vanishes. */
    const val UNDO_LAPSED = "Undo is no longer available"
    /** K3 anatomy: the preview card's secondary button, and the Applied line's second button (D44). */
    const val LOOK_CLOSER = "Look closer"
    const val SEE_IT = "See it"
    /** K3 per platform: the TV composer's hand-off to the phone (D43). */
    const val USE_YOUR_PHONE = "Use your phone"
    const val NOW = "Now"

    /** "Season 2 · Episode 4 of 10", "Episode 4", or "40% watched" (all from watch_progress, never the model). */
    fun progressLine(p: com.nuvio.app.features.assistant.internal.device.ProgressAnswer): String = when {
        p.finished && p.episode == null -> "Finished"
        p.season != null && p.episode != null && p.episodesInSeason != null -> "Season ${p.season} · Episode ${p.episode} of ${p.episodesInSeason}"
        p.season != null && p.episode != null -> "Season ${p.season} · Episode ${p.episode}"
        else -> "${p.percent}% watched"
    }

    fun episodesLeft(n: Int): String = when (n) {
        0 -> "Last episode of the season"
        1 -> "1 episode left"
        else -> "$n episodes left"
    }
    const val UNDO_DONE = "Put back. As you were."
    const val STALE_TITLE = "Something changed while we were looking"
    const val STALE_BODY = "This was edited after the first preview was made — maybe on another device. Here's the fresh version. Nothing has been saved yet."
    const val COVERS_ON_APPLY = "Cover appears once saved"

    // F17 (ASK_SHEET_POLISH_DESIGN.md §4.4, owner decision A): Ask is offered without a Tuvora account and says so at the door.
    const val NEEDS_ACCOUNT_TITLE = "Ask needs a Tuvora account"
    const val NEEDS_ACCOUNT_BODY =
        "Ask works on what's saved to your Tuvora account: your collections, Home rows and playlists. This device isn't signed in to one."
    const val NEEDS_ACCOUNT_MIDCHAT_BODY =
        "You're signed out of Tuvora on this device, so Ask can't reach your collections, Home rows or playlists. " +
            "Nothing was changed; your request is still here."
    const val SIGN_IN_TO_TUVORA = "Sign in to Tuvora"

    // Connect a TV (PAIRING_CONTRACT §1, §4, §5; wording as the contract gives it)
    const val CONNECT_A_TV = "Connect a TV"
    const val PAIRING_CHECK_CODE = "Check it matches your TV"
    const val PAIRING_SENT = "Sent to your TV. You can put the phone down."
    const val PAIRING_KEY_MISMATCH = "This code doesn't match your TV. Nothing was sent."
    const val PAIRING_EXPIRED = "That code ran out. Nothing was connected."
    const val PAIRING_NEW_CODE = "New code"
    fun pairingConfirmTitle(tvName: String) = "Connect ChatGPT to $tvName?"

    fun failureTitle(copy: FailureCopy): String = when (copy) {
        FailureCopy.E1_NOT_ELIGIBLE -> "This needs a paid ChatGPT plan"
        FailureCopy.E2_USAGE_LIMIT -> "ChatGPT says you've hit your limit"
        FailureCopy.E3_UNAVAILABLE, FailureCopy.X1_REQUEST_REFUSED -> "ChatGPT isn't answering"
        FailureCopy.E4_SIGNED_OUT -> EXPIRED_TITLE
        FailureCopy.E5_OFFLINE -> "You're offline"
        FailureCopy.E6_STALLED -> "ChatGPT stopped replying"
        FailureCopy.E7_TOO_BIG -> "That request was too big"
        FailureCopy.T1_RATE_LIMITED -> "Too many requests"
        FailureCopy.T2_TUVORA_DOWN -> "Tuvora's server didn't answer"
        FailureCopy.T9_NEEDS_TUVORA_ACCOUNT -> NEEDS_ACCOUNT_TITLE
        FailureCopy.T3_PROVIDER_UNREACHABLE -> "Couldn't reach your playlist or add-on"
        FailureCopy.T4_PROVIDER_REFUSED -> "Your playlist refused the sign-in"
        FailureCopy.T5_NOT_EDITABLE -> "These collections can't be edited here"
        FailureCopy.T6_TOO_MUCH -> "That change is too big"
        FailureCopy.T7_NOT_IN_REGION -> "That service isn't listed there"
        FailureCopy.T8_TITLE_DATABASE -> "Couldn't reach the title database"
        FailureCopy.G1_SCRAMBLED -> "Couldn't show that answer"
        FailureCopy.U1_UNDO_CHANGED -> "Couldn't put it back"
    }

    fun failureBody(copy: FailureCopy, failure: AssistantFailure?): String = when (copy) {
        FailureCopy.E1_NOT_ELIGIBLE -> "Your ChatGPT account connected fine, but it's on the free plan, and OpenAI only lets paid plans (Plus or Pro) power other apps. Nothing is wrong with Tuvora or your account."
        FailureCopy.E2_USAGE_LIMIT -> "Your plan's usage for this window is used up — ChatGPT and every app on your plan share it. It usually resets within 5 hours. Your request is still here."
        FailureCopy.E3_UNAVAILABLE, FailureCopy.X1_REQUEST_REFUSED -> "OpenAI didn't answer. Nothing was changed. Press Retry in a moment."
        FailureCopy.E4_SIGNED_OUT -> "The connection on this computer expired or was removed in ChatGPT. Reconnect and you can carry on; your request is still here."
        FailureCopy.E5_OFFLINE -> "The assistant needs the internet for both ChatGPT and Tuvora. Nothing was changed."
        FailureCopy.E6_STALLED -> "We stopped waiting after 25 seconds without a reply. Nothing was changed."
        FailureCopy.E7_TOO_BIG -> "It took more steps than one request is allowed. Nothing was changed. Try asking for a smaller piece."
        FailureCopy.T1_RATE_LIMITED -> "Tuvora got a lot of requests in a short time. Nothing was changed. Retry works again in ${failure?.retryAfterSeconds ?: 30} seconds."
        FailureCopy.T2_TUVORA_DOWN -> "ChatGPT is fine; the problem is on our side. Nothing was changed."
        FailureCopy.T9_NEEDS_TUVORA_ACCOUNT -> NEEDS_ACCOUNT_MIDCHAT_BODY
        FailureCopy.T3_PROVIDER_UNREACHABLE -> "It didn't answer when we asked for its list, so there was nothing to work from. Nothing was changed."
        FailureCopy.T4_PROVIDER_REFUSED -> "It refused the sign-in details saved for it. Nothing was changed. Check the playlist in IPTV settings."
        FailureCopy.T5_NOT_EDITABLE -> "They're managed somewhere else, so nothing here can change them."
        FailureCopy.T6_TOO_MUCH -> "That's more than one change can hold. Try a smaller change."
        FailureCopy.T7_NOT_IN_REGION -> "So a tab for it would be empty there."
        FailureCopy.T8_TITLE_DATABASE -> "It didn't answer, so there were no real titles to show, and we don't show made-up ones. Nothing was changed."
        FailureCopy.G1_SCRAMBLED -> "ChatGPT replied, but not in a shape Tuvora can draw, and we don't show half an answer as if it were whole. Nothing was changed."
        FailureCopy.U1_UNDO_CHANGED -> "It changed after you applied it, or the time for Undo ran out. Nothing was changed."
    }

    fun action(action: FailureAction): String = when (action) {
        FailureAction.RETRY -> RETRY
        FailureAction.EDIT_REQUEST -> "Edit request"
        FailureAction.SEE_PLANS -> "See ChatGPT plans"
        FailureAction.DISCONNECT -> DISCONNECT
        FailureAction.MANAGE_USAGE -> MANAGE_USAGE
        FailureAction.CONTINUE_WITH_CHATGPT -> CONTINUE_WITH_CHATGPT
        FailureAction.OPEN_PLAYLIST_SETTINGS -> "Edit request"
        FailureAction.PICK_ANOTHER_COUNTRY -> "Pick another country"
        FailureAction.SIGN_IN_TO_TUVORA -> SIGN_IN_TO_TUVORA
        FailureAction.OK -> "OK"
    }
}

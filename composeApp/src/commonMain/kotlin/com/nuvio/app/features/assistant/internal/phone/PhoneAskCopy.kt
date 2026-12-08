package com.nuvio.app.features.assistant.internal.phone

import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.internal.AssistantDeadlines
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/**
 * Phone and tablet wording for Ask, where the shared [AssistantCopy] says something only true on a computer ("this
 * computer", "keychain", "in your browser") or names "the assistant" on screen (DR-51). Everything else is read from
 * [AssistantCopy] unchanged. Each line here says its source: a spec line (PATTERN / PAIRING_CONTRACT / K3), or
 * OWNER TO CONFIRM when no source gives phone words (listed in the lane hand-over `ask-phone-ui.md`).
 * English only, as the shared copy (strings move to resources with the copy review).
 */
internal object PhoneAskCopy {
    /** PATTERN §4.1 first-run rows; the last one says "this device" so it is also true on an iPad (OWNER TO CONFIRM). */
    val CONNECT_POINTS = listOf(
        AssistantCopy.CONNECT_POINTS[0],
        AssistantCopy.CONNECT_POINTS[1],
        "Your request and the lists it reads go to OpenAI. Your ChatGPT sign-in stays on this device.",
    )

    /** PATTERN §4.1 Connecting. */
    const val CONNECTING_TITLE = "Waiting for ChatGPT…"

    /** OWNER TO CONFIRM: the desktop line says "Browser didn't come back?". */
    const val CONNECTING_SLOW = "Sign-in didn't come back? Press Cancel, then Continue with ChatGPT to open it again."

    /** PATTERN §4.1 Connecting deadline (title stays the shared "Sign-in timed out"). */
    const val TIMED_OUT_BODY = "That took too long, so we stopped waiting. Nothing was connected."

    /** OWNER TO CONFIRM: the desktop line names "This computer's keychain". */
    const val NO_SECURE_STORAGE_BODY =
        "This device's secure storage didn't let us store it, and we never keep it in plain text. Nothing was connected."

    /** OWNER TO CONFIRM: "this computer" → "this device". */
    const val EXPIRED_BODY =
        "The connection on this device expired or was removed in ChatGPT. Reconnect and you can carry on; your chats are still here."

    /** PATTERN §7 (title); body OWNER TO CONFIRM: "The assistant stops…" → "Ask stops…" (DR-51). */
    const val DISCONNECT_TITLE = "Disconnect ChatGPT from this device?"
    const val DISCONNECT_BODY = "Ask stops working here until you connect again. Your collections, changes and chats stay."

    /** PATTERN §7. */
    const val DELETE_CHATS_TITLE = "Delete all chats on this device?"

    /** PATTERN §7: the safe choice of every E2 confirm is "Cancel", first. */
    const val CANCEL = "Cancel"

    /** OWNER TO CONFIRM: "this computer" → "this device". */
    const val NO_RECENT_CHATS = "No chats yet. They're kept on this device only."

    /** PATTERN §7: the Delete chats row's hint when there is nothing to delete. */
    const val NO_CHATS_TO_DELETE = "No chats to delete"

    /** OWNER TO CONFIRM: the data-use notice with "Ask" (DR-51) and the phone's settings path. */
    const val DATA_NOTICE =
        "To answer, Ask uses the current profile's watch history, progress and collections. Only what a question " +
            "needs is sent to ChatGPT, on your plan. You can turn this off any time in Settings › Assistant."
    const val DATA_NOTICE_BANNER_TITLE = "Ask now uses what you watch"

    /** OWNER TO CONFIRM: "In the assistant's words." → name who wrote it without the word "assistant" (DR-51). */
    const val IN_MODEL_WORDS = "In ChatGPT's words."

    /** DR-56 E1, owner-approved wording (OPTION_B §10 question 4): the one-time tip over the phone bar. */
    const val TIP_TITLE = "New: Ask"
    const val TIP_BODY = "Tell Tuvora what you're in the mood for. It lives in Search."

    /** F17 gate (ASK_SHEET_POLISH_DESIGN.md §4.4): the read-only ChatGPT line, shown only while ChatGPT is connected. */
    const val GATE_CHATGPT_CONNECTED = "ChatGPT: connected. It stays connected."
    const val GATE_NOTE = "Signing in takes you to Settings › Account. Your chats stay on this device."

    /** The settings page in the sheet: "Assistant" is allowed in Settings (DR-51). */
    const val SETTINGS_TITLE = "Assistant"
    const val SETTINGS_OPEN = "Assistant settings"
    /** PATTERN §7 first row (DR-51 renamed it "Assistant"; DR-55 ships it): the device-level show/hide switch. */
    const val SETTINGS_GROUP_ASSISTANT = "Assistant"
    const val SETTINGS_SHOW_TITLE = "Assistant"
    const val SETTINGS_SHOW_BODY = "Ask for changes in plain words. Off hides Ask everywhere on this device."
    const val SETTINGS_GROUP_CHATGPT = "ChatGPT"
    const val SETTINGS_GROUP_CHATS = "Chats"
    const val SETTINGS_GROUP_DATA = "What Ask uses"
    const val STATUS_CONNECTED = "Connected · Using ChatGPT plan"
    const val STATUS_NOT_CONNECTED = "Not connected"
    const val STATUS_SIGNED_OUT = "Signed out by ChatGPT"

    /** PATTERN §7 row descriptions. */
    const val DELETE_CHATS_DESCRIPTION = "Removes every chat kept for this profile on this device."
    const val RECENT_CHATS_NONE = "None"
    fun recentChatsCount(n: Int) = if (n == 1) "1 chat" else "$n chats"

    // ------------------------------------------------------------------ Connect a TV (PAIRING_CONTRACT §1, §4)

    /** PATTERN §4.5 phone side. */
    const val PAIRING_OWN_CONNECTION = "This gives the TV its own connection. It uses your ChatGPT plan."

    /** PAIRING_CONTRACT §4: what the code path may claim, and no more. */
    const val PAIRING_PRIVACY = "The connection goes straight to your TV, encrypted; Tuvora's servers only pass it along."

    /** OWNER TO CONFIRM from here to the end of this block: no source gives the list's own words. */
    const val PAIRING_LIST_TITLE = "TVs waiting to connect"
    const val PAIRING_LIST_EMPTY =
        "No TV is waiting. On the TV, open Ask and choose Connect; it shows a code, and the TV appears here."
    const val PAIRING_TYPE_CODE = "Or type the code on your TV"
    const val PAIRING_CODE_PLACEHOLDER = "4-character code"
    const val PAIRING_USE_CODE = "Use this code"
    const val PAIRING_NOT_A_CODE = "A TV code is 4 letters and numbers, like 4F7K."
    const val PAIRING_NO_SUCH_TV = "No TV on your account is showing that code. Check the TV and type it again."
    fun pairingRowCode(code: String) = "Code $code"
    const val PAIRING_LIST_FAILED_TITLE = "Couldn't check for TVs"
    const val PAIRING_LIST_FAILED_BODY = "Tuvora's server didn't answer. Nothing was sent."
    const val PAIRING_NOT_SIGNED_IN_TITLE = "Sign in to Tuvora first"
    const val PAIRING_NOT_SIGNED_IN_BODY =
        "The TV and this device need the same Tuvora account. Sign in under Settings › Account, then press Retry. Nothing was sent."
    const val PAIRING_SENDING = "Sending to your TV…"
    const val PAIRING_SEND_FAILED_TITLE = "Couldn't send it to your TV"
    const val PAIRING_SEND_FAILED_BODY = "Tuvora's server didn't take it. Nothing was connected."
    const val PAIRING_DONE = "Done"
    const val PAIRING_BACK_TO_LIST = "Back to the list"

    /** The sign-in failures of the TV path: the connect copy with "sent" where the TV is concerned. */
    fun signerFailure(reason: SignerFailure): Pair<String, String> = when (reason) {
        SignerFailure.CANCELLED -> "Sign-in cancelled" to "You closed the ChatGPT sign-in. Nothing was sent to your TV."
        SignerFailure.TIMED_OUT -> "Sign-in timed out" to TIMED_OUT_BODY
        SignerFailure.NOT_ELIGIBLE ->
            AssistantCopy.failureTitle(FailureCopy.E1_NOT_ELIGIBLE) to AssistantCopy.failureBody(FailureCopy.E1_NOT_ELIGIBLE, null)
        SignerFailure.SIGN_IN_FAILED -> "Couldn't connect ChatGPT" to "ChatGPT's sign-in didn't finish. Nothing was sent to your TV."
        SignerFailure.SEND_FAILED -> PAIRING_SEND_FAILED_TITLE to PAIRING_SEND_FAILED_BODY
        SignerFailure.NOT_SIGNED_IN -> PAIRING_NOT_SIGNED_IN_TITLE to PAIRING_NOT_SIGNED_IN_BODY
    }

    // ------------------------------------------------------------------ lookups over the shared copy

    /** The connect failure's words on a phone: the shared ones, with the computer-only lines swapped. */
    fun connectFailure(reason: ConnectFailure): Pair<String, String> {
        val shared = AssistantCopy.connectFailure(reason, AssistantDeadlines.connectWaitMs(AssistantDeadlines.ConnectSurface.PHONE) / 60_000L)
        return when (reason) {
            ConnectFailure.TIMED_OUT -> shared.first to TIMED_OUT_BODY
            ConnectFailure.NO_SECURE_STORAGE -> shared.first to NO_SECURE_STORAGE_BODY
            else -> shared
        }
    }

    /**
     * A can't-answer card's body on a phone. K3: each says that nothing was changed (E2 and E4 did not; OWNER TO
     * CONFIRM the added sentence); E4 and E5 lose "this computer" and "the assistant".
     */
    fun failureBody(copy: FailureCopy, failure: AssistantFailure?): String = when (copy) {
        FailureCopy.E2_USAGE_LIMIT ->
            "Your plan's usage for this window is used up — ChatGPT and every app on your plan share it. It usually " +
                "resets within 5 hours. Nothing was changed; your request is still here."
        FailureCopy.E4_SIGNED_OUT ->
            "The connection on this device expired or was removed in ChatGPT. Nothing was changed. Reconnect and you " +
                "can carry on; your request is still here."
        FailureCopy.E5_OFFLINE -> "Ask needs the internet for both ChatGPT and Tuvora. Nothing was changed."
        else -> AssistantCopy.failureBody(copy, failure)
    }
}

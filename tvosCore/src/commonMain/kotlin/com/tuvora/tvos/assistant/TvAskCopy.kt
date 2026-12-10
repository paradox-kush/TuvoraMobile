package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.api.AssistantFailure
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.FailureCopy
import com.nuvio.app.features.assistant.internal.chat.ConnectFailure
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy

/**
 * Apple TV's words for Ask. The shared lines come from `AssistantCopy` unchanged (it is `internal`, so Swift reads
 * them through here). Lines that only exist on a TV — the pairing screen, and "this computer" said as "this TV" —
 * are written here and NOT in `AssistantCopy.kt`.
 *
 * Every line marked OWNER-TO-CONFIRM is invented for Apple TV (no source in the kit or PATTERN); the rest are quoted
 * from kit K3 "Connect on a TV" or PAIRING_CONTRACT §5.
 */
object TvAskCopy {
    // ---------------------------------------------------------------- shared, re-exported
    const val PANEL_TITLE = AssistantCopy.PANEL_TITLE
    const val ENTRY_LABEL = AssistantCopy.ENTRY_LABEL
    const val COMPOSER_PLACEHOLDER = AssistantCopy.COMPOSER_PLACEHOLDER
    const val PLAN_LINE = AssistantCopy.PLAN_LINE
    const val MANAGE_USAGE = AssistantCopy.MANAGE_USAGE
    const val LIMIT_LINE = AssistantCopy.LIMIT_LINE
    const val NEW_CHAT = AssistantCopy.NEW_CHAT
    const val RECENT_CHATS = AssistantCopy.RECENT_CHATS
    const val CLOSE = AssistantCopy.CLOSE
    const val STOP = AssistantCopy.STOP
    const val RETRY = AssistantCopy.RETRY
    const val CANCEL = AssistantCopy.CANCEL
    const val NOT_NOW = AssistantCopy.NOT_NOW
    const val NEEDS_ACCOUNT_TITLE = AssistantCopy.NEEDS_ACCOUNT_TITLE
    const val NEEDS_ACCOUNT_BODY = AssistantCopy.NEEDS_ACCOUNT_BODY
    const val SIGN_IN_TO_TUVORA = AssistantCopy.SIGN_IN_TO_TUVORA
    const val GOT_IT = AssistantCopy.GOT_IT
    const val CONNECT_TITLE = AssistantCopy.CONNECT_TITLE
    const val CONNECT_BODY = AssistantCopy.CONNECT_BODY
    const val CONTINUE_WITH_CHATGPT = AssistantCopy.CONTINUE_WITH_CHATGPT
    const val PLAN_NOTICE_TITLE = AssistantCopy.PLAN_NOTICE_TITLE
    const val PLAN_NOTICE_BODY = AssistantCopy.PLAN_NOTICE_BODY
    const val DATA_NOTICE = AssistantCopy.DATA_NOTICE
    const val DATA_NOTICE_BANNER_TITLE = AssistantCopy.DATA_NOTICE_BANNER_TITLE
    const val SETTINGS = AssistantCopy.SETTINGS
    const val SETTINGS_WATCH_TITLE = AssistantCopy.SETTINGS_WATCH_TITLE
    const val SETTINGS_WATCH_BODY = AssistantCopy.SETTINGS_WATCH_BODY
    const val SIGNED_IN_AS = AssistantCopy.SIGNED_IN_AS
    const val DISCONNECT = AssistantCopy.DISCONNECT
    const val DISCONNECT_BODY = AssistantCopy.DISCONNECT_BODY
    const val DISCONNECT_CONFIRM = AssistantCopy.DISCONNECT_CONFIRM
    const val DISCONNECT_KEEP = AssistantCopy.DISCONNECT_KEEP
    const val DELETE_CHATS = AssistantCopy.DELETE_CHATS
    const val KEEP_THEM = AssistantCopy.KEEP_THEM
    const val RECENT_FAILED = AssistantCopy.RECENT_FAILED
    const val DELETE_THIS_CHAT = AssistantCopy.DELETE_THIS_CHAT
    const val BACK_TO_CHAT = AssistantCopy.BACK_TO_CHAT
    const val EXPIRED_TITLE = AssistantCopy.EXPIRED_TITLE
    const val NEW_REPLY_BELOW = AssistantCopy.NEW_REPLY_BELOW
    const val PAIRING_EXPIRED = AssistantCopy.PAIRING_EXPIRED
    const val PAIRING_NEW_CODE = AssistantCopy.PAIRING_NEW_CODE
    const val WIDEN = AssistantCopy.WIDEN
    const val NARROW = AssistantCopy.NARROW
    const val COMPOSER_SEND = AssistantCopy.SEND
    const val IN_ASSISTANTS_WORDS = AssistantCopy.IN_ASSISTANTS_WORDS
    const val SOURCES = "Sources"
    /** The latched notice's dismiss ("OK", the §6 OK action's word). */
    const val OK = "OK"
    const val ON = "On"
    const val OFF = "Off"

    // ---------------------------------------------------------------- "this computer" → "this TV"
    /** The third intro point; kit K3 TV intro: "Your ChatGPT sign-in stays on this device." */
    val CONNECT_POINTS: List<String> = AssistantCopy.CONNECT_POINTS.dropLast(1) +
        "Your request and the lists it reads go to OpenAI. Your ChatGPT sign-in stays on this device."
    const val DISCONNECT_TITLE = "Disconnect ChatGPT from this TV?"
    const val DELETE_CHATS_TITLE = "Delete all chats on this TV?"
    const val NO_RECENT_CHATS = "No chats yet. They're kept on this TV only."
    const val EXPIRED_BODY = "The connection on this TV expired or was removed in ChatGPT. Reconnect and you can carry on; your chats are still here."

    // ---------------------------------------------------------------- the pairing screen (kit K3 "Connect on a TV")
    const val PAIRING_TITLE = "Connect your ChatGPT plan"
    val PAIRING_STEPS = listOf(
        "Open the camera on a phone that has Tuvora.",
        "Scan this code and tap Continue with ChatGPT.",
        "Come back here. This TV connects by itself.",
    )
    fun pairingCode(code: String) = "Code: $code"

    /** "Good for 4:32" (kit). The countdown is drawn from [TvPairingUi.expiresAtMs]; this only formats it. */
    fun goodFor(secondsLeft: Long): String {
        val s = secondsLeft.coerceAtLeast(0)
        return "Good for ${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** OWNER-TO-CONFIRM: while the key is made and the relay answers (usually under a second). */
    const val PAIRING_PREPARING = "Getting a code…"

    /** OWNER-TO-CONFIRM: the phone delivered; checking the sign-in and storing it. */
    const val PAIRING_CONNECTING = "Connecting…"
    const val PAIRING_CONNECTING_BODY = "Checking the sign-in from your phone."

    /** OWNER-TO-CONFIRM: three `take` calls failed in a row (the brief asked for the smallest honest line). */
    const val PAIRING_LOST_TITLE = "Lost touch with Tuvora"
    const val PAIRING_LOST_BODY = "This TV couldn't reach Tuvora's server to check for your phone. Nothing was connected."

    /** OWNER-TO-CONFIRM: `assistant_pairing_create` refused. */
    const val PAIRING_CREATE_FAILED_TITLE = "Couldn't get a code"
    fun pairingCreateFailed(reason: TvPairingCreateRefusal): String = when (reason) {
        TvPairingCreateRefusal.NOT_SIGNED_IN -> "Sign in to Tuvora on this TV, then press Retry. Nothing was connected."
        TvPairingCreateRefusal.TOO_MANY -> "Too many codes were made in a short time. Wait a minute, then press Retry. Nothing was connected."
        TvPairingCreateRefusal.FAILED -> "Tuvora's server didn't answer. Nothing was connected."
    }

    /** OWNER-TO-CONFIRM: the QR hand-off for a link (Manage usage, See plans, a source). TVs open no browser. */
    const val QR_LINK_INSTRUCTION = "Scan to open it on your phone."

    /** OWNER-TO-CONFIRM: the More button's spoken label (the kit draws it as an icon only). */
    const val MORE = "More"

    /** The connect-failure card. A TV has no browser or port, so only these reasons can happen here. */
    fun connectFailure(reason: ConnectFailure): Pair<String, String> = when (reason) {
        // OWNER-TO-CONFIRM: "this computer's keychain" said on a TV.
        ConnectFailure.NO_SECURE_STORAGE ->
            "Couldn't store the sign-in safely" to "This TV's keychain didn't let us store it, and we never keep it in plain text. Nothing was connected."
        else -> AssistantCopy.connectFailure(reason, PAIRING_WAIT_MINUTES)
    }

    /** VoiceOver label for a pick that opens its title. */
    fun openTitle(name: String): String = AssistantCopy.openTitle(name)
    fun failureTitle(copy: FailureCopy): String = AssistantCopy.failureTitle(copy)

    /** E4 said on a TV; every other §6 body is the shared one. */
    fun failureBody(copy: FailureCopy, failure: AssistantFailure?): String =
        if (copy == FailureCopy.E4_SIGNED_OUT) {
            "The connection on this TV expired or was removed in ChatGPT. Reconnect and you can carry on; your request is still here."
        } else {
            AssistantCopy.failureBody(copy, failure)
        }

    fun action(action: FailureAction): String = AssistantCopy.action(action)

    /** DR-53: TV pairing waits 5 minutes (the code's life). */
    const val PAIRING_WAIT_MINUTES = 5L
}

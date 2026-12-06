package com.tuvora.tvos.assistant

/**
 * Whether Apple TV offers "Ask" at all (DR-47 entry 1: the sidebar). Mirrors Android TV's `AssistantEntryPolicy`
 * and adds the signed-in rule:
 *
 *  - a Kids profile gets no Ask (the assistant edits the account's data and talks to an outside model);
 *  - a self-hosted backend gets no Ask: the pairing relay and `/api/assistant/tools` exist only on Tuvora's own
 *    backend, so every request there would fail;
 *  - a TV with no Tuvora account (signed out, or a local-only guest) gets no Ask: `assistant_pairing_create` is
 *    `authenticated`-only, so the Connect screen could only ever fail. Hiding the entry replaces the error line
 *    Android TV had to invent for that case (its UX note suggested exactly this).
 */
object TvAskEntryPolicy {
    fun visible(kidsProfile: Boolean, hostedBackend: Boolean, signedInToTuvora: Boolean): Boolean =
        !kidsProfile && hostedBackend && signedInToTuvora
}

/**
 * What Menu/Back does inside the panel (K3 "Back closes the panel and returns focus"; PATTERN §2.3 "one step a
 * press"). The system keyboard and dialogs presented over the panel take their own Back first; this is the panel's.
 * A working turn is NOT stopped by Back: closing keeps the chat, and the turn runs on inside its deadlines (§2.3).
 */
enum class TvAskBack { CLOSE_QR, CLOSE_CONFIRM, BACK_TO_CHAT, LEAVE_PAIRING, CLOSE_PANEL }

object TvAskBackPolicy {
    fun onBack(qrOpen: Boolean, screen: TvAskScreen): TvAskBack = when {
        qrOpen -> TvAskBack.CLOSE_QR
        screen == TvAskScreen.CONFIRM_DELETE_CHATS || screen == TvAskScreen.CONFIRM_DISCONNECT -> TvAskBack.CLOSE_CONFIRM
        screen == TvAskScreen.RECENT_CHATS || screen == TvAskScreen.SETTINGS -> TvAskBack.BACK_TO_CHAT
        screen == TvAskScreen.PAIRING -> TvAskBack.LEAVE_PAIRING
        else -> TvAskBack.CLOSE_PANEL
    }
}

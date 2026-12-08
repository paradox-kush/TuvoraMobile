package com.nuvio.app.features.assistant.internal.ui

/** When the thread follows new content by itself. Pure (tested): never yank a reader who scrolled up. */
internal object ThreadScrollPolicy {
    /** At the bottom already, or the person just sent a message (their own message always brings them down). */
    fun followNewContent(atBottom: Boolean, working: Boolean, newMessage: Boolean): Boolean = atBottom || (working && newMessage)
}

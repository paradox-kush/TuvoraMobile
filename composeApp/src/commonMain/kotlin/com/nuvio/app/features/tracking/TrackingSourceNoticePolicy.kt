package com.nuvio.app.features.tracking

/**
 * When the Tracking page explains "X is unavailable. Using Y until it reconnects." (UX445, iPhone sim pass 12-10).
 * The built-in default source is Trakt, so every user who never connected Trakt — and every build without Trakt —
 * was told Trakt was "unavailable until it reconnects". The notice is for a source the user picked that is not
 * connected now; the untouched default falling back is not news. Pure; the page asks it.
 */
object TrackingSourceNoticePolicy {
    fun <T> showFallback(requested: T, effective: T, default: T): Boolean =
        effective != requested && requested != default
}

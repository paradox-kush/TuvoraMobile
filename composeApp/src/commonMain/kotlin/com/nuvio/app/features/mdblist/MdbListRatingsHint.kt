package com.nuvio.app.features.mdblist

/**
 * UX158 — saving an MDBList API key (or connecting an account) does not turn ratings on: the
 * separate "Enable MDBList Ratings" switch does. When credentials exist but ratings are off the
 * settings must say so, instead of looking like a saved key that silently does nothing.
 */
object MdbListRatingsHint {
    fun showsRatingsOffHint(hasCredentials: Boolean, enabled: Boolean): Boolean = hasCredentials && !enabled

    fun showsRatingsOffHint(settings: MdbListSettings): Boolean =
        showsRatingsOffHint(settings.hasCredentials, settings.enabled)

    /** Plain wording for native UIs that cannot read the shared string resource (Apple TV). */
    const val RATINGS_OFF_TEXT = "Ratings are off. Turn on Enable MDBList Ratings to show them."
}

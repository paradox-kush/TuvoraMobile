package com.nuvio.app

/**
 * Which entry point brought the process up — persisted as the run's `start_kind` so the next `app_exit` can name the
 * service or worker behind a headless kill (12-10: phone kills "Died when creating service" had no culprit). Wire
 * names are stable telemetry values. Twin of NuvioTV's StartKind (phone entry points differ).
 */
enum class StartKind(val wire: String) {
    UI("ui"),
    IPTV_REFRESH_WORKER("iptv_refresh_worker"),
    EPISODE_NOTIFICATION_WORKER("episode_notification_worker"),
    DOWNLOADS_JOB("downloads_job"),
    DOWNLOADS_WORKER("downloads_worker"),
    RECORDING_SERVICE("recording_service"),
    NOW_PLAYING_SERVICE("now_playing_service"),
    SIGN_IN_SERVICE("sign_in_service"),
}

/** Pure: whether an entry point may claim the run's `start_kind`. */
object StartKindPolicy {

    /** An entry point that arrives within this window of process start is taken to be what started it. */
    const val WINDOW_MS = 15_000L

    /**
     * Only the FIRST claimant, and only within [WINDOW_MS] of process start: a service started in a process the user
     * opened an hour ago did not start it, and a UI launch that claims first keeps the run "ui".
     */
    fun shouldRecord(existing: String?, processAgeMs: Long): Boolean =
        existing == null && processAgeMs in 0..WINDOW_MS
}

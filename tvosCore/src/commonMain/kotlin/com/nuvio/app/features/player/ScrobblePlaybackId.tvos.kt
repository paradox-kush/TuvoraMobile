package com.nuvio.app.features.player

private var lastIssuedScrobblePlaybackId = 0L

/**
 * Apple TV copy of upstream's run id (composeApp `PlayerScreenRuntimePlaybackActions.kt`, excluded here with the rest
 * of the Compose player runtime). `ExternalPlaybackProgress` stamps external-player completions with it, so a tracker
 * can collapse one playback's completions. Same rule: clock-based, never repeats within the process.
 */
internal fun nextScrobblePlaybackId(): Long {
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    lastIssuedScrobblePlaybackId =
        if (now > lastIssuedScrobblePlaybackId) now else lastIssuedScrobblePlaybackId + 1L
    return lastIssuedScrobblePlaybackId
}

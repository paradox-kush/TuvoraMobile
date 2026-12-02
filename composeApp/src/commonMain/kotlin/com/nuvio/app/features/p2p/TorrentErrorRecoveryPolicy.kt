package com.nuvio.app.features.p2p

/**
 * B296: what the player does when the torrent engine reports an error while a torrent stream is open.
 *
 * Before the first frame the error is terminal (the stream never worked). Once playback has started
 * the engine error is usually transient, so the player restarts the torrent stream once at the
 * current position instead of tearing the viewer down. A restart is only re-armed after playback
 * has made [STABLE_PROGRESS_MS] of real progress past the point it restarted at; a second error
 * before that is terminal, so a dead torrent cannot loop. Pure: no player, engine or clock.
 *
 * The automatic restart does not reset the counter ([afterAutomaticRestart]); only stable progress
 * ([onProgress]) or the viewer's own Retry ([onUserRetry]) does.
 */
internal data class TorrentRecoveryState(
    /** Automatic restarts spent since playback last made stable progress. */
    val restartsSinceStableProgress: Int = 0,
    /** Position the last automatic restart resumed at; progress is measured from here. */
    val baselinePositionMs: Long = 0L,
)

internal object TorrentErrorRecoveryPolicy {
    const val MAX_AUTOMATIC_RESTARTS: Int = 1
    const val STABLE_PROGRESS_MS: Long = 5_000L

    enum class Decision { RESTART, FAIL }

    fun decide(state: TorrentRecoveryState, hasStartedPlayback: Boolean): Decision =
        if (hasStartedPlayback && state.restartsSinceStableProgress < MAX_AUTOMATIC_RESTARTS) {
            Decision.RESTART
        } else {
            Decision.FAIL
        }

    fun afterAutomaticRestart(state: TorrentRecoveryState, resumePositionMs: Long): TorrentRecoveryState =
        TorrentRecoveryState(
            restartsSinceStableProgress = state.restartsSinceStableProgress + 1,
            baselinePositionMs = resumePositionMs.coerceAtLeast(0L),
        )

    /** Called on every playback snapshot; returns a reset state once the restart has proven itself. */
    fun onProgress(state: TorrentRecoveryState, positionMs: Long): TorrentRecoveryState =
        if (state.restartsSinceStableProgress > 0 &&
            positionMs - state.baselinePositionMs >= STABLE_PROGRESS_MS
        ) {
            TorrentRecoveryState()
        } else {
            state
        }

    fun onUserRetry(): TorrentRecoveryState = TorrentRecoveryState()
}

package com.nuvio.app.features.player

// Upstream "Are you still watching?" policy, split out of PlayerStillWatching.kt (fork, 18th sync) so the pure
// half compiles for Apple TV: tvosCore excludes the PlayerScreenRuntime half but compiles PlayerSettingsRepository,
// which reads these bounds.

const val DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD = 3
const val MIN_STILL_WATCHING_EPISODE_THRESHOLD = 2
const val MAX_STILL_WATCHING_EPISODE_THRESHOLD = 6

internal const val STILL_WATCHING_COUNTDOWN_SECONDS = 60

internal fun shouldEnterStillWatchingPrompt(
    stillWatchingEnabled: Boolean,
    autoPlayNextEpisodeEnabled: Boolean,
    nextEpisodeHasAired: Boolean,
    consecutiveAutoPlayCount: Int,
    threshold: Int,
): Boolean = stillWatchingEnabled &&
    autoPlayNextEpisodeEnabled &&
    nextEpisodeHasAired &&
    consecutiveAutoPlayCount >= threshold

internal fun nextConsecutiveAutoPlayCount(
    currentCount: Int,
    isAutoPlay: Boolean,
): Int = if (isAutoPlay) currentCount + 1 else 0

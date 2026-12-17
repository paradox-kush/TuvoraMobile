package com.nuvio.app.features.trakt

import com.nuvio.app.core.sync.AppVisibility
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow

internal const val TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS = 5 * 60_000L
internal const val TRAKT_ERROR_RETRY_INTERVAL_MS = 60_000L

internal fun shouldRunTraktRefresh(
    intent: TrackingRefreshIntent,
    lastCheckedAtEpochMs: Long?,
    nowEpochMs: Long,
    failedAtEpochMs: Long?,
    automaticIntervalMs: Long = TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS,
    errorRetryIntervalMs: Long = TRAKT_ERROR_RETRY_INTERVAL_MS,
): Boolean {
    if (intent != TrackingRefreshIntent.AUTOMATIC) return true
    if (failedAtEpochMs != null) {
        val sinceFailureMs = nowEpochMs - failedAtEpochMs
        return sinceFailureMs < 0L || sinceFailureMs >= errorRetryIntervalMs
    }
    if (lastCheckedAtEpochMs == null) return true
    val elapsedMs = nowEpochMs - lastCheckedAtEpochMs
    return elapsedMs < 0L || elapsedMs >= automaticIntervalMs
}

/**
 * The automatic refresh clock (Tuvora recurring-network rule 2: lifecycle-bound). Upstream ticked every
 * [intervalMs] for as long as the process lived, so an Android app parked in the background kept calling
 * Trakt every five minutes. Here a tick only fires while the app is in the foreground: going to the
 * background cancels the pending wait, and each return to the foreground starts a fresh interval (the
 * refresh itself still checks `last_activities` first and skips when nothing changed).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun Flow<AppVisibility>.traktAutomaticRefreshTicks(
    intervalMs: Long = TRAKT_AUTOMATIC_REFRESH_INTERVAL_MS,
): Flow<Unit> = distinctUntilChanged().flatMapLatest { visibility ->
    if (visibility != AppVisibility.Foreground) {
        emptyFlow()
    } else {
        flow {
            while (true) {
                delay(intervalMs)
                emit(Unit)
            }
        }
    }
}

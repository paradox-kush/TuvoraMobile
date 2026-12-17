package com.nuvio.app.features.tracking

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

data class TrackingScrobbleFailure(
    val providerId: TrackingProviderId,
    val cause: Throwable,
)

object TrackingScrobbleCoordinator {
    private val log = Logger.withTag("TrackingScrobble")

    suspend fun scrobble(
        profileId: Int,
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
    ): List<TrackingScrobbleFailure> {
        if (profileId != ProfileRepository.activeProfileId) return emptyList()
        TrackingProviderRegistry.ensureLoaded()
        val failures = dispatchTrackingScrobble(
            scrobblers = TrackingProviderRegistry.connectedScrobblers(),
            profileId = profileId,
            action = action,
            event = event,
        )
        failures.forEach { failure ->
            log.w(failure.cause) {
                "${failure.providerId.storageId} scrobble ${action.wireValue} failed"
            }
        }
        return failures
    }

    suspend fun scrobbleSeek(
        profileId: Int,
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
    ): List<TrackingScrobbleFailure> {
        if (profileId != ProfileRepository.activeProfileId) return emptyList()
        TrackingProviderRegistry.ensureLoaded()
        val failures = dispatchTrackingSeekScrobble(
            scrobblers = TrackingProviderRegistry.connectedScrobblers(),
            profileId = profileId,
            action = action,
            event = event,
        )
        failures.forEach { failure ->
            log.w(failure.cause) {
                "${failure.providerId.storageId} seek scrobble ${action.wireValue} failed"
            }
        }
        return failures
    }

    suspend fun preparePlayback(media: TrackingMediaReference, progressPercent: Double = 0.0) {
        TrackingProviderRegistry.ensureLoaded()
        prepareTrackingPlayback(TrackingProviderRegistry.connectedScrobblers(), media, progressPercent) { scrobbler, error ->
            log.w(error) { "${scrobbler.providerId.storageId} preparePlayback failed" }
        }
    }
}

/**
 * Upstream's pre-play step (a Simkl rewatch question may wait here before playback starts). An item that is
 * never scrobbled (a source's own item, e.g. a media server's) has nothing to prepare: asking about a rewatch
 * of it would hold the player for a tracker that never hears of the play.
 */
internal suspend fun prepareTrackingPlayback(
    scrobblers: Collection<TrackingScrobbler>,
    media: TrackingMediaReference,
    progressPercent: Double,
    onFailure: (TrackingScrobbler, Throwable) -> Unit = { _, _ -> },
) {
    if (media.isExcludedFromScrobble()) return
    for (scrobbler in scrobblers) {
        try {
            scrobbler.preparePlayback(media, progressPercent)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            onFailure(scrobbler, error)
        }
    }
}

internal suspend fun dispatchTrackingSeekScrobble(
    scrobblers: Collection<TrackingScrobbler>,
    profileId: Int,
    action: TrackingScrobbleAction,
    event: TrackingScrobbleEvent,
): List<TrackingScrobbleFailure> = dispatchTrackingScrobble(
    scrobblers = scrobblers.filter { scrobbler ->
        scrobbler.seekScrobblePolicy == TrackingSeekScrobblePolicy.STOP_AND_RESTART
    },
    profileId = profileId,
    action = action,
    event = event,
)

internal suspend fun dispatchTrackingScrobble(
    scrobblers: Collection<TrackingScrobbler>,
    profileId: Int,
    action: TrackingScrobbleAction,
    event: TrackingScrobbleEvent,
): List<TrackingScrobbleFailure> = supervisorScope {
    // A source's own items (a media server's, v1) are never scrobbled: their content id is not a public identity.
    if (event.media.isExcludedFromScrobble()) return@supervisorScope emptyList()
    scrobblers
        // A playback no session owns goes only to the trackers that keep a watching state of their
        // own: for Trakt a pause is a stop and a stop above the bar records a watch, so such an event
        // would write a viewing that never happened.
        .filter { scrobbler -> !event.sessionless || scrobbler.acceptsSessionlessScrobbles }
        .map { scrobbler ->
        async {
            try {
                scrobbler.scrobble(profileId = profileId, action = action, event = event)
                null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                TrackingScrobbleFailure(providerId = scrobbler.providerId, cause = error)
            }
        }
    }.awaitAll().filterNotNull()
}

private fun TrackingMediaReference.isExcludedFromScrobble(): Boolean {
    val catalog = catalog ?: return false
    return com.nuvio.app.core.contracts.OwnSourcePolicy.isExcludedFromTrackingScrobble(catalog.contentId) ||
        com.nuvio.app.core.contracts.OwnSourcePolicy.isExcludedFromTrackingScrobble(catalog.videoId)
}

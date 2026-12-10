package com.nuvio.app.core.sync

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.collection.CollectionSyncService
import com.nuvio.app.features.home.HomeCatalogSettingsSyncService
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktPlatformClock
import com.nuvio.app.features.trakt.TraktSettingsRepository
import com.nuvio.app.features.trakt.effectiveLibrarySourceMode
import com.nuvio.app.features.trakt.shouldUseTraktProgress
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.tracking.effectiveLibrarySourceMode
import com.nuvio.app.features.tracking.effectiveWatchProgressSource
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Cadence (activity vs full, intervals, fork layers) lives in SyncCadencePolicy; this file executes it.
private const val FOREGROUND_PULL_DELAY_MS = 2500L
/** An overdue tick waits past the foreground pull, so on resume it finds that pull recent and skips. */
private const val PERIODIC_OVERDUE_DELAY_MS = 10_000L

internal enum class ProfileSyncStep {
    Addons,
    Plugins,
    ProfileSettings,
    ProviderCredentials,
    Library,
    ActiveWatchSource,
    Collections,
    HomeCatalogSettings,
    MediaServers,
}

internal data class ProfileSyncOperations(
    val pullAddons: suspend (Int) -> Unit,
    val pullPlugins: suspend (Int) -> Unit,
    val pullProfileSettings: suspend (Int) -> Unit,
    val syncProviderCredentials: suspend (Int) -> Unit,
    val pullLibrary: suspend (Int) -> Unit,
    val refreshActiveWatchSource: suspend (Int) -> Unit,
    val pullCollections: suspend (Int) -> Unit,
    val pullHomeCatalogSettings: suspend (Int) -> Unit,
    val syncMediaServers: suspend (Int) -> Unit = {},
)

internal data class ProfileActivitySyncOperations(
    val pullLibrary: suspend (Int) -> Unit,
    val pullWatchActivity: suspend (Int) -> Unit,
)

internal data class ProfileSyncResult(
    val failedSteps: Set<ProfileSyncStep>,
    val authRefused: Boolean = false,
) {
    val succeeded: Boolean
        get() = failedSteps.isEmpty()
}

/**
 * How long to wait after [failures] consecutive failed cycles before another automatic attempt:
 * 5s, 10s, 20s, 40s, 80s, then held at 160s.
 */
internal fun syncRetryBackoffMs(failures: Int): Long {
    if (failures <= 0) return 0L
    val shift = (failures - 1).coerceAtMost(SYNC_RETRY_MAX_FAILURE_STEP - 1)
    return SYNC_RETRY_BASE_BACKOFF_MS shl shift
}

private const val SYNC_RETRY_BASE_BACKOFF_MS = 5_000L
internal const val SYNC_RETRY_MAX_FAILURE_STEP = 6

internal data class ProfilePullFreshness(
    val profileId: Int? = null,
    val completedAtEpochMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val retryNotBeforeEpochMs: Long = 0L,
) {
    fun isRecent(profileId: Int, nowEpochMs: Long, minIntervalMs: Long): Boolean =
        this.profileId == profileId && nowEpochMs - completedAtEpochMs < minIntervalMs

    /**
     * True while a failed cycle is still cooling off.
     *
     * Without this there is no throttle on failure at all: [record] only stamps freshness on
     * success — correct, since a failed pull refreshed nothing and must not look recent — so
     * [isRecent] stays false and every trigger (periodic tick, realtime invalidation, profile
     * switch) immediately runs another full cycle. That is what turned one lapsed session into ten
     * seconds of repeating 42501s rather than a single refusal.
     */
    fun isInRetryBackoff(profileId: Int, nowEpochMs: Long): Boolean =
        this.profileId == profileId && nowEpochMs < retryNotBeforeEpochMs

    fun record(
        profileId: Int,
        nowEpochMs: Long,
        result: ProfileSyncResult,
    ): ProfilePullFreshness {
        val sameProfile = this.profileId == profileId
        return if (result.succeeded) {
            ProfilePullFreshness(
                profileId = profileId,
                completedAtEpochMs = nowEpochMs,
            )
        } else {
            // An auth refusal goes straight to the longest cooldown: unlike a timeout or a 5xx, it
            // cannot resolve because we asked again. It clears when the session returns, and
            // SyncSession.canSync() already refuses to start a cycle before then.
            val failures = if (result.authRefused) {
                SYNC_RETRY_MAX_FAILURE_STEP
            } else {
                (if (sameProfile) consecutiveFailures else 0) + 1
            }
            ProfilePullFreshness(
                profileId = profileId,
                // Freshness is deliberately NOT advanced: a failed cycle refreshed nothing, so it
                // must not make the data look recent. Only the retry cooldown moves.
                completedAtEpochMs = if (sameProfile) completedAtEpochMs else 0L,
                consecutiveFailures = failures,
                retryNotBeforeEpochMs = nowEpochMs + syncRetryBackoffMs(failures),
            )
        }
    }
}

internal suspend fun runOrderedProfileSync(
    profileId: Int,
    pluginsEnabled: Boolean,
    operations: ProfileSyncOperations,
    onFailure: (ProfileSyncStep, Throwable) -> Unit = { _, _ -> },
): ProfileSyncResult {
    val failureLock = SynchronizedObject()
    val failedSteps = mutableSetOf<ProfileSyncStep>()
    // Set once the session is proven gone, so the remaining steps are abandoned rather than each
    // sending its own doomed RPC. See Throwable.isSyncAuthRefusal.
    var authRefused = false

    suspend fun runStep(
        step: ProfileSyncStep,
        operation: suspend (Int) -> Unit,
    ) {
        if (synchronized(failureLock) { authRefused }) {
            synchronized(failureLock) { failedSteps += step }
            return
        }
        try {
            operation(profileId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            synchronized(failureLock) {
                failedSteps += step
                if (error.isSyncAuthRefusal()) authRefused = true
            }
            onFailure(step, error)
        }
    }

    runStep(ProfileSyncStep.ProfileSettings, operations.pullProfileSettings)
    runStep(ProfileSyncStep.ProviderCredentials, operations.syncProviderCredentials)
    runStep(ProfileSyncStep.Addons, operations.pullAddons)
    if (pluginsEnabled) {
        runStep(ProfileSyncStep.Plugins, operations.pullPlugins)
    }

    coroutineScope {
        launch {
            runStep(ProfileSyncStep.Library, operations.pullLibrary)
        }
        launch {
            runStep(ProfileSyncStep.ActiveWatchSource, operations.refreshActiveWatchSource)
        }
        launch {
            runStep(ProfileSyncStep.Collections, operations.pullCollections)
        }
        launch {
            runStep(ProfileSyncStep.HomeCatalogSettings, operations.pullHomeCatalogSettings)
        }
        launch {
            runStep(ProfileSyncStep.MediaServers, operations.syncMediaServers)
        }
    }
    return ProfileSyncResult(
        failedSteps = synchronized(failureLock) { failedSteps.toSet() },
        authRefused = synchronized(failureLock) { authRefused },
    )
}

/**
 * Upstream's activity pull (eb8fce23b): only the domains that change minute to minute — the library and
 * watch progress/watched — and only the ones asked for. Fork: an auth refusal is reported like the ordered
 * sync's, so it earns the longest retry hold.
 */
internal suspend fun runActivityProfileSync(
    profileId: Int,
    pullLibrary: Boolean = true,
    pullWatchActivity: Boolean = true,
    operations: ProfileActivitySyncOperations,
    onFailure: (ProfileSyncStep, Throwable) -> Unit = { _, _ -> },
): ProfileSyncResult {
    val failureLock = SynchronizedObject()
    val failedSteps = mutableSetOf<ProfileSyncStep>()
    var authRefused = false

    suspend fun runStep(
        step: ProfileSyncStep,
        operation: suspend (Int) -> Unit,
    ) {
        try {
            operation(profileId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            synchronized(failureLock) {
                failedSteps += step
                if (error.isSyncAuthRefusal()) authRefused = true
            }
            onFailure(step, error)
        }
    }

    coroutineScope {
        if (pullLibrary) {
            launch {
                runStep(ProfileSyncStep.Library, operations.pullLibrary)
            }
        }
        if (pullWatchActivity) {
            launch {
                runStep(ProfileSyncStep.ActiveWatchSource, operations.pullWatchActivity)
            }
        }
    }
    return ProfileSyncResult(
        failedSteps = synchronized(failureLock) { failedSteps.toSet() },
        authRefused = synchronized(failureLock) { authRefused },
    )
}

internal enum class ProfileSyncRequestResult {
    Started,
    Coalesced,
    Replaced,
}

internal enum class ProfileSyncRequestKind {
    Activity,
    Full,
}

/**
 * One account sync in flight at a time (upstream). Same profile: a full request replaces an in-flight
 * activity pull (it covers it), an activity request coalesces into whatever is running. Another profile
 * replaces the stale request.
 */
internal class ProfileSyncRequestGate {
    private val lock = SynchronizedObject()
    private var activeProfileId: Int? = null
    private var activeKind: ProfileSyncRequestKind? = null
    private var activeJob: Job? = null

    fun launch(
        scope: CoroutineScope,
        profileId: Int,
        kind: ProfileSyncRequestKind = ProfileSyncRequestKind.Full,
        block: suspend () -> Unit,
    ): ProfileSyncRequestResult {
        lateinit var newJob: Job
        var previousJob: Job? = null
        val result = synchronized(lock) {
            val active = activeJob?.takeUnless(Job::isCompleted)
            if (active != null && activeProfileId == profileId) {
                val activeRequestKind = activeKind
                if (activeRequestKind == ProfileSyncRequestKind.Full || kind == ProfileSyncRequestKind.Activity) {
                    return ProfileSyncRequestResult.Coalesced
                }
            }

            previousJob = active
            val requestResult = if (active == null) {
                ProfileSyncRequestResult.Started
            } else {
                ProfileSyncRequestResult.Replaced
            }

            newJob = scope.launch(start = CoroutineStart.LAZY) {
                block()
            }
            activeProfileId = profileId
            activeKind = kind
            activeJob = newJob
            newJob.invokeOnCompletion {
                synchronized(lock) {
                    if (activeJob === newJob) {
                        activeJob = null
                        activeProfileId = null
                        activeKind = null
                    }
                }
            }
            requestResult
        }

        previousJob?.cancel()
        newJob.start()
        return result
    }

    fun cancel() {
        val job = synchronized(lock) {
            activeJob.also {
                activeJob = null
                activeProfileId = null
                activeKind = null
            }
        }
        job?.cancel()
    }
}

object SyncManager {
    private val log = Logger.withTag("SyncManager")
    private val syncRequestGate = ProfileSyncRequestGate()
    private val accountScopeLock = SynchronizedObject()
    private var accountScopeJob: Job = SupervisorJob()
    private var accountScope = CoroutineScope(accountScopeJob + Dispatchers.Default)
    private val pullStateLock = SynchronizedObject()
    private var foregroundPullJob: Job? = null
    private var foregroundPullProfileId: Int? = null
    private var activityPullFreshness = ProfilePullFreshness()
    private var fullPullFreshness = ProfilePullFreshness()
    private var appVisible = false
    /** When the app last went to the background (wall clock, so sleep counts as away); null = unknown. */
    private var backgroundedAtEpochMs: Long? = null
    private val periodicLoop = PeriodicSyncLoop(
        intervalMs = SyncCadencePolicy.PERIODIC_INTERVAL_MS,
        overdueDelayMs = PERIODIC_OVERDUE_DELAY_MS,
        nowMs = EpisodeReleaseDatePlatform::nowEpochMs,
    ) { profileId ->
        periodicTick(profileId)
    }

    private val profileSyncOperations = ProfileSyncOperations(
        pullAddons = { profileId -> AddonRepository.pullFromServer(profileId) },
        pullPlugins = { profileId -> PluginRepository.pullFromServer(profileId) },
        pullProfileSettings = { profileId -> ProfileSettingsSync.pull(profileId) },
        syncProviderCredentials = { profileId -> ProviderCredentialSync.syncFromRemote(profileId) },
        pullLibrary = { profileId -> LibraryRepository.pullFromServer(profileId) },
        refreshActiveWatchSource = { profileId ->
            val result = WatchProgressSourceCoordinator.refreshActiveSource(profileId = profileId, force = true)
            check(result.succeeded) {
                "Active watch source refresh was incomplete: " +
                    "progress=${result.progressRefreshed} watched=${result.watchedHistoryRefreshed}"
            }
        },
        pullCollections = { profileId -> CollectionSyncService.pullFromServer(profileId) },
        pullHomeCatalogSettings = { profileId -> HomeCatalogSettingsSyncService.pullFromServer(profileId) },
        syncMediaServers = { profileId -> MediaServerSync.syncFromRemote(profileId) },
    )

    // Upstream: the activity pull uses delta (force = false), never the full watch snapshot.
    private val profileActivitySyncOperations = ProfileActivitySyncOperations(
        pullLibrary = { profileId -> LibraryRepository.pullFromServer(profileId) },
        pullWatchActivity = { profileId ->
            val result = WatchProgressSourceCoordinator.refreshActiveSource(profileId = profileId, force = false)
            check(result.succeeded) {
                "Active watch source refresh was incomplete: " +
                    "progress=${result.progressRefreshed} watched=${result.watchedHistoryRefreshed}"
            }
        },
    )

    /** Profile entered (launch, sign-in, switch): the routine full pull, deduped for 10 s (upstream). */
    fun pullAllForProfile(profileId: Int) {
        execute(profileId, decide(SyncTrigger.ProfileEntered, profileId), reason = "requested")
    }

    /** A user action ("Sync now", a device-setup change): full pull, ignoring dedupe and backoff. */
    fun syncNow(profileId: Int) {
        execute(profileId, decide(SyncTrigger.Explicit, profileId), reason = "explicit")
    }

    internal fun cancelAccountSync() {
        SyncDeviceReporter.clearAccountState()
        syncRequestGate.cancel()
        val previousAccountJob = synchronized(accountScopeLock) {
            accountScopeJob.also {
                accountScopeJob = SupervisorJob()
                accountScope = CoroutineScope(accountScopeJob + Dispatchers.Default)
            }
        }
        previousAccountJob.cancel()
        val foregroundJob = synchronized(pullStateLock) {
            foregroundPullJob.also {
                foregroundPullJob = null
                foregroundPullProfileId = null
                activityPullFreshness = ProfilePullFreshness()
                fullPullFreshness = ProfilePullFreshness()
            }
        }
        foregroundJob?.cancel()
        stopPeriodicNuvioSyncPull()
    }

    private fun accountScopeSnapshot(): CoroutineScope = synchronized(accountScopeLock) {
        accountScope
    }

    private fun decide(trigger: SyncTrigger, profileId: Int, awayMs: Long? = null): SyncPlan {
        val sources = if (trigger == SyncTrigger.PeriodicTick) activitySources() else null
        return synchronized(pullStateLock) {
            SyncCadencePolicy.decide(
                SyncCadenceInput(
                    trigger = trigger,
                    profileId = profileId,
                    activeProfileId = ProfileRepository.activeProfileId,
                    canSync = SyncSession.canSync(),
                    nowEpochMs = EpisodeReleaseDatePlatform.nowEpochMs(),
                    activity = activityPullFreshness,
                    full = fullPullFreshness,
                    appVisible = appVisible,
                    foregroundSignal = AppForegroundMonitor.foregroundSignal,
                    awayMs = awayMs,
                    libraryIsNuvioSynced = sources?.first ?: true,
                    watchIsNuvioSynced = sources?.second ?: true,
                ),
            )
        }
    }

    /** (library is Tuvora-synced, watch progress is Tuvora-synced) for the periodic tick. */
    private fun activitySources(): Pair<Boolean, Boolean> {
        val settings = TrackingSettingsRepository.uiState.value
        val library = effectiveLibrarySourceMode(
            requestedSource = settings.librarySourceMode,
            isProviderAuthenticated = TrackingProviderRegistry::isAuthenticated,
        ) == LibrarySourceMode.LOCAL
        val watch = effectiveWatchProgressSource(
            requestedSource = settings.watchProgressSource,
            isProviderAuthenticated = TrackingProviderRegistry::isAuthenticated,
        ) == WatchProgressSource.NUVIO_SYNC
        return library to watch
    }

    private fun execute(profileId: Int, plan: SyncPlan, reason: String) {
        when (plan) {
            is SyncPlan.Skip -> log.d { "Sync skipped profile=$profileId reason=$reason skip=${plan.reason}" }
            SyncPlan.Full -> startFullProfilePull(profileId = profileId, reason = reason)
            is SyncPlan.Activity -> startActivityProfilePull(profileId = profileId, reason = reason, plan = plan)
        }
    }

    /**
     * App came to the front (upstream: an activity pull after 2.5 s, at most every 2 min), or, with
     * [force], an activity pull now that ignores recency and backoff.
     */
    fun requestForegroundPull(profileId: Int, force: Boolean = false) {
        // Keeps account_devices.last_seen fresh for an app that stays open (at most every 15 min, see
        // DeviceReportPolicy), and retries a report skipped at launch for lack of a token.
        SyncDeviceReporter.reportIfDue()
        val trigger = if (force) SyncTrigger.ForcedActivity else SyncTrigger.Foreground
        // Time away is captured now (and carried through the delay): the policy weighs a Desktop
        // window-focus gain by it.
        val awayMs = synchronized(pullStateLock) {
            backgroundedAtEpochMs?.let { EpisodeReleaseDatePlatform.nowEpochMs() - it }
                .also { backgroundedAtEpochMs = null }
        }
        scheduleActivityPull(
            profileId,
            trigger,
            delayMs = if (force) 0L else FOREGROUND_PULL_DELAY_MS,
            reason = "foreground",
            awayMs = awayMs,
        )
    }

    /** Connectivity came back after a drop: an activity pull + catch-up, not held by a network backoff. */
    fun requestReconnectPull(profileId: Int) {
        scheduleActivityPull(profileId, SyncTrigger.NetworkRestored, delayMs = 0L, reason = "reconnect")
    }

    private fun scheduleActivityPull(
        profileId: Int,
        trigger: SyncTrigger,
        delayMs: Long,
        reason: String,
        awayMs: Long? = null,
    ) {
        val firstPlan = decide(trigger, profileId, awayMs)
        if (firstPlan is SyncPlan.Skip) {
            log.d { "Sync skipped profile=$profileId reason=$reason skip=${firstPlan.reason}" }
            return
        }
        val force = trigger != SyncTrigger.Foreground
        lateinit var requestJob: Job
        var previousJob: Job? = null
        synchronized(pullStateLock) {
            if (
                !force &&
                foregroundPullJob?.isCompleted == false &&
                foregroundPullProfileId == profileId
            ) {
                return
            }

            previousJob = foregroundPullJob
            requestJob = accountScopeSnapshot().launch(start = CoroutineStart.LAZY) {
                try {
                    if (delayMs > 0) delay(delayMs)
                    // Re-decided after the delay: a full pull may have landed meanwhile.
                    execute(profileId, decide(trigger, profileId, awayMs), reason)
                } finally {
                    synchronized(pullStateLock) {
                        if (foregroundPullJob === requestJob) {
                            foregroundPullJob = null
                            foregroundPullProfileId = null
                        }
                    }
                }
            }
            foregroundPullProfileId = profileId
            foregroundPullJob = requestJob
        }
        previousJob?.cancel()
        requestJob.start()
    }

    private fun recordActivity(profileId: Int, result: ProfileSyncResult) = synchronized(pullStateLock) {
        activityPullFreshness = activityPullFreshness.record(
            profileId = profileId,
            nowEpochMs = EpisodeReleaseDatePlatform.nowEpochMs(),
            result = result,
        )
    }

    private fun recordFull(profileId: Int, result: ProfileSyncResult) = synchronized(pullStateLock) {
        val now = EpisodeReleaseDatePlatform.nowEpochMs()
        fullPullFreshness = fullPullFreshness.record(profileId = profileId, nowEpochMs = now, result = result)
        // A successful full pull also covers the activity domains (upstream stamps both).
        if (result.succeeded) {
            activityPullFreshness = activityPullFreshness.record(profileId = profileId, nowEpochMs = now, result = result)
        }
    }

    private suspend fun runCatchUp(profileId: Int, reason: String): CatchUpOutcome =
        try {
            SurfaceCatchUp.run(profileId, reason)
            CatchUpOutcome.Ran
        } catch (error: CancellationException) {
            throw error
        } catch (error: SurfaceVersionsUnavailableException) {
            CatchUpOutcome.VersionsUnavailable
        } catch (error: Throwable) {
            // The vector was read; failed surfaces stay unseen and the next catch-up retries them.
            log.w(error) { "Catch-up incomplete profile=$profileId reason=$reason" }
            CatchUpOutcome.Ran
        }

    private fun startFullProfilePull(
        profileId: Int,
        reason: String,
    ) {
        if (!SyncSession.canSync()) return
        if (ProfileRepository.activeProfileId != profileId) return

        // Piggy-backs on the sync we were going to do anyway; DeviceReportPolicy makes repeats no-ops.
        SyncDeviceReporter.reportIfDue()

        val result = syncRequestGate.launch(
            scope = accountScopeSnapshot(),
            profileId = profileId,
            kind = ProfileSyncRequestKind.Full,
        ) {
            // Re-checked inside the gate: the session can lapse between request and launch.
            if (!SyncSession.canSync()) return@launch
            if (ProfileRepository.activeProfileId != profileId) return@launch

            log.i { "Full profile sync started profile=$profileId reason=$reason" }
            // B03: read the version vector BEFORE pulling, so an edit landing mid-sync stays unseen.
            val versionsBefore = SurfaceCatchUp.fetch(profileId)
            WatchProgressSourceCoordinator.pauseAutomaticTransitions()
            val syncResult = try {
                runOrderedProfileSync(
                    profileId = profileId,
                    pluginsEnabled = AppFeaturePolicy.pluginsEnabled,
                    operations = profileSyncOperations,
                    onFailure = { step, error ->
                        log.e(error) { "Full profile sync step failed profile=$profileId step=$step" }
                    },
                )
            } finally {
                WatchProgressSourceCoordinator.resumeAutomaticTransitions()
            }
            recordFull(profileId, syncResult)
            if (!syncResult.succeeded) {
                log.w {
                    "Full profile sync incomplete profile=$profileId reason=$reason " +
                        "failedSteps=${syncResult.failedSteps}"
                }
            } else if (versionsBefore != null) {
                // Everything the ordered pipeline pulls is now current (fork participants are marked
                // by the catch-up that pulls them).
                SurfaceCatchUp.markPulled(versionsBefore.filter { it.surface in namedSurfaces })
            }
            // Now that the pull half is done, flush anything written while signed out. Order
            // matters: the merge that just ran preserves locally-dirty keys, so nothing sent here
            // can be clobbered by what was pulled, and whatever the server already had has been
            // acknowledged out of the dirty sets. Before this existed a scrobble that failed to
            // push stayed dirty forever with nothing to retry it.
            WatchProgressRepository.pushPendingToServer(profileId)
            WatchedRepository.pushPendingToServer(profileId)

            // Fork surfaces register themselves as SyncParticipants (upstream's
            // ProfileSyncOperations doesn't know about them).
            com.nuvio.app.core.contracts.SyncParticipantRegistry.all.forEach { participant ->
                accountScopeSnapshot().launch {
                    runCatching { participant.pullFromServer(profileId) }
                        .onFailure { log.e(it) { "fork sync pull failed: ${participant.name}" } }
                }
            }
            log.i { "Full profile sync completed profile=$profileId reason=$reason" }
        }

        when (result) {
            ProfileSyncRequestResult.Started -> Unit
            ProfileSyncRequestResult.Coalesced -> {
                log.d { "Full profile sync coalesced profile=$profileId reason=$reason" }
            }
            ProfileSyncRequestResult.Replaced -> {
                log.d { "Full profile sync replaced stale profile request with profile=$profileId reason=$reason" }
            }
        }
    }

    private fun startActivityProfilePull(
        profileId: Int,
        reason: String,
        plan: SyncPlan.Activity,
    ) {
        if (!SyncSession.canSync()) return
        if (ProfileRepository.activeProfileId != profileId) return

        val result = syncRequestGate.launch(
            scope = accountScopeSnapshot(),
            profileId = profileId,
            kind = ProfileSyncRequestKind.Activity,
        ) {
            if (!SyncSession.canSync()) return@launch
            if (ProfileRepository.activeProfileId != profileId) return@launch

            if (plan.catchUp) {
                // B03: what else advanced while we were away (addons, settings, collections, IPTV...),
                // one < 1 KB read, pulls only what moved.
                val outcome = runCatchUp(profileId, reason)
                val fallback = synchronized(pullStateLock) {
                    SyncCadencePolicy.fallbackAfterCatchUp(
                        outcome = outcome,
                        profileId = profileId,
                        full = fullPullFreshness,
                        nowEpochMs = EpisodeReleaseDatePlatform.nowEpochMs(),
                    )
                }
                if (fallback) {
                    log.i { "Version vector unavailable; full pull instead profile=$profileId reason=$reason" }
                    // The full request replaces this activity job in the gate (it covers it).
                    startFullProfilePull(profileId = profileId, reason = "$reason-fallback")
                    return@launch
                }
            }

            log.i {
                "Activity sync started profile=$profileId reason=$reason " +
                    "library=${plan.pullLibrary} watch=${plan.pullWatchActivity}"
            }
            val syncResult = runActivityProfileSync(
                profileId = profileId,
                pullLibrary = plan.pullLibrary,
                pullWatchActivity = plan.pullWatchActivity,
                operations = profileActivitySyncOperations,
                onFailure = { step, error ->
                    log.e(error) { "Activity sync step failed profile=$profileId step=$step" }
                },
            )
            recordActivity(profileId, syncResult)
            if (!syncResult.succeeded) {
                log.w {
                    "Activity sync incomplete profile=$profileId reason=$reason failedSteps=${syncResult.failedSteps}"
                }
            } else if (plan.pullWatchActivity) {
                // Fork (lost-writes, B79): the replay path for a scrobble whose push failed or was gated.
                // Free when nothing is dirty; runs after the pull for the same reason as in the full sync.
                WatchProgressRepository.pushPendingToServer(profileId)
                WatchedRepository.pushPendingToServer(profileId)
            }
            log.i { "Activity sync completed profile=$profileId reason=$reason" }
        }

        if (result == ProfileSyncRequestResult.Coalesced) {
            log.d { "Activity sync coalesced profile=$profileId reason=$reason" }
        }
    }

    /** App in front: start the one periodic activity loop for [profileId] (idempotent). */
    fun startPeriodicNuvioSyncPull(profileId: Int) {
        // Lifecycle gate, not a session gate: see SyncSession.hasAccount.
        if (!SyncSession.hasAccount()) {
            stopPeriodicNuvioSyncPull()
            return
        }
        synchronized(pullStateLock) { appVisible = true }
        periodicLoop.start(accountScopeSnapshot(), profileId)
    }

    /** App backgrounded, signed out or disposed: no loop runs, and a racing tick skips. */
    fun stopPeriodicNuvioSyncPull() {
        synchronized(pullStateLock) {
            if (appVisible) backgroundedAtEpochMs = EpisodeReleaseDatePlatform.nowEpochMs()
            appVisible = false
        }
        periodicLoop.stop()
    }

    private suspend fun periodicTick(profileId: Int) {
        TrackingProviderRegistry.ensureLoaded()
        TrackingSettingsRepository.ensureLoaded()
        execute(profileId, decide(SyncTrigger.PeriodicTick, profileId), reason = "periodic")
    }

    fun requestRealtimeSurfacePull(profileId: Int, surface: String) {
        if (!SyncSession.canSync()) return

        accountScopeSnapshot().launch {
            log.i { "requestRealtimeSurfacePull($profileId, $surface)" }
            pullSurface(profileId, surface)
        }
    }

    /** Surfaces [pullSurface] knows by name (fork surfaces come from their SyncParticipants). */
    internal val namedSurfaces: Set<String> = setOf(
        "addons", "plugins", "library", "watch_progress", "watched_items", "profile_settings",
        "collections", "home_catalog_settings", "profiles", "provider_credentials", "media_servers", "device_preferences", "device_sources",
    )

    /** Every surface this client can pull (B03: what a version-vector catch-up may plan). */
    internal fun pullableSurfaces(): Set<String> =
        namedSurfaces + com.nuvio.app.core.contracts.SyncParticipantRegistry.all.flatMap { it.realtimeSurfaces }

    /**
     * Pulls one sync surface for [profileId] — the shared dispatcher of a Realtime invalidation and of
     * the B03 version-vector catch-up. True when the pull ran without an error (an unknown surface
     * counts as done: nothing to pull).
     */
    internal suspend fun pullSurface(profileId: Int, surface: String): Boolean {
        suspend fun attempt(what: String, block: suspend () -> Unit): Boolean =
            runCatching { block() }
                .onFailure { log.e(it) { "Realtime $what pull failed" } }
                .isSuccess
        return when (surface) {
            "device_preferences" -> attempt("device preferences") { com.nuvio.app.core.sources.DeviceSources.engine().refresh(profileId,false) }
            "device_sources" -> attempt("device sources") { com.nuvio.app.core.sources.DeviceSources.engine().refresh(profileId,true) }
            "addons" -> attempt("addons") { AddonRepository.pullFromServer(profileId) }
            "plugins" -> if (AppFeaturePolicy.pluginsEnabled) attempt("plugins") { PluginRepository.pullFromServer(profileId) } else true
            "library" -> attempt("library") { LibraryRepository.pullFromServer(profileId) }
            "watch_progress", "watched_items" -> attempt("active watch source") {
                WatchProgressSourceCoordinator.refreshActiveSource(profileId = profileId, force = false)
            }
            "profile_settings" -> attempt("profile settings") { ProfileSettingsSync.pull(profileId) }
            // B03: the website's Integrations tab writes credentials and emits this surface; it used
            // to be ignored here (only a full foreground sync picked it up).
            "provider_credentials" -> attempt("provider credentials") { ProviderCredentialSync.syncFromRemote(profileId) }
            "collections" -> attempt("collections") { CollectionSyncService.pullFromServer(profileId) }
            "home_catalog_settings" -> attempt("home catalog settings") { HomeCatalogSettingsSyncService.pullFromServer(profileId) }
            "profiles" -> attempt("profiles") { ProfileRepository.pullProfiles() }
            // Backend emits this when sync_push_media_servers lands from another device.
            "media_servers" -> attempt("media servers") { MediaServerSync.syncFromRemote(profileId) }
            else -> {
                // Fork surfaces (the IPTV overlay, IPTV playlists, Radar) are routed to the
                // SyncParticipant that declares them — this file never names a fork feature.
                val participants = com.nuvio.app.core.contracts.SyncParticipantRegistry
                    .participantsForRealtimeSurface(surface)
                if (participants.isEmpty()) log.d { "Ignoring unknown realtime surface=$surface" }
                participants.map { participant -> attempt(participant.name) { participant.pullFromServer(profileId) } }
                    .all { it }
            }
        }
    }
}

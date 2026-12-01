package com.nuvio.app.core.sync

/**
 * When the account sync runs, and how much it pulls. Pure: [SyncManager] feeds it the trigger and its
 * freshness state and executes the plan, so the cadence is tested without the network.
 *
 * Upstream's design (eb8fce23b, ecae8ac3c): a FULL pull (every surface) runs only when a profile is
 * entered (launch, sign-in, profile switch) or on an explicit request; foreground and the periodic tick
 * run an ACTIVITY pull (library + watch progress/watched) only. Tuvora layers on top, each for a named
 * reason:
 *  - session gate ([SyncSession.canSync], own backend): no session = no request (42501 noise, B03 notes);
 *  - retry backoff ([ProfilePullFreshness.record]): a failing backend is not hammered by every trigger;
 *  - foreground catch-up (B03): Realtime is a hint with no replay, so a resume reads the < 1 KB surface
 *    version vector and pulls only what advanced. That is how a web edit to addons, settings or
 *    collections still arrives when the app missed its invalidation while asleep;
 *  - full-pull fallback (B03): a backend that cannot answer the version vector gets the pre-WP4
 *    guarantee instead, a full pull on foreground at most every [FULL_FALLBACK_INTERVAL_MS];
 *  - periodic tick skips when the slate is idle or an activity pull just ran (egress rule: no request
 *    when nothing is due);
 *  - honest foreground signals: a phone/Apple TV resume is a real return to the app, but a Desktop
 *    window-focus gain is not on its own (owner decision 2026-12-01). It counts only after the window was
 *    away for [WINDOW_FOCUS_MIN_AWAY_MS] (which also covers a screen unlock or wake, where the OS takes
 *    focus away); quick window switches rely on the 15-min tick and Realtime.
 */
internal object SyncCadencePolicy {
    /** Upstream: a foreground activity pull at most this often. */
    const val ACTIVITY_MIN_INTERVAL_MS: Long = 2 * 60_000L

    /** Upstream: duplicate full pulls (launch + profile-entry fan-out) inside this window are dropped. */
    const val FULL_DEDUPE_INTERVAL_MS: Long = 10_000L

    /** Upstream: the foreground-only periodic activity tick (the fork ran 4 min). */
    const val PERIODIC_INTERVAL_MS: Long = 15 * 60_000L

    /** Owner: a Desktop window-focus gain is a foreground only after the window was away this long. */
    const val WINDOW_FOCUS_MIN_AWAY_MS: Long = 5 * 60_000L

    /** Fork: the B03 fallback full pull when the version vector is unavailable (the old fork cadence). */
    const val FULL_FALLBACK_INTERVAL_MS: Long = 30 * 60_000L

    fun decide(input: SyncCadenceInput): SyncPlan {
        if (!input.canSync) return SyncPlan.Skip(SyncSkipReason.NoSession)
        if (input.profileId != input.activeProfileId) return SyncPlan.Skip(SyncSkipReason.InactiveProfile)

        return when (input.trigger) {
            SyncTrigger.Explicit -> SyncPlan.Full

            SyncTrigger.ProfileEntered ->
                if (input.full.isRecent(input.profileId, input.nowEpochMs, FULL_DEDUPE_INTERVAL_MS)) {
                    SyncPlan.Skip(SyncSkipReason.RecentlyPulled)
                } else {
                    SyncPlan.Full
                }

            // A reconnect is exactly what a network-failure backoff was waiting for, so it skips the hold
            // (an auth refusal is still stopped above by canSync). Before, the hold swallowed the reconnect
            // pull and the caller cleared its pending flag, leaving nothing due until the next tick.
            SyncTrigger.NetworkRestored ->
                if (input.activityIsRecent()) {
                    SyncPlan.Skip(SyncSkipReason.RecentlyPulled)
                } else {
                    SyncPlan.Activity(pullLibrary = true, pullWatchActivity = true, catchUp = true)
                }

            SyncTrigger.ForcedActivity -> SyncPlan.Activity(pullLibrary = true, pullWatchActivity = true, catchUp = true)

            SyncTrigger.Foreground -> when {
                input.isBriefWindowSwitch() -> SyncPlan.Skip(SyncSkipReason.BriefWindowSwitch)
                input.isInRetryBackoff() -> SyncPlan.Skip(SyncSkipReason.RetryBackoff)
                input.activityIsRecent() -> SyncPlan.Skip(SyncSkipReason.RecentlyPulled)
                else -> SyncPlan.Activity(pullLibrary = true, pullWatchActivity = true, catchUp = true)
            }

            SyncTrigger.PeriodicTick -> when {
                !input.appVisible -> SyncPlan.Skip(SyncSkipReason.Backgrounded)
                !input.libraryIsNuvioSynced && !input.watchIsNuvioSynced -> SyncPlan.Skip(SyncSkipReason.IdleSlate)
                input.isInRetryBackoff() -> SyncPlan.Skip(SyncSkipReason.RetryBackoff)
                input.activityIsRecent() -> SyncPlan.Skip(SyncSkipReason.RecentlyPulled)
                // The tick carries only the activity subset this account actually syncs through Tuvora:
                // never settings, addons or collections (those ride Realtime + catch-up).
                else -> SyncPlan.Activity(
                    pullLibrary = input.libraryIsNuvioSynced,
                    pullWatchActivity = input.watchIsNuvioSynced,
                    catchUp = false,
                )
            }
        }
    }

    /**
     * After a foreground catch-up could not read the version vector: a full pull, unless one completed
     * within [FULL_FALLBACK_INTERVAL_MS]. A catch-up whose vector was read (even if a surface pull failed
     * and stays unseen for the next one) never escalates.
     */
    fun fallbackAfterCatchUp(
        outcome: CatchUpOutcome,
        profileId: Int,
        full: ProfilePullFreshness,
        nowEpochMs: Long,
    ): Boolean = outcome == CatchUpOutcome.VersionsUnavailable &&
        !full.isRecent(profileId, nowEpochMs, FULL_FALLBACK_INTERVAL_MS)

    /** A window-focus gain with no proof the user was away long enough (unknown = launch, already pulled). */
    private fun SyncCadenceInput.isBriefWindowSwitch(): Boolean =
        foregroundSignal == ForegroundSignal.WindowFocus &&
            (awayMs == null || awayMs < WINDOW_FOCUS_MIN_AWAY_MS)

    private fun SyncCadenceInput.activityIsRecent(): Boolean =
        activity.isRecent(profileId, nowEpochMs, ACTIVITY_MIN_INTERVAL_MS) ||
            full.isRecent(profileId, nowEpochMs, ACTIVITY_MIN_INTERVAL_MS)

    private fun SyncCadenceInput.isInRetryBackoff(): Boolean =
        activity.isInRetryBackoff(profileId, nowEpochMs) || full.isInRetryBackoff(profileId, nowEpochMs)
}

internal enum class SyncTrigger {
    /** Launch, sign-in or profile switch: the one routine full pull. */
    ProfileEntered,

    /** A user action ("Sync now", a device-setup change): full, ignoring dedupe and backoff. */
    Explicit,

    /** App came to the front. */
    Foreground,

    /** Connectivity came back after a drop. */
    NetworkRestored,

    /** `requestForegroundPull(force = true)`: an activity pull now, ignoring recency and backoff. */
    ForcedActivity,

    /** The foreground-only periodic loop. */
    PeriodicTick,
}

internal data class SyncCadenceInput(
    val trigger: SyncTrigger,
    val profileId: Int,
    val activeProfileId: Int,
    val canSync: Boolean,
    val nowEpochMs: Long,
    val activity: ProfilePullFreshness = ProfilePullFreshness(),
    val full: ProfilePullFreshness = ProfilePullFreshness(),
    /** Whether the app is in front (only the periodic tick consults it; the other triggers imply it). */
    val appVisible: Boolean = true,
    /** What kind of "came to the front" the platform reports (only [SyncTrigger.Foreground] consults it). */
    val foregroundSignal: ForegroundSignal = ForegroundSignal.AppResumed,
    /** How long the app was in the background before this foreground; null = unknown (e.g. launch). */
    val awayMs: Long? = null,
    /** Effective library source is Tuvora's own synced library (not Trakt/Simkl only). Periodic only. */
    val libraryIsNuvioSynced: Boolean = true,
    /** Effective watch-progress source is Tuvora sync. Periodic only. */
    val watchIsNuvioSynced: Boolean = true,
)

/**
 * The platform's foreground signal, neutral of OS: each platform states which one it emits
 * ([AppForegroundMonitor.foregroundSignal]); none fakes the other.
 */
internal enum class ForegroundSignal {
    /** The OS resumed the app (Android ON_START, iOS/tvOS didBecomeActive). A real return. */
    AppResumed,

    /** A window gained focus (Desktop). Also fires on every alt-tab, so it is weighed by time away. */
    WindowFocus,
}

internal sealed interface SyncPlan {
    data class Skip(val reason: SyncSkipReason) : SyncPlan

    data object Full : SyncPlan

    data class Activity(
        val pullLibrary: Boolean,
        val pullWatchActivity: Boolean,
        /** Read the surface version vector first and pull whatever else advanced (B03). */
        val catchUp: Boolean,
    ) : SyncPlan
}

internal enum class SyncSkipReason {
    NoSession,
    InactiveProfile,
    Backgrounded,
    BriefWindowSwitch,
    IdleSlate,
    RetryBackoff,
    RecentlyPulled,
}

internal enum class CatchUpOutcome {
    /** The vector was read; whatever advanced was pulled (or is left unseen for the next run). */
    Ran,

    /** The vector could not be read (no RPC on this backend, or the call failed). */
    VersionsUnavailable,
}

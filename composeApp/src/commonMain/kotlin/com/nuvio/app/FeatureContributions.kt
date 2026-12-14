package com.nuvio.app

import com.nuvio.app.features.trakt.toTrackerSignIn
import com.nuvio.app.features.trakt.toTraktAuthState
import io.github.jan.supabase.postgrest.postgrest
import com.nuvio.app.core.network.hasSameConnectionIdentity
import com.nuvio.app.core.auth.isLocalOnly
import com.nuvio.app.core.contracts.DayTwoGuideAccess
import com.nuvio.app.features.iptv.XtreamDayTwoGuide
import com.nuvio.app.features.notifications.DayTwoNudge
import com.nuvio.app.core.db.DbOpenRecoveryAccess
import com.nuvio.app.core.db.DbSlowOpAccess
import com.nuvio.app.core.diag.installLogRedaction
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.core.telemetry.api.TelemetryStartup
import com.nuvio.app.core.telemetry.internal.FirstRunInstallSignals
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.iptv.XtreamAccountStorage
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.watched.WatchedStorage
import com.nuvio.app.features.watchprogress.WatchProgressStorage
import com.nuvio.app.core.contracts.IptvCatalogAccess
import com.nuvio.app.core.contracts.IptvSubtitleIdAccess
import com.nuvio.app.core.contracts.LivePlaybackAccess
import com.nuvio.app.core.contracts.LiveRecentsAccess
import com.nuvio.app.core.contracts.LocalStateCleanerRegistry
import com.nuvio.app.core.contracts.MemoryPortAccess
import com.nuvio.app.core.contracts.PlaybackGateAccess
import com.nuvio.app.core.contracts.PlaybackContextAccess
import com.nuvio.app.core.contracts.PlaybackContextStack
import com.nuvio.app.core.contracts.ProfileChangeParticipants
import com.nuvio.app.core.contracts.RecTrackingAccess
import com.nuvio.app.core.contracts.SyncParticipantRegistry
import com.nuvio.app.core.memory.MemoryPortImpl
import com.nuvio.app.core.rec.RecLocalStateCleaner
import com.nuvio.app.core.rec.RecPlaybackReporterImpl
import com.nuvio.app.core.rec.RecSettingsImpl
import com.nuvio.app.features.iptv.IptvPlaybackGateAdapter
import com.nuvio.app.features.iptv.DeviceSetupClaimCoordinator
import com.nuvio.app.features.iptv.IptvProfileChange
import com.nuvio.app.features.iptv.XtreamAccountsCleaner
import com.nuvio.app.features.iptv.XtreamLivePlaybackProvider
import com.nuvio.app.features.iptv.XtreamLiveRecentsProvider
import com.nuvio.app.features.iptv.XtreamRecentsCleaner
import com.nuvio.app.features.iptv.IptvSourceRegistrations
import com.nuvio.app.features.iptv.XtreamRepository
import com.nuvio.app.features.iptv.XtreamSubtitleIdResolver
import com.nuvio.app.features.iptv.XtreamSyncParticipant
import com.nuvio.app.features.iptv.overlay.IptvOverlaySyncParticipant
import com.nuvio.app.features.radar.RadarProfileChange
import com.nuvio.app.features.radar.RadarSyncParticipant
import com.nuvio.app.features.calendar.api.CalendarAccounts
import com.nuvio.app.features.calendar.api.CalendarFeature
import com.nuvio.app.features.calendar.api.CalendarFollowItem
import com.nuvio.app.features.calendar.api.CalendarFollowOrigin
import com.nuvio.app.features.calendar.api.CalendarFollowType
import com.nuvio.app.features.calendar.api.CalendarFollowedRead
import com.nuvio.app.features.calendar.api.CalendarFollowedSources
import com.nuvio.app.features.calendar.api.CalendarWatchedEpisode
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktConfig
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Process-init registration of the fork's LOGIC ports: data, sync, playback and memory — nothing that
 * renders. Split out of [registerFeatureContributions] (FeatureWiring.kt) so the Apple TV build
 * (NuvioMobile :tvosCore), which cannot compile the Compose UI slots, registers exactly the same list
 * from its own composition root (TvAppGraph). Part of the composition root: the second file the
 * architecture test allows to name fork implementations. Add a new logic port HERE, not in
 * FeatureWiring.kt, or Apple TV will run without it.
 */
fun registerLogicFeatureContributions() {
    // B116: first, so every later log line (all Kermit loggers share this config) is redacted.
    installLogRedaction()
    // Telemetry v2: publish the service the platform started first (crash handler up before DI) as the app's port.
    TelemetryStartup.registerPort()
    // B302: a slow SQLite operation (store name, duration, whether the caller was on Main). No SQL, ids or hosts.
    DbSlowOpAccess.register { store, durationMs, callerOnMain ->
        TelemetryAccess.emit("db_slow_op", mapOf("store" to store, "duration_ms" to durationMs, "caller_on_main" to callerOnMain))
    }
    // TUVORA-DESKTOP-4: a cache database that would not open was reset or moved to memory instead of crashing the app.
    // Store name, outcome (reset_ok | memory_fallback) and the SQLite result code only: never a path or a message.
    DbOpenRecoveryAccess.register { store, outcome, sqliteCode ->
        TelemetryAccess.reportError("db_open_recovered", mapOf("store" to store, "outcome" to outcome, "sqlite_code" to sqliteCode))
    }
    // First-run funnel: decides new vs existing install ONCE, here, before anything else creates user state.
    TelemetryStartup.startFirstRunFunnel(FirstRunExistingInstallProbe::hasUserState)
    // Continue Watching order: "Pick up where I left off" is the default for NEW installs only. The probe is
    // asked once, at the first preferences load (after the platform storages are initialised), never here.
    ContinueWatchingPreferencesRepository.registerInstallProbe(FirstRunExistingInstallProbe::hasUserState)
    // S10: app-wide memory port (AppMemory + BudgetRegistry) — image loaders, player buffer
    // sizing, and the platform startup probes size their budgets through this.
    MemoryPortAccess.register(MemoryPortImpl)
    // S3a: register the IptvCatalog read port for non-Compose consumers.
    IptvCatalogAccess.register(XtreamRepository)
    // Plural source ports (media-servers design 5.1): IPTV registers as ONE entry in each - content
    // classifier, stream source, meta source, search provider - plus its own-source id predicates.
    IptvSourceRegistrations.register()
    // Jellyfin/Emby is upstream's features/servers, wired directly in the shared spine (sync via
    // sync_pull/push_media_servers) - nothing to register here.
    SyncParticipantRegistry.register(XtreamSyncParticipant)
    SyncParticipantRegistry.register(RadarSyncParticipant)
    SyncParticipantRegistry.register(IptvOverlaySyncParticipant)
    LocalStateCleanerRegistry.register(XtreamRecentsCleaner)
    LocalStateCleanerRegistry.register(RecLocalStateCleaner)
    LocalStateCleanerRegistry.register(XtreamAccountsCleaner)
    RecTrackingAccess.register(RecPlaybackReporterImpl)
    RecTrackingAccess.registerSettings(RecSettingsImpl)
    ProfileChangeParticipants.register(IptvProfileChange)
    ProfileChangeParticipants.register(RadarProfileChange)
    LiveRecentsAccess.register(XtreamLiveRecentsProvider)
    PlaybackGateAccess.register(IptvPlaybackGateAdapter)
    // What is playing (None / Vod / LiveTv), fed by the player and Live TV routes; read by sports alerts.
    PlaybackContextAccess.register(PlaybackContextStack())
    LivePlaybackAccess.register(XtreamLivePlaybackProvider)
    // DR-57: the day-2 "what's on your channels" notification reads the stored guide through this port, and
    // decides new vs existing install once, here, with the same probe as the first-run funnel.
    DayTwoGuideAccess.register(XtreamDayTwoGuide)
    DayTwoNudge.start(FirstRunExistingInstallProbe::hasUserState)
    // F17: public subtitle ids for IPTV movies/episodes (OpenSubtitles in the IPTV section).
    IptvSubtitleIdAccess.register(XtreamSubtitleIdResolver)
    // B205: playlists redeemed from a setup code with no account move into the account once one signs in.
    DeviceSetupClaimCoordinator.shared.start()
    // Calendar + reminders: the followed-title and account ports (this file is the one place that may name the
    // library / progress / watched / Trakt / TMDB / profile objects). Lazy: nothing is read until a surface asks.
    CalendarFeature.register(CalendarSourcesAdapter, CalendarAccountsAdapter, CalendarSportsAdapter)
    // Copy Settings (profile -> profile, through sync_copy_profile_setup): phone, desktop and Apple TV.
    com.nuvio.app.features.profilecopy.api.ProfileCopyFeature.install()
    // "Keep tracker sign-ins in my Tuvora account" (opt-in per profile) + "Sign in from your phone" on TVs.
    com.nuvio.app.features.trackersync.api.TrackerSignInSyncFeature.install(TrackerSignInWiring.ports)
}

/**
 * The app-side facts the tracker sign-in feature needs: this device's Trakt / Simkl sign-ins, one RPC, and which
 * profile is active while a real account is signed in to Tuvora's hosted backend (the RPCs exist only there).
 */
private object TrackerSignInWiring {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun hosted(): Boolean = com.nuvio.app.core.network.SyncBackendDefaults.hosted()
        .hasSameConnectionIdentity(com.nuvio.app.core.network.SyncBackendRepository.selectedBackend)

    private val activeProfile: StateFlow<Int?> by lazy {
        kotlinx.coroutines.flow.combine(
            com.nuvio.app.core.auth.AuthRepository.state,
            ProfileRepository.state,
        ) { auth, profiles ->
            if (auth.isLocalOnly || !hosted()) null else profiles.activeProfile?.profileIndex
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    }

    private val local = object : com.nuvio.app.features.trackersync.api.TrackerLocalSessions {
        override fun current(kind: com.nuvio.app.core.contracts.TrackerKind, profileId: Int): com.nuvio.app.core.contracts.TrackerSignIn? =
            when (kind) {
                com.nuvio.app.core.contracts.TrackerKind.TRAKT ->
                    com.nuvio.app.features.trakt.TraktAuthStorage.loadPayload(profileId)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { runCatching { json.decodeFromString(com.nuvio.app.features.trakt.TraktAuthState.serializer(), it) }.getOrNull() }
                        ?.toTrackerSignIn()
                // Simkl's store is scoped to the active profile.
                com.nuvio.app.core.contracts.TrackerKind.SIMKL ->
                    if (profileId == ProfileRepository.activeProfileId) com.nuvio.app.features.simkl.SimklAuthRepository.currentSignIn() else null
            }

        override suspend fun install(
            kind: com.nuvio.app.core.contracts.TrackerKind,
            profileId: Int,
            signIn: com.nuvio.app.core.contracts.TrackerSignIn,
        ) {
            if (profileId != ProfileRepository.activeProfileId) return
            when (kind) {
                com.nuvio.app.core.contracts.TrackerKind.TRAKT -> {
                    val state = signIn.toTraktAuthState() ?: return
                    com.nuvio.app.features.trakt.TraktAuthStorage.savePayload(profileId, json.encodeToString(com.nuvio.app.features.trakt.TraktAuthState.serializer(), state))
                    TraktAuthRepository.onProfileChanged(profileId)
                    runCatching { TraktAuthRepository.refreshUserSettings(profileId) }
                }
                com.nuvio.app.core.contracts.TrackerKind.SIMKL -> {
                    com.nuvio.app.features.simkl.SimklAuthStorage.saveAccessToken(signIn.accessToken)
                    com.nuvio.app.features.simkl.SimklAuthRepository.onProfileChanged()
                    runCatching { com.nuvio.app.features.simkl.SimklAuthRepository.refreshUserSettings() }
                    com.nuvio.app.features.simkl.SimklSyncRepository.refreshAsync(
                        intent = com.nuvio.app.features.tracking.TrackingRefreshIntent.INVALIDATED,
                        origin = com.nuvio.app.features.simkl.SimklRefreshOrigin.AUTHORIZATION,
                    )
                }
            }
        }
    }

    private val rpc = com.nuvio.app.features.trackersync.api.TrackerRpc { name, params ->
        try {
            com.nuvio.app.core.network.SupabaseProvider.client.postgrest.rpc(name, params)
                .decodeAs<kotlinx.serialization.json.JsonElement>()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: io.github.jan.supabase.postgrest.exception.PostgrestRestException) {
            throw com.nuvio.app.features.trackersync.api.TrackerRpcError(e.code, e)
        } catch (e: Throwable) {
            throw com.nuvio.app.features.trackersync.api.TrackerRpcError(null, e)
        }
    }

    val ports by lazy {
        com.nuvio.app.features.trackersync.api.TrackerSignInPorts(
            local = local,
            rpc = rpc,
            activeProfile = activeProfile,
            webBaseUrl = { com.nuvio.app.features.iptv.ProviderSetupConfig.webBaseUrl },
            nowEpochMs = { com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() },
        )
    }
}

/**
 * "Does this install already hold user state?" for the first-run funnel: any playlist, user add-on or watch
 * history in ANY profile slot, straight from storage (no repository load, no network). The support-code signal is
 * read by the telemetry service itself, before it generates one.
 */
internal object FirstRunExistingInstallProbe {
    fun hasUserState(): Boolean = (1..MAX_PROFILES).any { profile ->
        FirstRunInstallSignals.playlistsPresent(XtreamAccountStorage.loadAccountsJson(profile)) ||
            AddonStorage.loadInstalledAddonUrls(profile).isNotEmpty() ||
            FirstRunInstallSignals.hasEntries(WatchProgressStorage.loadPayload(profile)) ||
            FirstRunInstallSignals.hasEntries(WatchedStorage.loadPayload(profile))
    }
}

/** Local reads only — no network. Maps the app's own models to the Calendar's neutral types. */
private object CalendarSourcesAdapter : CalendarFollowedSources {
    override suspend fun read(): CalendarFollowedRead {
        LibraryRepository.ensureLoaded()
        WatchProgressRepository.ensureLoaded()
        WatchedRepository.ensureLoaded()
        val library = LibraryRepository.uiState.value
        val progress = WatchProgressRepository.uiState.value
        val watched = WatchedRepository.uiState.value
        val items = buildList {
            library.items.forEach { item ->
                val type = calendarTypeOf(item.type) ?: return@forEach
                add(
                    CalendarFollowItem(
                        contentId = item.id, type = type, origin = CalendarFollowOrigin.LIBRARY, name = item.name,
                        poster = item.poster, lastActivityMs = item.savedAtEpochMs, imdbId = item.imdbId,
                        tmdbId = item.tmdbId?.toLong(), traktId = item.traktId?.toLong(),
                    ),
                )
            }
            progress.entries.forEach { entry ->
                val type = calendarTypeOf(entry.parentMetaType) ?: return@forEach
                add(
                    CalendarFollowItem(
                        contentId = entry.parentMetaId, type = type, origin = CalendarFollowOrigin.PROGRESS,
                        name = entry.title, poster = entry.poster, lastActivityMs = entry.lastUpdatedEpochMs,
                    ),
                )
            }
            watched.items.forEach { item ->
                val type = calendarTypeOf(item.type) ?: return@forEach
                add(
                    CalendarFollowItem(
                        contentId = item.id, type = type, origin = CalendarFollowOrigin.WATCHED, name = item.name,
                        poster = item.poster, lastActivityMs = item.markedAtEpochMs,
                    ),
                )
            }
        }
        val watchedEpisodes = watched.items.mapNotNull { item ->
            CalendarWatchedEpisode(item.id, item.season ?: return@mapNotNull null, item.episode ?: return@mapNotNull null)
        } + progress.entries.filter { it.isCompleted }.mapNotNull { entry ->
            CalendarWatchedEpisode(entry.parentMetaId, entry.seasonNumber ?: return@mapNotNull null, entry.episodeNumber ?: return@mapNotNull null)
        }
        val watchedMovies = watched.items.filter { calendarTypeOf(it.type) == CalendarFollowType.MOVIE }.map { it.id } +
            progress.entries.filter { it.isCompleted && calendarTypeOf(it.parentMetaType) == CalendarFollowType.MOVIE }.map { it.parentMetaId }
        return CalendarFollowedRead(
            items = items,
            watchedEpisodes = watchedEpisodes,
            watchedMovies = watchedMovies,
            removedFromContinueWatching = progress.hiddenContentIds,
            unreadOrigins = buildSet {
                if (!library.isLoaded) add(CalendarFollowOrigin.LIBRARY)
                if (!watched.isLoaded) add(CalendarFollowOrigin.WATCHED)
            },
        )
    }

    private fun calendarTypeOf(type: String?): CalendarFollowType? = when (type?.lowercase()) {
        "series", "tv", "show", "anime" -> CalendarFollowType.SERIES
        "movie" -> CalendarFollowType.MOVIE
        else -> null
    }
}

/**
 * Games for the Calendar, read from what the Sports feature already holds (followed leagues' and teams' fixtures plus
 * live scores). NO ensureLoaded(), no refresh, no poll: those would start network work the Calendar must not cause.
 */
private object CalendarSportsAdapter : com.nuvio.app.features.calendar.api.CalendarSportsSource {
    override fun games(nowMs: Long) = com.nuvio.app.features.radar.RadarCalendarGames.games(
        com.nuvio.app.features.radar.RadarRepository.uiState.value, nowMs,
    )

    override val changes: kotlinx.coroutines.flow.Flow<Unit> =
        com.nuvio.app.features.radar.RadarRepository.uiState
            .distinctUntilChanged { a, b ->
                a.fixturesByLeague === b.fixturesByLeague && a.fixturesByTeam === b.fixturesByTeam &&
                    a.liveScores === b.liveScores && a.follows == b.follows && a.teamFollows == b.teamFollows &&
                    a.prefs.scoreSpoiler == b.prefs.scoreSpoiler
            }
            .map { }

    override fun nextScoreChangeAtMs(nowMs: Long): Long? =
        com.nuvio.app.features.radar.RadarRepository.uiState.value.nextScoreChangeAtMs(nowMs)
}

private object CalendarAccountsAdapter : CalendarAccounts {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val activeProfileId: StateFlow<Int> by lazy {
        ProfileRepository.state.map { ProfileRepository.activeProfileId }
            .stateIn(scope, SharingStarted.Eagerly, ProfileRepository.activeProfileId)
    }

    override fun tmdbApiKey(): String? = TmdbSettingsRepository.effectiveApiKey().takeIf { it.isNotBlank() }

    override fun traktSignedIn(): Boolean {
        TraktAuthRepository.ensureLoaded()
        return TraktAuthRepository.isAuthenticated.value
    }

    override suspend fun traktAuthorizedHeaders(): Map<String, String>? = TraktAuthRepository.authorizedHeaders()

    override fun traktPublicHeaders(): Map<String, String> =
        mapOf("trakt-api-version" to "2", "trakt-api-key" to TraktConfig.CLIENT_ID)

    override fun region(): String =
        com.nuvio.app.features.calendar.api.calendarRegionFromLanguageTags(com.nuvio.app.features.player.DeviceLanguagePreferences.preferredLanguageCodes())
}

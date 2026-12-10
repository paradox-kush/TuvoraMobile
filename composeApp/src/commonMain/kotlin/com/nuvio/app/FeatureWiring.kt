package com.nuvio.app

import kotlinx.coroutines.flow.map
import com.nuvio.app.core.network.hasSameConnectionIdentity
import kotlinx.coroutines.flow.stateIn
import com.nuvio.app.core.auth.isLocalOnly
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.nuvio.app.features.common.lifecycle.FeatureRegistry
import com.nuvio.app.features.common.lifecycle.LocalRevertFailureSink
import com.nuvio.app.features.common.lifecycle.logRevertFailure
import com.nuvio.app.core.contracts.LocalIptvCatalog
import com.nuvio.app.features.iptv.XtreamRepository
import com.nuvio.app.core.contracts.HomeRecAccess
import com.nuvio.app.core.rec.HomeRecBinderImpl
import com.nuvio.app.core.contracts.IptvSettingsSectionAccess
import com.nuvio.app.features.iptv.IptvSettingsSectionImpl
import com.nuvio.app.core.contracts.HomeSportsSectionAccess
import com.nuvio.app.features.radar.RadarHomeSportsSection
import com.nuvio.app.core.contracts.IptvHubContentAccess
import com.nuvio.app.core.contracts.SetupCodeEntryAccess
import com.nuvio.app.features.iptv.SetupCodeEntryImpl
import com.nuvio.app.features.iptv.XtreamHubContent
import com.nuvio.app.core.contracts.SportsHubContentAccess
import com.nuvio.app.features.radar.RadarHubContent
import com.nuvio.app.core.contracts.LiveTvContentAccess
import com.nuvio.app.features.livetv.LiveTvContentImpl
import com.nuvio.app.core.contracts.HomeAnnouncementsSectionAccess
import com.nuvio.app.features.announcements.api.AnnouncementsFeature
import com.nuvio.app.features.recordings.api.LocalRecordings
import com.nuvio.app.features.recordings.api.RecordingsAccess
import com.nuvio.app.features.recordings.api.installPlatformRecordings
import com.nuvio.app.core.contracts.CalendarScreenContentAccess
import com.nuvio.app.core.contracts.DetailsCalendarBellAccess
import com.nuvio.app.core.contracts.HomeCalendarSectionAccess
import com.nuvio.app.features.calendar.api.CalendarFeature
import com.nuvio.app.features.calendar.api.CalendarUiSlots
import com.nuvio.app.features.livetv.LiveNowWatching
import com.nuvio.app.features.radar.RadarGameWatch
import com.nuvio.app.features.sportsdetail.api.LocalGameWatch
import com.nuvio.app.features.sportsdetail.api.LocalSportsDetail
import com.nuvio.app.features.sportsdetail.api.SportsDetailAccess
import com.nuvio.app.features.sportsdetail.api.SportsDetail
import com.nuvio.app.core.contracts.SportsAlertsHostAccess
import com.nuvio.app.core.contracts.SportsAlertsSettingsSectionAccess
import com.nuvio.app.features.radar.alerts.SportsAlertBannerHostImpl
import com.nuvio.app.features.radar.alerts.SportsAlerts
import com.nuvio.app.features.radar.alerts.SportsAlertsSettingsSectionImpl

/**
 * THE one firewall exception (rules doc Rule 1 / R2b): the only non-fork file allowed to name fork
 * implementations, because KMP commonMain has no classpath auto-discovery (no ServiceLoader /
 * reflection) — something must statically reference the fork registrations, and this is that
 * something. It is the permanent, single allowlist entry in the architecture test, and is fork-only
 * in practice (absent upstream) so it carries zero merge cost.
 *
 * Two wiring points, deliberately separate:
 *   - [registerFeatureContributions] — PROCESS-INIT (contributions + ports registered once per
 *     process), called from the platform entry point.
 *   - [installFeatures] — COMPOSITION (provides the ports as CompositionLocals to the UI tree).
 *
 * Phase 0 status: no feature ports exist yet (S3a defines the first). This file lands as the
 * structure + the loud init guard, so the bootstrap is proven before any port is built on it. Each
 * later seam adds its registration/provision line here — do NOT invent ports to fill it.
 */


private val sportsDetailService by lazy { SportsDetail.createPersistent() }
private val gameWatch by lazy { RadarGameWatch(LiveNowWatching.channel) }

/**
 * Called ONCE per PROCESS from a genuinely once-per-process entry point:
 *   Android → `NuvioApplication.onCreate` (NOT `MainActivity.onCreate`, which re-runs on every
 *     configuration-change recreation in the same process → duplicate registration → crash on rotate);
 *   iOS → the app's `@main` bootstrap (NOT a view-controller factory — controllers recreate);
 *   Desktop → `main` before the window opens.
 * NEVER call from a @Composable body (recomposition re-runs it — same crash class).
 */
fun registerFeatureContributions(askPlatform: com.nuvio.app.features.assistant.api.PhoneAskPlatform? = null) {
    registerLogicFeatureContributions()
    // UI slots: Compose content the fork contributes to shared screens (not compiled on Apple TV).
    HomeRecAccess.register(HomeRecBinderImpl)
    IptvSettingsSectionAccess.register(IptvSettingsSectionImpl)
    // 13th sync: the fork media-server settings section was retired in favour of upstream SettingsPage.MediaServers.
    HomeSportsSectionAccess.register(RadarHomeSportsSection)
    IptvHubContentAccess.register(XtreamHubContent)
    SetupCodeEntryAccess.register(SetupCodeEntryImpl)
    SportsHubContentAccess.register(RadarHubContent)
    // The live player's Game control (S1b): which Sports game the channel is showing, and its page over the player.
    com.nuvio.app.core.contracts.LiveGamePanelAccess.register(com.nuvio.app.features.radar.RadarLiveGamePanel)
    LiveTvContentAccess.register(LiveTvContentImpl)
    com.nuvio.app.core.contracts.RecordingsContentAccess.register(com.nuvio.app.features.recordings.api.RecordingsContentImpl)
    // In-app announcements card on Home (lazy: the repository touches storage on first refresh).
    HomeAnnouncementsSectionAccess.register(AnnouncementsFeature.homeSection())
    // Recordings: the platform builds its repository once and publishes it (receivers and the service read it there).
    installPlatformRecordings()
    // Recording rules (series, repeating, keyword) are evaluated when the stored guide changes — an event, never a timer.
    // Process-lifetime: the Disposable is never disposed while the app runs. Only where this build can record at all.
    RecordingsAccess.current()?.let { port ->
        val caps = port.capabilities
        if (caps.canRecordLive || caps.canSaveCatchUp) {
            com.nuvio.app.features.recordings.api.RecordingRules.install(port, com.nuvio.app.features.livetv.LiveTvRecordingRuleGuide)
        }
    }
    // Calendar + reminders: the Home section (reminders card, opt-in Coming up row), the bell on details, the page.
    HomeCalendarSectionAccess.register(CalendarUiSlots.homeSection())
    DetailsCalendarBellAccess.register(CalendarUiSlots.detailsBell())
    // One per-show switch drives the OS episode alert and the Calendar bell: Notifications owns the switch, the Calendar
    // owns the bell (core/contracts/ShowAlerts.kt).
    com.nuvio.app.core.contracts.ShowAlertSwitchAccess.register(com.nuvio.app.features.notifications.EpisodeReleaseNotificationsShowSwitch)
    com.nuvio.app.core.contracts.ShowAlertBellMirrorAccess.register(CalendarFeature.alertBellMirror())
    CalendarScreenContentAccess.register(CalendarUiSlots.screen())
    // Game screen: registered at process init so iOS (which never wraps its UI in installFeatures) finds it too.
    SportsDetailAccess.register(sportsDetailService, gameWatch)
    // In-app sports alerts: the banner over the app (and the player), its settings section, and the game screen's
    // Watch port behind the banner's "Watch". Apple TV installs its own from TvAppGraph (no Compose slots there).
    SportsAlerts.installWatch(gameWatch)
    SportsAlertsHostAccess.register(SportsAlertBannerHostImpl)
    SportsAlertsSettingsSectionAccess.register(SportsAlertsSettingsSectionImpl)
    // Settings › Account › Signed-in devices (list_my_sessions / revoke_my_session). Apple TV draws its own in SwiftUI.
    com.nuvio.app.core.contracts.SignedInDevicesSectionAccess.register(com.nuvio.app.features.devices.api.SignedInDevicesFeature.settingsSection)
    // Settings > Tracking: "Keep tracker sign-ins in my Tuvora account" (the logic is installed in FeatureContributions).
    com.nuvio.app.features.trackersync.api.TrackerSignInSyncFeature.settings?.let { settings ->
        com.nuvio.app.core.contracts.TrackerSignInSettingsSectionAccess.register(
            com.nuvio.app.features.trackersync.api.TrackerSignInSettingsUi.section(settings),
        )
    }
    // Ask (the assistant) on phone and tablet: one surface, rendered by the shell (MainAppContent) and opened from the
    // nav's "Ask" item and Settings › Integrations › Assistant. The platform entry passes its mechanisms; the app facts
    // are adapted below. No platform pieces = nothing registered (no nav item, no row), never a fake.
    askPlatform?.let { platform -> com.nuvio.app.core.contracts.AskSurfaceAccess.register(AssistantWiring.phoneSurface(platform)) }
    FeatureRegistry.markInitialized()
}

/**
 * Wraps the app content, providing the fork ports to the UI tree. Provisioning ONLY — never
 * registration (that is process-init, above). The [check] makes a forgotten app-init call a loud
 * startup error instead of silently emptying every registry.
 */
@Composable
fun installFeatures(content: @Composable () -> Unit) {
    check(FeatureRegistry.isInitialized) {
        "registerFeatureContributions() was not called at app init — see FeatureWiring.kt"
    }
    CompositionLocalProvider(
        LocalRevertFailureSink provides ::logRevertFailure,
        LocalIptvCatalog provides XtreamRepository,   // S3a — stable object, safe in a static local
        LocalRecordings provides RecordingsAccess.current(),
        // Game screen: ONE service (persistent mapping storage) and the Watch block's matcher + player-state port.
        LocalSportsDetail provides sportsDetailService,
        LocalGameWatch provides gameWatch,
        // Later seams add their ports here: LocalSportsData, LocalClock, …
    ) { content() }
}

/**
 * Previews and UI tests never run app-init, so they cannot use [installFeatures] (its [check] would
 * throw). This provides the ports as fakes and bypasses the guard. It lives in THIS file on purpose:
 * it names fork api types too, so any other home would need a second firewall exemption, eroding the
 * one-exception invariant. Phase 0 has no ports, so it currently only supplies the revert sink.
 */
@Composable
fun PreviewFeatureWiring(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalRevertFailureSink provides { /* no-op in previews */ },
    ) { content() }
}

/** The app-side facts Ask needs, adapted here so the feature names no foreign object (mirrors NuvioDesktop's). */
private object AssistantWiring {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    private fun current(): com.nuvio.app.features.assistant.api.AssistantProfile? =
        com.nuvio.app.features.profiles.ProfileRepository.state.value.activeProfile?.let {
            com.nuvio.app.features.assistant.api.AssistantProfile(it.profileIndex.toString(), it.name)
        }

    val activeProfile: kotlinx.coroutines.flow.StateFlow<com.nuvio.app.features.assistant.api.AssistantProfile?> by lazy {
        com.nuvio.app.features.profiles.ProfileRepository.state.map { current() }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, current())
    }

    /** After an apply: pull the changed surface now (the realtime echo may lag), for the active profile. */
    fun refreshSurface(surface: String) {
        val profileId = com.nuvio.app.features.profiles.ProfileRepository.state.value.activeProfile?.profileIndex ?: return
        com.nuvio.app.core.sync.SyncManager.requestRealtimeSurfacePull(profileId, surface)
    }

    val session = object : com.nuvio.app.features.assistant.api.TuvoraSessionPort {
        override suspend fun accessToken(): String? = com.nuvio.app.core.auth.hostedAccessTokenOrNull()

        override suspend fun refresh(): Boolean = runCatching {
            com.nuvio.app.core.network.SupabaseProvider.client.auth.refreshCurrentSession()
            true
        }.getOrDefault(false)

        override fun webBaseUrl(): String = com.nuvio.app.features.iptv.ProviderSetupConfig.webBaseUrl
    }

    /** One pairing RPC on the signed-in client; throws on any failure (the relay classifies it, never as "empty"). */
    private val relayRpc = com.nuvio.app.features.assistant.api.RelayRpc { name, params ->
        com.nuvio.app.core.network.SupabaseProvider.client.postgrest.rpc(name, params).decodeAs<kotlinx.serialization.json.JsonElement>()
    }

    /** Kids profiles and self-hosted backends get no Ask (the tools and the pairing relay exist only on Tuvora's). */
    private val entry = object : com.nuvio.app.features.assistant.api.AskEntryPort {
        override val activeProfileIsKids: kotlinx.coroutines.flow.StateFlow<Boolean?> =
            com.nuvio.app.features.profiles.ProfileRepository.state.map { it.activeProfile?.isKids }
                .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, com.nuvio.app.features.profiles.ProfileRepository.state.value.activeProfile?.isKids)
        // The same test the tools' access token makes (core/auth/HostedAccessToken.kt), and Apple TV's entry.
        private fun hosted(): Boolean = com.nuvio.app.core.network.SyncBackendDefaults.hosted()
            .hasSameConnectionIdentity(com.nuvio.app.core.network.SyncBackendRepository.selectedBackend)
        override val onTuvoraBackend: kotlinx.coroutines.flow.StateFlow<Boolean> =
            com.nuvio.app.core.network.SyncBackendRepository.state.map { hosted() }
                .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, hosted())
        // DR-56 F17: no Tuvora account on this profile still offers Ask; the sheet shows the sign-in gate. While the
        // session is still being read (Loading) it counts as signed in, so the gate never flashes at launch.
        private fun signedIn(state: com.nuvio.app.core.auth.AuthState): Boolean =
            state is com.nuvio.app.core.auth.AuthState.Loading || !state.isLocalOnly
        override val signedInToTuvora: kotlinx.coroutines.flow.StateFlow<Boolean> =
            com.nuvio.app.core.auth.AuthRepository.state.map { signedIn(it) }
                .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, signedIn(com.nuvio.app.core.auth.AuthRepository.state.value))
    }

    fun phoneSurface(platform: com.nuvio.app.features.assistant.api.PhoneAskPlatform): com.nuvio.app.core.contracts.AskSurfaceHost {
        val host = object : com.nuvio.app.features.assistant.api.AssistantHostPort {
            override val activeProfile = this@AssistantWiring.activeProfile
            override fun refreshSurface(surface: String) = this@AssistantWiring.refreshSurface(surface)
            override fun openInBrowser(url: String) = platform.openInBrowser(url)
            override fun regionCode(): String? = platform.regionCode()
        }
        val relay = com.nuvio.app.features.assistant.api.createPairingRelay(relayRpc)
        return com.nuvio.app.features.assistant.api.PhoneAskFeature.createSurface(
            com.nuvio.app.features.assistant.api.PhoneAskDependencies(
                connection = platform.connection,
                tools = com.nuvio.app.features.assistant.api.createAssistantTools(platform.toolsHttp, session),
                history = platform.history,
                host = host,
                prefs = platform.prefs { activeProfile.value?.id },
                entry = entry,
                deviceData = deviceData,
                pairingRelay = relay,
                signerAuthorization = platform.signer(relay),
            ),
        )
    }

    /**
     * Local facts for the assistant's device tools: the title database (TMDB, the app's own key and language), this
     * profile's watch progress and watched marks, and the STORED TV guide for favourite channels. Reads only what is
     * already on the device — the guide never calls a provider (that could hang a turn on a slow portal).
     */
    val deviceData = object : com.nuvio.app.features.assistant.api.AssistantDeviceDataPort {
        override suspend fun titleDatabase(path: String, query: Map<String, String>): String =
            com.nuvio.app.features.addons.httpGetText(
                com.nuvio.app.features.tmdb.buildTmdbUrl(path, com.nuvio.app.features.tmdb.TmdbSettingsRepository.effectiveApiKey(), query),
            )

        override fun titleLanguage(): String =
            com.nuvio.app.features.tmdb.normalizeTmdbLanguage(com.nuvio.app.features.tmdb.TmdbSettingsRepository.snapshot().language)

        override suspend fun watchProgress(): List<com.nuvio.app.features.assistant.api.WatchProgressFact> {
            val repo = com.nuvio.app.features.watchprogress.WatchProgressRepository
            repo.ensureLoaded()
            val state = repo.uiState.value
            return state.entries.filter { it.parentMetaId !in state.hiddenContentIds }.map { e ->
                com.nuvio.app.features.assistant.api.WatchProgressFact(
                    id = e.parentMetaId,
                    type = e.parentMetaType,
                    name = e.title,
                    posterUrl = e.poster,
                    season = e.seasonNumber,
                    episode = e.episodeNumber,
                    percent = (e.progressFraction * 100).toInt().coerceIn(0, 100),
                    finished = e.isEffectivelyCompleted,
                    updatedAtMs = e.lastUpdatedEpochMs,
                )
            }
        }

        override suspend fun watched(): List<com.nuvio.app.features.assistant.api.WatchedFact> {
            val repo = com.nuvio.app.features.watched.WatchedRepository
            repo.ensureLoaded()
            return repo.uiState.value.items.map { w ->
                com.nuvio.app.features.assistant.api.WatchedFact(
                    id = w.id,
                    type = w.type,
                    name = w.name,
                    posterUrl = w.poster,
                    year = w.releaseInfo?.take(4)?.toIntOrNull(),
                    season = w.season,
                    episode = w.episode,
                    markedAtMs = w.markedAtEpochMs,
                )
            }
        }

        override suspend fun guide(query: String?, fromMs: Long, toMs: Long, limit: Int): com.nuvio.app.features.assistant.api.GuideRead {
            val registry = com.nuvio.app.features.iptv.XtreamItemRegistry
            val accounts = com.nuvio.app.features.iptv.XtreamRepository.uiState.value.accounts.associateBy { it.id }
            val channels = com.nuvio.app.features.library.LibraryRepository.localItems.value
                .filter { it.type == "tv" }
                .mapNotNull { item ->
                    val parsed = registry.parseId(item.id) ?: return@mapNotNull null
                    if (parsed.kind != com.nuvio.app.features.iptv.XtreamKind.LIVE) return@mapNotNull null
                    val account = accounts[parsed.accountId] ?: return@mapNotNull null
                    val streamId = parsed.id.toIntOrNull() ?: return@mapNotNull null
                    Triple(item.name, account, streamId)
                }
                .take(MAX_GUIDE_CHANNELS)
            if (channels.isEmpty()) {
                return com.nuvio.app.features.assistant.api.GuideRead.Nothing(com.nuvio.app.features.assistant.api.GuideEmptyCause.NO_FAVOURITE_CHANNELS)
            }
            val words = query?.lowercase()?.trim()?.takeIf { it.length >= 2 }
            var anyGuide = false
            var failures = 0
            val out = ArrayList<com.nuvio.app.features.assistant.api.GuideProgrammeFact>()
            for ((name, account, streamId) in channels) {
                val rows = runCatching {
                    com.nuvio.app.features.iptv.epg.XmltvClient.storedWindow(account, streamId, fromMs, toMs)
                }.getOrElse { failures++; continue }
                if (rows.isNotEmpty()) anyGuide = true
                val channelHit = words != null && name.lowercase().contains(words)
                rows.filter { words == null || channelHit || it.title.lowercase().contains(words) }.forEach {
                    out += com.nuvio.app.features.assistant.api.GuideProgrammeFact(name, it.title, it.startMs, it.endMs)
                }
            }
            return when {
                out.isNotEmpty() -> com.nuvio.app.features.assistant.api.GuideRead.Ok(out.sortedBy { it.startMs }.take(limit))
                failures == channels.size -> com.nuvio.app.features.assistant.api.GuideRead.Failed
                !anyGuide -> com.nuvio.app.features.assistant.api.GuideRead.Nothing(com.nuvio.app.features.assistant.api.GuideEmptyCause.NO_GUIDE)
                else -> com.nuvio.app.features.assistant.api.GuideRead.Nothing(com.nuvio.app.features.assistant.api.GuideEmptyCause.NO_MATCH)
            }
        }
    }

    private const val MAX_GUIDE_CHANNELS = 40
}

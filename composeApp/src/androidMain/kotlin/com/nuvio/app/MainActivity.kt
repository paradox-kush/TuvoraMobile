package com.nuvio.app

import android.content.Intent
import android.content.res.Configuration
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.autosync.AutoSyncPreferencesAndroid
import android.os.Bundle
import androidx.activity.ComponentActivity
import android.os.Build
import androidx.activity.compose.setContent

import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.nuvio.app.core.auth.AuthStorage
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.deeplink.IncomingLinkPolicy
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.core.sync.SyncClientIdentityStorage
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.collection.CollectionStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.downloads.DownloadsLiveStatusPlatform
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.library.LibraryDisplaySettingsStorage
import com.nuvio.app.features.membership.MemberAssetStorage
import com.nuvio.app.features.calendar.CalendarStorage
import com.nuvio.app.features.library.LibraryStorage
import com.nuvio.app.features.details.MetaScreenSettingsStorage
import com.nuvio.app.features.home.HomeCatalogSettingsStorage
import com.nuvio.app.features.mdblist.MdbListSettingsStorage
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsStorage
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerTrackPreferenceStorage
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.SubtitleFileCache
import com.nuvio.app.features.player.AndroidPictureInPictureContext
import com.nuvio.app.features.player.PlayerPictureInPictureManager
import com.nuvio.app.features.player.PipRemoteActionReceiver
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.PluginStorage
import com.nuvio.app.features.profiles.AvatarStorage
import com.nuvio.app.features.profiles.ProfilePinCacheStorage
import com.nuvio.app.features.profiles.ProfileStorage
import com.nuvio.app.features.details.SeasonViewModeStorage
import com.nuvio.app.features.search.DiscoverSelectionStorage
import com.nuvio.app.features.search.SearchHistoryStorage
import com.nuvio.app.features.settings.SentrySettingsStorage
import com.nuvio.app.features.settings.AppIconOption
import com.nuvio.app.features.settings.AppIconPlatform
import com.nuvio.app.features.settings.ThemeSettingsStorage
import com.nuvio.app.features.trakt.TraktAuthStorage
import com.nuvio.app.features.trakt.TraktCommentsStorage
import com.nuvio.app.features.trakt.TraktLibraryStorage
import com.nuvio.app.features.trakt.TraktSyncStorage
import com.nuvio.app.features.trakt.TraktSettingsStorage
import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import com.nuvio.app.features.mdblist.PlatformMdbListSyncStorage
import com.nuvio.app.features.servers.ServerStorage
import com.nuvio.app.features.simkl.SimklAuthStorage
import com.nuvio.app.features.simkl.SimklSyncStorage
import com.nuvio.app.features.tmdb.TmdbSettingsStorage
import com.nuvio.app.features.updater.AndroidAppUpdaterPlatform
import com.nuvio.app.core.ui.CardDepthStyleStorage
import com.nuvio.app.core.ui.PosterCardStyleStorage
import com.nuvio.app.core.poster.CustomPosterUrlStorage
import com.nuvio.app.features.usenet.UsenetPlatform
import com.nuvio.app.features.watched.WatchedStorage
import com.nuvio.app.features.streams.StreamLinkCacheStorage
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.streams.BingeGroupCacheStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesStorage
import com.nuvio.app.features.watchprogress.ResumePromptStorage
import com.nuvio.app.features.watchprogress.WatchProgressStorage

open class MainActivity : AppCompatActivity() {
    private var pipRemoteActionReceiver: PipRemoteActionReceiver? = null

    private fun applyEdgeToEdge() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(scrim = android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(
                scrim = 0xFF020404.toInt(),
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        LiveMainActivities.created(javaClass.name)
        val splashScreen = installSplashScreen()
        applyEdgeToEdge()
        // TEMPORARY field diagnosis (S24 "posters don't load after a switch", 2026-08-16).
        // Debug builds only — applicationInfo.FLAG_DEBUGGABLE, not BuildConfig.DEBUG, because the
        // TV codebase has been bitten by a debug variant that sets isDebuggable=false. Remove with
        // HubTrace once the question is answered.
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            com.nuvio.app.core.diag.HubTrace.start(System.currentTimeMillis())
        }
        ThemeSettingsStorage.initialize(applicationContext)
        AppIconPlatform.initialize(applicationContext)
        SentrySettingsStorage.initialize(applicationContext)
        SentryInitializer.start(application)
        super.onCreate(savedInstanceState)
        AppExitReporter.recordStartKind(this, StartKind.UI)
        // A REAL UI launch (not a headless worker run) — open the recovery gate's "reached
        // interactive" attempt now. Idempotent per process; markInteractiveReached() fires from the
        // first screen breadcrumb.
        com.nuvio.app.core.journal.StartupJournal.markUiLaunchStarted()
        AutoSyncPreferencesAndroid.initialize(applicationContext) // AutoSync hook
        AudioSyncFallback.initialize(applicationContext)
        window.setBackgroundDrawableResource(R.color.nuvio_background)
        // Opt the whole window out of autofill.
        //
        // Fixes an unhandled crash first seen on 1.4.35 (SM-S931B, a crash loop): a recomposition
        // of the Downloads screen reached Compose's AndroidAutofillManager, which marshals the
        // autofill view structure across Binder — `android.os.TransactionTooLargeException: data
        // parcel size 765276 bytes` against the 1MB limit. Known platform trap, and Google's own
        // documented workaround for autofill-caused crashes is exactly this flag
        // (https://issuetracker.google.com/issues/221094908).
        //
        // Safe because this app has NEVER integrated autofill: there is not one `autofillHints`,
        // `AutofillType`, or `contentType` semantic anywhere in the codebase, and Compose's autofill
        // is opt-in via `contentType`. So nothing we designed depends on it — only the platform's
        // heuristic guessing at unhinted BasicTextFields, which is what was crashing us.
        //
        // If real password-manager support is wanted later, the fix is NOT to delete this line: add
        // `contentType` semantics to the sign-in fields and narrow this to the screens that have no
        // text input.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.decorView.importantForAutofill =
                android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        pipRemoteActionReceiver = PipRemoteActionReceiver.register(this)
        SyncClientIdentityStorage.initialize(applicationContext)
        // Fork-feature startup (DB drivers + refresh worker) via the neutral Android startup
        // registry; the fork references live in the exempt AndroidFeatureWiring, not here (S10c).
        // All are independent inits, so batching them at one call preserves behaviour.
        registerAndroidStartup()
        com.nuvio.app.core.startup.AndroidStartup.runStartup(applicationContext)
        AddonHttpClientProvider.initialize(applicationContext)
        AddonStorage.initialize(applicationContext)
        AuthStorage.initialize(applicationContext)
        ServerConfigurationStorage.initialize(applicationContext)
        LibraryStorage.initialize(applicationContext)
        WatchedStorage.initialize(applicationContext)
        MetaScreenSettingsStorage.initialize(applicationContext)
        com.nuvio.app.features.shuffle.EpisodeShuffleStorage.initialize(applicationContext)
        HomeCatalogSettingsStorage.initialize(applicationContext)
        PlayerSettingsStorage.initialize(applicationContext)
        PlayerTrackPreferenceStorage.initialize(applicationContext)
        P2pSettingsStorage.initialize(applicationContext)
        P2pStreamingEngine.initialize(applicationContext)
        UsenetPlatform.initialize(applicationContext)
        ExternalPlayerPlatform.initialize(applicationContext)
        AndroidPictureInPictureContext.initialize(applicationContext)
        SubtitleFileCache.initialize(applicationContext)
        ProfileStorage.initialize(applicationContext)
        AvatarStorage.initialize(applicationContext)
        ProfilePinCacheStorage.initialize(applicationContext)
        MemberAssetStorage.initialize(applicationContext)
        DiscoverSelectionStorage.initialize(applicationContext)
        SearchHistoryStorage.initialize(applicationContext)
        SeasonViewModeStorage.initialize(applicationContext)
        PosterCardStyleStorage.initialize(applicationContext)
        CustomPosterUrlStorage.initialize(applicationContext)
        CardDepthStyleStorage.initialize(applicationContext)
        DebridSettingsStorage.initialize(applicationContext)
        TmdbSettingsStorage.initialize(applicationContext)
        MdbListSettingsStorage.initialize(applicationContext)
        TraktAuthStorage.initialize(applicationContext)
        TraktCommentsStorage.initialize(applicationContext)
        TraktLibraryStorage.initialize(applicationContext)
        TraktSettingsStorage.initialize(applicationContext)
        TraktSyncStorage.initialize(applicationContext)
        PlatformMdbListAuthPersistence.initialize(applicationContext)
        ServerStorage.initialize(applicationContext)
        com.nuvio.app.features.servers.PlatformLegacyMediaServerSource.initialize(applicationContext)
        PlatformMdbListSyncStorage.initialize(applicationContext)
        SimklAuthStorage.initialize(applicationContext)
        SimklSyncStorage.initialize(applicationContext)
        LibraryDisplaySettingsStorage.initialize(applicationContext)
        ContinueWatchingPreferencesStorage.initialize(applicationContext)
        ResumePromptStorage.initialize(applicationContext)
        ContinueWatchingEnrichmentStorage.initialize(applicationContext)
        EpisodeReleaseNotificationsStorage.initialize(applicationContext)
        CalendarStorage.initialize(applicationContext)
        WatchProgressStorage.initialize(applicationContext)
        StreamLinkCacheStorage.initialize(applicationContext)
        StreamBadgeSettingsStorage.initialize(applicationContext)
        BingeGroupCacheStorage.initialize(applicationContext)
        PluginStorage.initialize(applicationContext)
        CollectionMobileSettingsStorage.initialize(applicationContext)
        CollectionStorage.initialize(applicationContext)
        DownloadsStorage.initialize(applicationContext)
        DownloadsPlatformDownloader.initialize(applicationContext)
        DownloadsLiveStatusPlatform.initialize(applicationContext)
        AndroidAppUpdaterPlatform.initialize(applicationContext)
        PlatformLocalAccountDataCleaner.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.bindActivity(this)
        // IPTV M3U-file picker launcher (registered via AndroidFeatureWiring; must bind in onCreate,
        // before the activity is STARTED).
        com.nuvio.app.core.startup.AndroidStartup.bindActivity(this)
        // Same deal for the profile-picture picker (PickVisualMedia).
        com.nuvio.app.features.profiles.AvatarImagePicker.initialize(applicationContext)
        com.nuvio.app.features.profiles.AvatarImagePicker.bindActivity(this)
        // Only a genuine launch acts on its link; a recreated activity (locale / dark mode / process restore)
        // would otherwise replay a Cancelled or spent setup code (security M2).
        handleIncomingAppIntent(intent, restoredFromSavedState = savedInstanceState != null)

        var loadingAnimation = false
        val launchIcon = AppIconOption.fromPlatformName(intent?.component?.className?.substringAfterLast('.'))
        splashScreen.setKeepOnScreenCondition { loadingAnimation }
        splashScreen.setOnExitAnimationListener {
            it.remove()
            applyEdgeToEdge()
        }
        setContent {
            CompositionLocalProvider(
                LocalLaunchAnimationLoading provides { loadingAnimation = it },
                LocalLaunchIcon provides launchIcon,
            ) {
                installFeatures {
                    App()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAppIntent(intent, restoredFromSavedState = false)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        PlayerPictureInPictureManager.onUserLeaveHint(this)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PlayerPictureInPictureManager.onPictureInPictureModeChanged(this, isInPictureInPictureMode)
    }

    override fun onDestroy() {
        LiveMainActivities.destroyed(javaClass.name)
        EpisodeReleaseNotificationPlatform.unbindActivity(this)
        val receiver = pipRemoteActionReceiver
        if (receiver != null) {
            runCatching { unregisterReceiver(receiver) }
            pipRemoteActionReceiver = null
        }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        if (EpisodeReleaseNotificationPlatform.handlePermissionRequestResult(requestCode, grantResults)) {
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun handleIncomingAppIntent(intent: Intent?, restoredFromSavedState: Boolean) {
        val dataString = intent?.dataString ?: intent?.getStringExtra(LinkActivity.EXTRA_LINK)
        val appUrl = IncomingLinkPolicy.linkToHandle(restoredFromSavedState, dataString)
        // Consumed either way: the OS keeps this Intent (and the code in its data) for the task and hands it back
        // on every recreation, so the link is removed from it once seen.
        if (dataString != null) {
            intent?.data = null
            intent?.removeExtra(LinkActivity.EXTRA_LINK)
        }
        if (appUrl == null) return
        handleAppUrl(appUrl)
    }
}

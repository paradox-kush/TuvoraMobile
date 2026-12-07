package com.nuvio.app

import android.content.Context
import com.nuvio.app.core.rec.RecEventStorage
import com.nuvio.app.core.startup.AndroidStartup
import com.nuvio.app.features.epg.EpgMirrorDbDriver
import com.nuvio.app.features.iptv.IptvRefreshWorker
import com.nuvio.app.features.iptv.M3UFilePicker
import com.nuvio.app.features.iptv.XtreamAccountStorage
import com.nuvio.app.features.iptv.content.IptvContentDbDriver
import com.nuvio.app.features.iptv.match.MatchDbDriver

/** Process-scoped storage needed before common feature registration or background workers. */
fun initializeAndroidProcessStorage(context: Context) {
    RecEventStorage.initialize(context)
    // B205: pending device claims (own preferences file, never wiped with the account data). Process-scoped,
    // because the claim coordinator starts with the feature registration, before MainActivity's startup tasks.
    com.nuvio.app.features.iptv.PendingDeviceClaimStorage.initialize(context)
    // Recordings: alarm receivers and the foreground service run without an Activity, so the one repository is built per process, here.
    com.nuvio.app.features.recordings.api.RecordingsAndroid.install(context)
    // Calendar snapshot + settings: process-scoped so a Home that settles before MainActivity's startup tasks
    // never reads an empty store (and later saves over the real one).
    com.nuvio.app.features.calendar.api.CalendarAndroid.initialize(context)
    // Game screen: the last good remote sports mapping (persisted so a bad network day keeps the newest good one).
    com.nuvio.app.features.sportsdetail.api.SportsDetailAndroid.initialize(context)
    // First-run funnel: NuvioApplication decides new-vs-existing install right after this, by reading these four
    // stores. Uninitialised they read as empty, and every updating user would be counted as a new install.
    // Each initialize() only caches the SharedPreferences handle, so MainActivity's later call is a harmless repeat.
    XtreamAccountStorage.initialize(context)
    com.nuvio.app.features.addons.AddonStorage.initialize(context)
    com.nuvio.app.features.watched.WatchedStorage.initialize(context)
    com.nuvio.app.features.watchprogress.WatchProgressStorage.initialize(context)
}

/**
 * Android startup wiring — the fork-touching half of MainActivity boot, kept here so MainActivity
 * never names a fork feature. Exempt from the firewall exactly like FeatureWiring
 * (ArchitectureTest.isWiringFile). Idempotent: guarded so an activity recreate does not re-register.
 */
private var registered = false

fun registerAndroidStartup() {
    if (registered) return
    registered = true
    // Order preserves the old MainActivity sequence; all are independent DB/driver inits.
    // NOTE: the startup journal store init + decideStartupMode() now live in NuvioApplication.onCreate
    // (application-scoped), NOT here — this task only runs via MainActivity.runStartup, which never
    // fires on a headless WorkManager cold start, so gating the journal on it left IptvRefreshWorker
    // reading an uninitialised/undecided journal (fail-open). Application.onCreate runs on every
    // process start, so by the time any of these DB inits (or the worker) run, the gate is decided.
    AndroidStartup.registerTask { XtreamAccountStorage.initialize(it) }
    AndroidStartup.registerTask { M3UFilePicker.initialize(it) }
    AndroidStartup.registerTask { MatchDbDriver.initialize(it) }
    AndroidStartup.registerTask { IptvContentDbDriver.initialize(it) }
    AndroidStartup.registerTask { com.nuvio.app.features.iptv.overlay.OverlayDbDriver.initialize(it) }
    AndroidStartup.registerTask { EpgMirrorDbDriver.initialize(it) }
    AndroidStartup.registerTask { com.nuvio.app.features.announcements.api.AnnouncementsAndroid.initialize(it) }
    // Live pause/rewind disk buffer (+ the six-hour sweep of what a crash left in cacheDir/live-pause).
    AndroidStartup.registerTask { com.nuvio.app.features.livetv.pause.AndroidLivePauseWiring.install(it) }
    // P3: periodic background refresh of overdue IPTV playlists (idempotent — KEEP).
    AndroidStartup.registerTask { IptvRefreshWorker.schedule(it) }
    // ACTION_OPEN_DOCUMENT launcher for the IPTV M3U picker (bound in onCreate, pre-STARTED).
    // Recordings: load state, recover a dead run, hand overdue schedules to the foreground service (off main).
    AndroidStartup.registerTask { com.nuvio.app.features.recordings.api.RecordingsAndroid.onAppStart(it) }
    AndroidStartup.registerBinder { M3UFilePicker.bindActivity(it) }
}

/**
 * Process bootstrap for the feature registry on Android: the composition root names the phone Ask platform here so
 * NuvioApplication (an upstream file) never references the fork feature (ArchitectureTest R2b).
 */
fun registerAndroidFeatureContributions(app: android.app.Application) =
    registerFeatureContributions(com.nuvio.app.features.assistant.api.createAndroidPhoneAskPlatform(app))

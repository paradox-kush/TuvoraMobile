package com.nuvio.app.core.build

actual object AppFeaturePolicy {
    actual val buildFlavor: String = "store"
    actual val pluginsEnabled: Boolean = false
    // Store builds hide the addon system: pure BYO-IPTV player posture (Play policy 4.2.2).
    actual val addonsEnabled: Boolean = false
    // Debrid is a torrent-cache service: same store posture as addons and P2P.
    actual val debridEnabled: Boolean = false
    // Add-ons stay for discovery (catalogs, metadata, subtitles), never as stream sources. The one deliberate exception
    // is add-on trailers, which play in the app (owner decision 2026-12-10, see trailerPlaybackMode); add-on stream
    // sources, P2P, Usenet and debrid stay off.
    actual val addonStreamSourcesEnabled: Boolean = false
    actual val supportersContributorsPageEnabled: Boolean = false
    // Google Play requires in-app account deletion when the app offers account creation.
    actual val accountDeletionEnabled: Boolean = true
    actual val personalMediaAddonCopyEnabled: Boolean = false
    // Store builds ship without torrent streaming, same posture as addons above;
    // sideload full builds keep it (upstream sets true here).
    actual val p2pEnabled: Boolean = false
    // Usenet is a download-source engine: same store posture as P2P and debrid (upstream sets true).
    actual val usenetEnabled: Boolean = false
    // Upstream (sync 19): store builds play add-on trailers that are direct URLs in the app; YouTube
    // trailers still open outside it.
    actual val trailerPlaybackMode: TrailerPlaybackMode = TrailerPlaybackMode.IN_APP
    actual val youTubeTrailerPlaybackEnabled: Boolean = false
    actual val heroTrailerPlaybackSupported: Boolean = true
    actual val inAppUpdaterEnabled: Boolean = false
    actual val imdbRatingLogoEnabled: Boolean = false
    actual val debugBackendSwitcherEnabled: Boolean = AppBuildConfig.IS_DEBUG_BUILD
    actual val mediaPlaybackForegroundServiceEnabled: Boolean = false
    // Upstream custom-server + donation flags the fork does not use (fork = SyncBackend + its own
    // Donate row via DONATIONS_DONATE_URL); kept off.
    actual val donationActionsEnabled: Boolean = false
    actual val donationProgressEnabled: Boolean = false
    actual val downloadForegroundServiceEnabled: Boolean = false
    actual val customServerConnectionsEnabled: Boolean = false
}

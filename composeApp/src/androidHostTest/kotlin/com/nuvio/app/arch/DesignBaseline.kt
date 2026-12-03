package com.nuvio.app.arch

/**
 * Design-system ratchet baseline (DR-29, FORK-FIX-PLAN.md "The ratchet"): the fork's own uses of
 * raw Material components, frozen per file and category on a4ae5d3ab against upstream 322f59447.
 * Key: "<repo path>|<category>"; value: the fork's occurrences beyond upstream's own count.
 *
 * It ONLY SHRINKS. [DesignArchitectureTest] fails when a count goes up AND when a file is below its
 * line here, so the lane that fixes a file lowers or deletes its line in the same commit.
 * Never add or raise a line to silence the rule: use upstream's component instead.
 */
object DesignBaseline {
    val counts: Map<String, Int> = mapOf(
        // M1
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/epg/EpgRegionPicker.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/epg/EpgRegionPicker.kt|TextButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/epg/EpgRegionPicker.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/IptvHiddenItemsDialog.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/IptvHiddenItemsDialog.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/IptvHiddenItemsDialog.kt|TextButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/ManualRefreshRow.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/SetupCodeUi.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/SetupCodeUi.kt|TextButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamAddPlaylistPage.kt|IconButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamAddPlaylistPage.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamAddPlaylistPage.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamContentSettingsPage.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamContentSettingsPage.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamContentSettingsPage.kt|TextButton" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamContentSettingsPage.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamHubScreen.kt|IconButton" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamHubScreen.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/XtreamHubSearchUi.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/epg/GuideChannelPicker.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/iptv/epg/GuideChannelPicker.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/livetv/LivePauseUi.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/livetv/LiveTvScreen.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/livetv/LiveTvScreen.kt|Spinner" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/livetv/ProgrammeRecordSection.kt|TextButton" to 1,
        // M2
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/calendar/internal/CalendarScreen.kt|IconButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/calendar/internal/CalendarScreen.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/calendar/internal/CalendarScreen.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/RadarHomeSection.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/RadarHomeSection.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/RadarHomeSection.kt|TextButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/SportsHubScreen.kt|IconButton" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/SportsHubScreen.kt|Spinner" to 3,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/SportsHubScreen.kt|TextButton" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/SportsHubScreen.kt|Toggle" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/radar/alerts/SportsAlertBannerHost.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/recordings/internal/ui/RecordingsScreen.kt|IconButton" to 2,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/recordings/internal/ui/RecordingsScreen.kt|TextButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/recordings/internal/ui/RecordingsScreen.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/sportsdetail/api/GameDetailScreen.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/sportsdetail/internal/ui/GameDetailBlocks.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/sportsdetail/internal/ui/GameDetailBlocks.kt|TextButton" to 2,
        // M3
        "composeApp/src/commonMain/kotlin/com/nuvio/app/core/sources/DeviceSourceSettings.kt|AlertDialog" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/core/sources/DeviceSourceSettings.kt|TextButton" to 11,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/core/sources/DeviceSourceSettings.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/core/ui/Components.kt|TextButton" to 1, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/announcements/internal/AnnouncementCard.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/auth/AuthScreen.kt|Toggle" to 1, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/collection/CollectionEditorScreen.kt|IconButton" to 1, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/dev/DebugSyncBackendSwitch.kt|Spinner" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/dev/DebugSyncBackendSwitch.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryRecordingsButton.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/library/LibraryScreen.kt|IconButton" to 1, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/profiles/ProfileCopySettingsSheet.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/HomeSectionsSettings.kt|IconButton" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/HomeSectionsSettings.kt|Toggle" to 1,
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/NotificationsSettingsPage.kt|IconButton" to 2, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/ServerSignInSheet.kt|TextButton" to 4, // edit inside an upstream file
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/settings/TelemetrySettingsRows.kt|TextButton" to 1,
    )
}

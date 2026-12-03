package com.nuvio.app.features.iptv

import platform.Foundation.NSUserDefaults

internal actual object XtreamAccountStorage {
    private const val accountsKey = "xtream_accounts"

    actual fun loadAccountsJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("${accountsKey}_$profileId")

    actual fun saveAccountsJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "${accountsKey}_$profileId")
    }

    actual fun loadRecentsJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_live_recents_$profileId")

    actual fun saveRecentsJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_live_recents_$profileId")
    }

    actual fun loadRadarJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("radar_state_$profileId")

    actual fun saveRadarJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "radar_state_$profileId")
    }

    actual fun loadRadarFixturesJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("radar_fixtures_$profileId")

    actual fun saveRadarFixturesJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "radar_fixtures_$profileId")
    }

    actual fun loadRadarCatalogJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("radar_catalog_$profileId")
    actual fun saveRadarCatalogJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "radar_catalog_$profileId")
    }

    actual fun loadRefreshStateJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_refresh_state_$profileId")

    actual fun saveRefreshStateJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_refresh_state_$profileId")
    }

    actual fun loadHubSelectionJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_hub_selection_$profileId")

    actual fun saveHubSelectionJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_hub_selection_$profileId")
    }

    actual fun loadPlaylistSyncStateJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_sync_state_$profileId")

    actual fun savePlaylistSyncStateJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_sync_state_$profileId")
    }

    actual fun loadServerFailoverJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_server_failover_$profileId")

    actual fun saveServerFailoverJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_server_failover_$profileId")
    }

    actual fun loadManagedInfoJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_managed_info_$profileId")

    actual fun saveManagedInfoJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_managed_info_$profileId")
    }

    actual fun loadPinSuggestionsJson(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("xtream_pin_suggestions_$profileId")

    actual fun savePinSuggestionsJson(profileId: Int, json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "xtream_pin_suggestions_$profileId")
    }

    actual fun loadStreamQualityJson(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("live_stream_quality")

    actual fun saveStreamQualityJson(json: String) {
        NSUserDefaults.standardUserDefaults.setObject(json, forKey = "live_stream_quality")
    }
}

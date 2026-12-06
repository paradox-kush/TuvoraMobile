package com.nuvio.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Open this playlist's Live TV" (DR-40): a neutral request from the Settings pages (a playlist was just added or
 * paired) to the shell and the IPTV hub. The shell switches to the IPTV tab; the hub selects the playlist and its
 * Live TV section, then consumes the request. A global object, like [SettingsPageRequest], because iOS renders
 * Settings in its own Compose instance.
 */
object IptvHubRequest {
    private val _accountId = MutableStateFlow<String?>(null)
    val accountId: StateFlow<String?> = _accountId.asStateFlow()

    fun request(accountId: String) {
        _accountId.value = accountId
    }

    fun consume() {
        _accountId.value = null
    }
}

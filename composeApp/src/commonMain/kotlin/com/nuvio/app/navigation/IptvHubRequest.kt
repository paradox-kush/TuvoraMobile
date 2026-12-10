package com.nuvio.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Clock

/**
 * "Open this playlist's Live TV" (DR-40): a neutral request from the Settings pages (a playlist was just added or
 * paired) to the shell and the IPTV hub. The shell switches to the IPTV tab; the hub selects the playlist and its
 * Live TV section, then consumes the request. A global object, like [SettingsPageRequest], because iOS renders
 * Settings in its own Compose instance. A request nobody consumed within [IptvHubRequestPolicy.MAX_AGE_MS] is stale
 * and is dropped, so a hub composed much later never jumps on its own.
 */
object IptvHubRequest {
    data class Request(val accountId: String, val atMs: Long)

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    fun request(accountId: String, atMs: Long = Clock.System.now().toEpochMilliseconds()) {
        _request.value = Request(accountId, atMs)
    }

    fun consume() {
        _request.value = null
    }

    /** The current request when it is still fresh at [nowMs]; a stale one is dropped and null returned. */
    fun freshAccountId(nowMs: Long = Clock.System.now().toEpochMilliseconds()): String? {
        val r = _request.value ?: return null
        if (IptvHubRequestPolicy.isFresh(r.atMs, nowMs)) return r.accountId
        consume()
        return null
    }
}

/** How long a hub request stays honourable (the same 60 s the TV app uses). */
object IptvHubRequestPolicy {
    const val MAX_AGE_MS = 60_000L

    fun isFresh(atMs: Long, nowMs: Long): Boolean = nowMs - atMs in 0..MAX_AGE_MS
}

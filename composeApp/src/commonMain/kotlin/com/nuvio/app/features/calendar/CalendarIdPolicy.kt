package com.nuvio.app.features.calendar

import com.nuvio.app.core.contracts.OwnSourcePolicy
import com.nuvio.app.features.servers.ServerItemRef

/**
 * Fork: which ids upstream's calendar may fetch an episode schedule (or premiere) for. The schedule is read through
 * the add-ons' meta endpoints, so an id that embeds a provider's identity must never be asked: an IPTV id
 * (`xtream:{account}:…` holds the server, username or the M3U URL), any other own source's namespaced id, or a
 * signed-in media server's item. Pure; the own-source predicate is injected for tests.
 */
internal object CalendarIdPolicy {
    private const val IPTV_PREFIX = "xtream:"

    fun mayFetchSchedule(
        contentId: String,
        isOwnContentId: (String) -> Boolean = OwnSourcePolicy::isOwnContentId,
        isServerId: (String) -> Boolean = ServerItemRef::isServerId,
    ): Boolean {
        val id = contentId.trim()
        if (id.isEmpty()) return false
        if (id.startsWith(IPTV_PREFIX, ignoreCase = true)) return false
        return !isServerId(id) && !isOwnContentId(id)
    }
}

package com.nuvio.app.features.streams

/** What the stream list needs to re-order itself when "IPTV first" flips after the load began. */
data class StreamOrderContext(
    val installedOrder: List<String> = emptyList(),
    val preferredGroupIds: Set<String> = emptySet(),
    val iptvGroupIds: Set<String> = emptySet(),
    val iptvFirst: Boolean = false,
)

/**
 * F100 inline switch: "IPTV first" is shown at the top of a title's source list only when the list
 * currently holds both IPTV sources and add-on sources, i.e. where the order actually matters.
 */
object IptvFirstSwitchPolicy {

    fun shouldShow(groups: List<AddonStreamGroup>, iptvGroupIds: Set<String>): Boolean {
        if (iptvGroupIds.isEmpty()) return false
        val withStreams = groups.filter { it.streams.isNotEmpty() }
        val hasIptv = withStreams.any { it.addonId in iptvGroupIds }
        val hasAddon = withStreams.any { it.addonId !in iptvGroupIds }
        return hasIptv && hasAddon
    }

    /** Re-orders the already-loaded groups with the same selector the load path uses. */
    fun reorder(state: StreamsUiState, iptvFirst: Boolean): StreamsUiState {
        val context = state.orderContext ?: return state
        val ordered = StreamAutoPlaySelector.orderAddonStreams(
            groups = state.groups,
            installedOrder = context.installedOrder,
            preferredGroupIds = context.preferredGroupIds,
            iptvGroupIds = context.iptvGroupIds,
            iptvFirst = iptvFirst,
        )
        return state.copy(groups = ordered, orderContext = context.copy(iptvFirst = iptvFirst))
    }
}

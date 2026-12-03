package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals

/** F100: "Show IPTV sources first" reorders the source list and therefore autoplay. */
class IptvSourcesFirstOrderTest {

    private fun stream(addonName: String, addonId: String) = StreamItem(
        name = "$addonName 1080p",
        url = "https://cdn.example/$addonId.mp4",
        addonName = addonName,
        addonId = addonId,
    )

    private fun group(addonName: String, addonId: String) = AddonStreamGroup(
        addonName = addonName,
        addonId = addonId,
        streams = listOf(stream(addonName, addonId)),
    )

    private val torrentio = group("Torrentio", "addon:torrentio")
    private val other = group("Other", "addon:other")
    private val plugin = group("Plugin", "plugin:p")
    private val server = group("Server", "server:s")
    private val iptvA = group("Provider A", "xtream:a")
    private val iptvB = group("Provider B", "stalker:b")
    private val iptvIds = setOf(iptvA.addonId, iptvB.addonId)
    private val installedOrder = listOf("Torrentio", "Other")

    // Today's order: preferred server > add-ons by installed order > everything else.
    private val input = listOf(plugin, iptvA, other, iptvB, torrentio, server)

    private fun ids(groups: List<AddonStreamGroup>) = groups.map { it.addonId }

    @Test
    fun `iptv groups lead when the setting is on`() {
        val ordered = StreamAutoPlaySelector.orderAddonStreams(
            groups = input,
            installedOrder = installedOrder,
            iptvGroupIds = iptvIds,
            iptvFirst = true,
        )
        assertEquals(
            listOf("xtream:a", "stalker:b", "addon:torrentio", "addon:other", "plugin:p", "server:s"),
            ids(ordered),
            "IPTV first, then add-ons in installed order, then the rest",
        )
    }

    @Test
    fun `order is unchanged when the setting is off`() {
        val today = StreamAutoPlaySelector.orderAddonStreams(input, installedOrder)
        assertEquals(
            ids(today),
            ids(
                StreamAutoPlaySelector.orderAddonStreams(
                    groups = input,
                    installedOrder = installedOrder,
                    iptvGroupIds = iptvIds,
                    iptvFirst = false,
                ),
            ),
            "iptvFirst = false must be byte-identical to the order without the parameter",
        )
        assertEquals(
            listOf("addon:torrentio", "addon:other", "plugin:p", "xtream:a", "stalker:b", "server:s"),
            ids(today),
            "today's order pinned: add-ons by installed order then the rest in input order",
        )
    }

    @Test
    fun `iptv groups keep their relative order`() {
        val ordered = StreamAutoPlaySelector.orderAddonStreams(
            groups = listOf(torrentio, iptvB, iptvA),
            installedOrder = installedOrder,
            iptvGroupIds = iptvIds,
            iptvFirst = true,
        )
        assertEquals(listOf("stalker:b", "xtream:a", "addon:torrentio"), ids(ordered))
    }

    @Test
    fun `iptv first leads even a preferred media server`() {
        val ordered = StreamAutoPlaySelector.orderAddonStreams(
            groups = listOf(server, torrentio, iptvA),
            installedOrder = installedOrder,
            preferredGroupIds = setOf(server.addonId),
            iptvGroupIds = iptvIds,
            iptvFirst = true,
        )
        assertEquals(listOf("xtream:a", "server:s", "addon:torrentio"), ids(ordered))
    }

    @Test
    fun `autoplay picks an iptv stream first when the setting is on`() {
        fun firstAutoPlay(iptvFirst: Boolean): StreamItem? {
            val ordered = StreamAutoPlaySelector.orderAddonStreams(
                groups = input,
                installedOrder = installedOrder,
                iptvGroupIds = iptvIds,
                iptvFirst = iptvFirst,
            )
            return StreamAutoPlaySelector.selectAutoPlayStream(
                streams = ordered.flatMap { it.streams },
                mode = StreamAutoPlayMode.FIRST_STREAM,
                regexPattern = "",
                source = StreamAutoPlaySource.ALL_SOURCES,
                installedAddonNames = setOf("Torrentio", "Other"),
                selectedAddons = emptySet(),
                selectedPlugins = emptySet(),
            )
        }
        assertEquals("xtream:a", firstAutoPlay(true)?.addonId)
        assertEquals("addon:torrentio", firstAutoPlay(false)?.addonId)
    }
}

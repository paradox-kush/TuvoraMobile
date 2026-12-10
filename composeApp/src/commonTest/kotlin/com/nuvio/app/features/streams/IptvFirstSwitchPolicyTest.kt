package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** F100: the inline "IPTV first" switch shows only where the order matters, and re-orders in place. */
class IptvFirstSwitchPolicyTest {

    private fun group(addonName: String, addonId: String, withStreams: Boolean = true) = AddonStreamGroup(
        addonName = addonName,
        addonId = addonId,
        streams = if (withStreams) {
            listOf(StreamItem(name = "$addonName 1080p", url = "https://cdn.example/$addonId.mp4", addonName = addonName, addonId = addonId))
        } else {
            emptyList()
        },
        isLoading = !withStreams,
    )

    private val iptv = group("Provider A", "xtream:a")
    private val addon = group("Torrentio", "addon:torrentio")
    private val iptvIds = setOf("xtream:a")

    @Test
    fun `shows when both iptv and addon sources have streams`() {
        assertTrue(IptvFirstSwitchPolicy.shouldShow(listOf(addon, iptv), iptvIds))
    }

    @Test
    fun `hidden when only addon sources`() {
        assertFalse(IptvFirstSwitchPolicy.shouldShow(listOf(addon), iptvIds))
    }

    @Test
    fun `hidden when only iptv sources`() {
        assertFalse(IptvFirstSwitchPolicy.shouldShow(listOf(iptv), iptvIds))
    }

    @Test
    fun `hidden when there are no iptv groups at all`() {
        assertFalse(IptvFirstSwitchPolicy.shouldShow(listOf(addon), emptySet()))
    }

    @Test
    fun `a still loading empty lane does not count`() {
        val loadingAddon = group("Torrentio", "addon:torrentio", withStreams = false)
        assertFalse(IptvFirstSwitchPolicy.shouldShow(listOf(iptv, loadingAddon), iptvIds))
    }

    @Test
    fun `reorder moves iptv to the front and back`() {
        val context = StreamOrderContext(
            installedOrder = listOf("Torrentio"),
            iptvGroupIds = iptvIds,
            iptvFirst = false,
        )
        val state = StreamsUiState(groups = listOf(addon, iptv), orderContext = context)

        val on = IptvFirstSwitchPolicy.reorder(state, iptvFirst = true)
        assertEquals(listOf("xtream:a", "addon:torrentio"), on.groups.map { it.addonId }, "IPTV leads when switched on")
        assertTrue(on.orderContext?.iptvFirst == true, "context remembers the switch")

        val off = IptvFirstSwitchPolicy.reorder(on, iptvFirst = false)
        assertEquals(listOf("addon:torrentio", "xtream:a"), off.groups.map { it.addonId }, "add-ons lead again when off")
    }

    @Test
    fun `reorder without a context leaves the state alone`() {
        val state = StreamsUiState(groups = listOf(addon, iptv))
        assertEquals(state, IptvFirstSwitchPolicy.reorder(state, iptvFirst = true))
    }
}

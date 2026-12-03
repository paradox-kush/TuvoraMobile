package com.nuvio.app.features.iptv.overlay

import com.nuvio.app.core.telemetry.RecordingTelemetryPort
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadOutcome
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy.CatalogChannel
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * DS lane M1: the "Hidden channels & groups" list used to rebuild from `getOrDefault(emptyList())` catalog reads, so a
 * provider that failed made the list read "nothing hidden". A failed read must end the load as Failed (with Retry).
 */
class IptvHiddenItemsRebuildTest {

    private val bbc = "fp:v1:bbc"
    private val overlayWithHiddenChannel = OverlaySnapshot(channels = mapOf(bbc to ChannelOverlay(hidden = true)))

    @BeforeTest
    fun setUp() {
        BoundedLoad.stallOverrideMsForTests = 150L
        BoundedLoad.resetReportsForTests()
        TelemetryAccess.register(RecordingTelemetryPort { _, _ -> })
    }

    @AfterTest
    fun tearDown() {
        BoundedLoad.stallOverrideMsForTests = null
        TelemetryAccess.resetForTest()
    }

    private suspend fun load(readChannels: suspend () -> List<CatalogChannel>) =
        BoundedLoad.run(LoadSurface.SETTINGS, isEmpty = { it: List<IptvHiddenItemsPolicy.HiddenItem> -> it.isEmpty() }) {
            IptvHiddenItemsRebuild.rebuild(overlayWithHiddenChannel, readChannels, readCategories = { emptyList() })
        }

    @Test
    fun `a failed lineup read ends Failed and never as nothing hidden`(): Unit = runBlocking {
        val outcome = load { throw IllegalStateException("HTTP 503") }

        assertIs<LoadOutcome.Failed>(outcome, "an unreadable lineup must not read as 'nothing hidden'")
        assertEquals(LoadStatus.Failed(timedOut = false), outcome.status)
    }

    @Test
    fun `a readable lineup names the hidden channel`(): Unit = runBlocking {
        val outcome = load { listOf(CatalogChannel(bbc, "BBC One")) }

        assertEquals(LoadStatus.Loaded, outcome.status)
        assertEquals(listOf("BBC One"), outcome.valueOrNull()?.map { it.name })
    }

    @Test
    fun `nothing hidden reads no catalog and is Empty`(): Unit = runBlocking {
        val outcome = BoundedLoad.run(LoadSurface.SETTINGS, isEmpty = { it: List<IptvHiddenItemsPolicy.HiddenItem> -> it.isEmpty() }) {
            IptvHiddenItemsRebuild.rebuild(
                OverlaySnapshot(),
                readChannels = { error("must not read the lineup when nothing is hidden") },
                readCategories = { error("must not read the groups when nothing is hidden") },
            )
        }

        assertEquals(LoadStatus.Empty, outcome.status)
    }
}

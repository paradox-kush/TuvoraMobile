package com.nuvio.app.features.iptv.epg

import com.nuvio.app.core.telemetry.RecordingTelemetryPort
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadOutcome
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.content.EpgGuideChannelRow
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * DS lane M1: "Choose guide channel" read the guide with `getOrDefault(emptyList())`, so a failed read told the viewer
 * "No guide is loaded for this playlist". A failed read must end Failed (with Retry), never as "no guide".
 */
class GuidePickerOptionsTest {

    private val bbc = EpgGuideChannelRow(guideKey = "bbc1.uk", guideId = "bbc1.uk", name = "BBC One", sourceIndex = 0)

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

    @Test
    fun `a failed guide read ends Failed and never as no guide loaded`(): Unit = runBlocking {
        val outcome = BoundedLoad.run(LoadSurface.SETTINGS) {
            GuidePickerOptions.read("BBC") { _, _ -> throw IllegalStateException("database locked") }
        }

        assertIs<LoadOutcome.Failed>(outcome, "a failed read must not become 'No guide is loaded'")
        assertEquals(LoadStatus.Failed(timedOut = false), outcome.status)
    }

    @Test
    fun `a failing probe after an empty search is Failed too`(): Unit = runBlocking {
        val outcome = BoundedLoad.run(LoadSurface.SETTINGS) {
            GuidePickerOptions.read("zzz") { query, _ -> if (query.isEmpty()) error("database locked") else emptyList() }
        }

        assertIs<LoadOutcome.Failed>(outcome)
    }

    @Test
    fun `no match on a loaded guide still has a guide`(): Unit = runBlocking {
        val read = GuidePickerOptions.read("zzz") { query, _ -> if (query.isEmpty()) listOf(bbc) else emptyList() }

        assertEquals(emptyList(), read.options)
        assertTrue(read.hasGuide, "the probe found guide channels, so this is 'no match', not 'no guide'")
    }

    @Test
    fun `an empty store is no guide`(): Unit = runBlocking {
        val read = GuidePickerOptions.read("BBC") { _, _ -> emptyList() }

        assertFalse(read.hasGuide)
    }
}

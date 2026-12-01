package com.nuvio.app.core.telemetry

import com.nuvio.app.core.telemetry.api.ReportCategory
import com.nuvio.app.core.telemetry.api.ReportContext
import com.nuvio.app.core.telemetry.api.ReportResult
import com.nuvio.app.core.telemetry.api.ReportSurface
import com.nuvio.app.core.telemetry.api.TelemetryLabGate
import com.nuvio.app.core.telemetry.internal.LabSilentTelemetryHost
import com.nuvio.app.core.telemetry.internal.TelemetryRuntime
import com.nuvio.app.core.telemetry.internal.TelemetryService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * QA lab (owner decision 2026-12-01): with the lab flag present the app sends NO telemetry at all. Before this gate the
 * lab's nightly installs sent real first launches, errors and session summaries (hundreds of fake installs a fortnight).
 */
class TelemetryLabGateTest {

    @AfterTest
    fun reset() = TelemetryRuntime.resetForTest()

    @Test
    fun `only a literal 1 is the lab`() {
        assertTrue(TelemetryLabGate.isLab("1"))
        assertTrue(TelemetryLabGate.isLab(" 1\n"))
        assertFalse(TelemetryLabGate.isLab(null))
        assertFalse(TelemetryLabGate.isLab(""))
        assertFalse(TelemetryLabGate.isLab("0"))
        assertFalse(TelemetryLabGate.isLab("true"))
        assertFalse(TelemetryLabGate.isLab("11"))
    }

    @Test
    fun `the flag names stay what the lab sets`() {
        assertEquals("TUVORA_QA_LAB", TelemetryLabGate.ENV_VAR)
        assertEquals("debug.tuvora.qa_lab", TelemetryLabGate.ANDROID_PROPERTY)
    }

    private fun silentService(host: FakeTelemetryHost) =
        TelemetryService(LabSilentTelemetryHost(host), scope = CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `a lab service sends nothing even with the user's reports switch on`() = runTest {
        val host = FakeTelemetryHost(consent = true)
        val s = silentService(host)
        s.onSdkReady()
        s.emit("iptv_load", mapOf("surface" to "hub_categories", "outcome" to "timeout", "duration_ms" to 25_000L))
        s.reportError("player_error", mapOf("code" to "decoder"))
        s.reportException(IllegalStateException("boom"), emptyMap())
        s.emit("playback_started", mapOf("engine" to "exo", "kind" to "live"))
        s.onBackground()
        s.sendPendingCrash()
        assertTrue(host.sent.isEmpty(), "sent: ${host.sent.map { it.event }}")
        assertTrue(host.superProps.isEmpty(), "super properties registered: ${host.superProps}")
        assertEquals(0, host.flushes)
        assertFalse(s.consentEnabled())
    }

    @Test
    fun `a user report under the lab is refused not sent`() = runTest {
        val host = FakeTelemetryHost(consent = true)
        val s = silentService(host)
        val result = s.sendUserReport(ReportCategory.OTHER, ReportSurface.SETTINGS, ReportContext())
        assertEquals(ReportResult.ConsentOff, result)
        assertTrue(host.sent.isEmpty())
    }

    @Test
    fun `the local QA mirror still works under the lab`() {
        val host = FakeTelemetryHost().apply { qaMirrorEnabled = true }
        val silent = LabSilentTelemetryHost(host)
        assertTrue(silent.qaMirrorEnabled)
        silent.qaMirrorLine("x")
        assertEquals(listOf("x"), host.qaLines)
    }

    @Test
    fun `runtime start with the lab flag activates the gate and runs silent`() {
        val host = FakeTelemetryHost(consent = true)
        val s = TelemetryRuntime.start(host, qaLab = true)
        assertTrue(TelemetryLabGate.active)
        assertTrue(TelemetryRuntime.qaLab)
        s.reportError("player_error", mapOf("code" to "decoder"))
        assertTrue(host.sent.isEmpty())
    }

    @Test
    fun `runtime start without the flag is a normal user`() {
        val host = FakeTelemetryHost(consent = true)
        val s = TelemetryRuntime.start(host)
        assertFalse(TelemetryLabGate.active)
        s.reportError("player_error", mapOf("code" to "decoder"))
        assertEquals("player_error", host.sent.single().event)
    }
}

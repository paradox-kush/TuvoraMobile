package com.nuvio.app.core.rec

import android.app.Application
import com.nuvio.app.core.telemetry.api.TelemetryLabGate
import com.nuvio.app.core.telemetry.internal.TelemetryRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** QA lab: recommendation usage events leave the device too, so under the lab they are never collected or sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RecEventLabGateTest {
    @After
    fun reset() = TelemetryRuntime.resetForTest()

    @Test
    fun recEventsFollowTheUserSwitchOutsideTheLab() {
        TelemetryRuntime.resetForTest()
        assertEquals(RecEventSettings.enabled.value, RecEventSettings.isActive(Long.MAX_VALUE))
    }

    @Test
    fun recEventsNeverRunUnderTheLab() {
        TelemetryLabGate.activate()
        assertFalse(RecEventSettings.isActive(Long.MAX_VALUE))
    }
}

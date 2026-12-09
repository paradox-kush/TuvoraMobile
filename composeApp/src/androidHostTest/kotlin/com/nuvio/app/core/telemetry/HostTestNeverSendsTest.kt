package com.nuvio.app.core.telemetry

import android.app.Application
import android.content.Context
import android.os.Build
import com.nuvio.app.NuvioApplication
import com.nuvio.app.core.telemetry.internal.AndroidHostTestGate
import com.nuvio.app.core.telemetry.internal.AndroidPostHogSetup
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression: host tests that run the real NuvioApplication.onCreate set up the production PostHog SDK and shipped
 * `first_run_step` events from ~90 fake `robolectric` devices (2026-11-20 .. 12-09). A host test must never set it up.
 */
@RunWith(RobolectricTestRunner::class)
// sdk 34, not RecConsentStartupTest's 35: Robolectric keeps one sandbox (one set of statics) per SDK level, and the
// feature registry that onCreate fills is process-wide, so two onCreate runs in one sandbox collide.
@Config(sdk = [34], application = Application::class)
class HostTestNeverSendsTest {
    @Test
    fun `app start under Robolectric never sets up the PostHog SDK`() {
        val app = NuvioApplication()
        ReflectionHelpers.callInstanceMethod<Void>(app, "attach",
            ClassParameter.from(Context::class.java, RuntimeEnvironment.getApplication()))
        // Consent on: the leak happened for a default (opted-in) install, so this is the case that must stay silent.
        app.getSharedPreferences("nuvio_sentry_settings", Context.MODE_PRIVATE).edit().clear().commit()

        app.onCreate()

        assertFalse(AndroidPostHogSetup.isSetUp, "PostHog must never be set up under a host test")
    }

    @Test
    fun `the gate recognises Robolectric and no real device fingerprint`() {
        // Guards the assumption the gate rests on, across Robolectric upgrades.
        assertEquals(AndroidHostTestGate.ROBOLECTRIC_FINGERPRINT, Build.FINGERPRINT)
        assertTrue(AndroidHostTestGate.isHostTest(Build.FINGERPRINT))
        assertFalse(AndroidHostTestGate.isHostTest("google/oriole/oriole:15/AP4A.250105.002/12701944:user/release-keys"))
        assertFalse(AndroidHostTestGate.isHostTest(null))
        assertFalse(AndroidHostTestGate.isHostTest(""))
    }
}

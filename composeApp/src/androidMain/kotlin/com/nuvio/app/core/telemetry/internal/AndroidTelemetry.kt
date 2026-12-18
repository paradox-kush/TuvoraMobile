package com.nuvio.app.core.telemetry.internal

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.nuvio.app.core.telemetry.api.QaMirror
import com.nuvio.app.core.telemetry.api.TelemetryLabGate
import java.util.concurrent.atomic.AtomicReference

/**
 * Android start-up for Telemetry v2. [start] runs FIRST in `Application.onCreate` (before DI) so a crash during
 * startup still leaves a record. The uncaught-exception handler uses no coroutines, DI or blocking locks, never
 * throws, and always hands the crash on to whatever handler was installed before it (PostHog's, then the system's).
 */
object AndroidTelemetry {
    private val lastHandled = AtomicReference<Throwable?>(null)
    private var started = false

    fun start(app: Application) {
        if (started) return
        started = true
        // QA lab (`setprop debug.tuvora.qa_lab 1`), read before anything can send: the service runs silent and the
        // SDK is never set up (configurePostHog), so the lab's runs send nothing at all.
        val qaLab = TelemetryLabGate.isLab(AndroidProcFacts.readQaLabProperty())
        if (qaLab) Log.i(QaMirror.TAG, QA_LAB_LINE)
        // Host unit test (Robolectric): silent service, no SDK (configurePostHog), so a test run sends nothing.
        val host = AndroidTelemetryHost(app)
        TelemetryRuntime.start(if (isHostTest()) LabSilentTelemetryHost(host) else host, qaLab)
        installCrashHandler()
        trackForeground(app)
    }

    /**
     * Install (or re-install on top of the SDK's own handler, so ours runs outermost and writes the record
     * before the SDK's best-effort flush). Safe to call more than once: one throwable is recorded once.
     */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (lastHandled.getAndSet(error) !== error) {
                TelemetryRuntime.onUncaught(thread.name, error)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Every start-up SDK call, off Main and in order (TUVORA-ANDROID-TV-1V, see [SdkStartupLane]). */
    private val sdkLane = SdkStartupLane.newThread()

    /**
     * PostHog setup lives with the host so the SDK is named in one place. Returns at once: setup, the crash-handler
     * re-wrap and the super properties run on [sdkLane], never on Main.
     */
    fun configurePostHog(app: Application, crashReportsEnabled: Boolean) {
        // QA lab: no SDK at all. Its static calls are no-ops until set up, and the service's host is already silent.
        // Host unit test: never the production SDK (it would ship fake `robolectric` devices to the real project).
        if (TelemetryRuntime.qaLab || isHostTest()) {
            sdkLane.skip()
            return
        }
        sdkLane.begin {
            AndroidPostHogSetup.setup(app, crashReportsEnabled)
            // Re-wrap now that the SDK has installed its handler, then register super properties (needs a set-up SDK).
            installCrashHandler()
            TelemetryRuntime.service?.onSdkReady()
        }
    }

    /** Queued behind setup, so an opt change made during start-up lands after it and in order. */
    fun setOptIn(enabled: Boolean) {
        if (TelemetryRuntime.qaLab || isHostTest()) return
        sdkLane.submit { AndroidPostHogSetup.setOptIn(enabled) }
    }

    /** Runs [step] on the SDK lane after setup (work whose captures would be dropped before it). */
    fun afterSdkSetup(step: () -> Unit) = sdkLane.submit(step)

    /** Suspends until setup ran (or was skipped). */
    suspend fun awaitSdkSetup() = sdkLane.awaitSetUp()

    private fun isHostTest(): Boolean = AndroidHostTestGate.isHostTest(Build.FINGERPRINT)

    /** One logcat line (tag `TuvoraQa`) so the lab can assert the switch took: the app saw the flag and sends nothing. */
    private const val QA_LAB_LINE = """{"ev":"qa_lab","telemetry":"off"}"""

    private fun trackForeground(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) TelemetryRuntime.service?.onForeground()
            }
            override fun onActivityStopped(activity: Activity) {
                if (started > 0 && --started == 0 && !activity.isChangingConfigurations) {
                    TelemetryRuntime.service?.onBackground()
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}

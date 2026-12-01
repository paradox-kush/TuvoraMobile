package com.nuvio.app.core.telemetry.api

import kotlinx.atomicfu.atomic

/**
 * QA lab switch (owner decision 2026-12-01): an install the QA lab drives sends NO telemetry at all — no analytics, no
 * error or crash reports, no recommendation usage events. Nothing is tagged; nothing leaves the device.
 *
 * The lab sets the flag before the app's first launch and the platform entry point reads it before telemetry starts, so
 * not even the first event goes out. How the flag reaches the app is per OS (parity of behaviour, not implementation):
 * - Desktop (JVM), iPhone/iPad and Apple TV: environment variable [ENV_VAR] = `1`.
 * - Android phone and TV: system property [ANDROID_PROPERTY] = `1` (`adb shell setprop debug.tuvora.qa_lab 1` after
 *   boot). A property, not a file in the app's external dir: the lab's `pm clear` before each flow wipes that dir, and
 *   `debug.*` properties are settable by the adb shell user on user builds and readable by every app.
 *
 * [isLab] is the pure decision; [active] is the process-wide answer, set once by the telemetry start.
 */
object TelemetryLabGate {
    const val ENV_VAR = "TUVORA_QA_LAB"
    const val ANDROID_PROPERTY = "debug.tuvora.qa_lab"

    /** Only a literal `1` (surrounding blanks ignored) turns the lab mode on; anything else, or no value, is a user. */
    fun isLab(flagValue: String?): Boolean = flagValue?.trim() == "1"

    private val activeFlag = atomic(false)

    /** True when this process runs under the QA lab. Senders outside the telemetry service (rec events) check it. */
    val active: Boolean get() = activeFlag.value

    internal fun activate() { activeFlag.value = true }

    internal fun resetForTest() { activeFlag.value = false }
}

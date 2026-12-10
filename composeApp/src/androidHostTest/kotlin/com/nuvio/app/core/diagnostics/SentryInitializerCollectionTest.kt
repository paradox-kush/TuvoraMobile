package com.nuvio.app.core.diagnostics

import io.sentry.android.core.SentryAndroidOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pins what Android Sentry may collect and which crash signals it reports. */
class SentryInitializerCollectionTest {
    private fun configured(): SentryAndroidOptions =
        SentryAndroidOptions().also(SentryInitializer::configureCollection)

    @Test
    fun sendsNoUserDataIpScreenshotsOrViewHierarchy() {
        val options = configured()

        assertFalse(options.isSendDefaultPii, "default PII must stay off")
        assertEquals(false, options.dataCollection.userInfo, "user info and connection IP must not be collected")
        assertFalse(options.isAttachScreenshot, "screenshots can show a user's library or playlist")
        assertFalse(options.isAttachViewHierarchy, "the view hierarchy can carry on-screen text")
    }

    @Test
    fun reportsErrorsOnlyWithNoTracing() {
        val options = configured()

        assertEquals(0.0, options.tracesSampleRate, "tracing would spend the error quota")
        assertFalse(options.isEnableFramesTracking, "frame tracking is performance data, not errors")
    }

    @Test
    fun anrsCarryTheThreadDumpAndNativeCrashesComeFromTombstones() {
        val options = configured()

        assertTrue(options.isAttachAnrThreadDump, "the thread dump shows what blocked the main thread")
        assertTrue(options.isTombstoneEnabled, "Android 12+ native crashes are read from the tombstone")
        assertFalse(options.isReportHistoricalAnrs, "old ANRs from before install or opt-in must not flood the quota")
    }
}

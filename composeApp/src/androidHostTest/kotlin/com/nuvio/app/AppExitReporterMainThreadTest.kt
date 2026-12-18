package com.nuvio.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-TV-1H (TV; same code here): Application.onCreate called AppExitReporter.reportPendingExits, whose
 * beginRun read the run list with getSharedPreferences(..).getString ON MAIN and waited there for the
 * `app_exit_reporter` file to load (Background ANR). The entry points Main calls must touch that prefs file only on
 * the reporter's own threads.
 *
 * Red on the old code: beginRun / recordRoute / recordUiVisible called getSharedPreferences on the caller thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppExitReporterMainThreadTest {

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        val callerReads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())
        val offCallerAccess = CountDownLatch(1)
        lateinit var caller: Thread

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val current = Thread.currentThread()
            if (current === caller) callerReads += current else offCallerAccess.countDown()
            return super.getSharedPreferences(name, mode)
        }
    }

    @Test
    fun startupAndRunWritesNeverReadThePrefsFileOnTheCallingThread() {
        val context = RecordingContext(RuntimeEnvironment.getApplication())
        context.caller = Thread.currentThread()

        AppExitReporter.reportPendingExits(context)
        AppExitReporter.recordRoute(context, "home")
        AppExitReporter.recordUiVisible(context, true)
        AppExitReporter.recordPlaybackStarted(context, "live", "exo", "surface")
        AppExitReporter.recordPlaybackStopped(context)

        assertEquals(0, context.callerReads.size, "prefs reads on the calling (main) thread")
        assertTrue(context.offCallerAccess.await(5, TimeUnit.SECONDS), "the run is still recorded, off the calling thread")
    }
}

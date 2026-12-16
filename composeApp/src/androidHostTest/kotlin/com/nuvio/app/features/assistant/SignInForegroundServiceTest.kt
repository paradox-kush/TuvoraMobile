package com.nuvio.app.features.assistant

import android.app.Application
import com.nuvio.app.core.foreground.setForegroundTypeForTest
import com.nuvio.app.features.assistant.connection.internal.ShortServiceKeepAlive
import com.nuvio.app.features.assistant.connection.internal.SignInForegroundService
import com.nuvio.app.features.assistant.connection.internal.SignInServiceGate
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phone 1.28.0 crash (ForegroundServiceDidNotStartInTimeException, 3 users on Android 11/13/17 on day one): the
 * sign-in keep-alive is started with startForegroundService() and stopped with stopService() when the loopback
 * listener is disposed. A sign-in that ends (or is cancelled) before the service's first callback stopped a service
 * that never called startForeground(), and Android kills the app for that. The service must never be stopped from
 * outside before it has gone foreground: a stop that arrives early is handed to the service, which goes foreground
 * first and then stops itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInForegroundServiceTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val component get() = android.content.ComponentName(app, SignInForegroundService::class.java)

    /** A build that declares the keep-alive (full builds): the service is in the manifest and FOREGROUND_SERVICE is held. */
    @org.junit.Before
    fun declareService() {
        shadowOf(app).grantPermissions(android.Manifest.permission.FOREGROUND_SERVICE)
        shadowOf(app.packageManager).addOrUpdateService(
            android.content.pm.ServiceInfo().apply {
                name = SignInForegroundService::class.java.name
                packageName = app.packageName
                setForegroundTypeForTest(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            },
        )
    }

    @After
    fun reset() = SignInServiceGate.onDestroyed()

    @Test
    fun `a stop before the service started never stops it from outside`() {
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        keepAlive.stop()
        assertNull(shadowOf(app).nextStoppedService, "no stopService before the service went foreground")
    }

    @Test
    fun `an early stop is carried out by the service right after it goes foreground`() {
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        keepAlive.stop()
        val service = Robolectric.buildService(SignInForegroundService::class.java).create().get()
        val shadow = shadowOf(service)
        assertNotNull(shadow.lastForegroundNotification, "foreground first")
        assertTrue(shadow.isStoppedBySelf, "then stops itself")
    }

    @Test
    fun `a stop after the service went foreground stops it normally`() {
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        val service = Robolectric.buildService(SignInForegroundService::class.java).create().get()
        assertFalse(shadowOf(service).isStoppedBySelf, "still holding the process")
        keepAlive.stop()
        assertEquals(
            SignInForegroundService::class.java.name,
            shadowOf(app).nextStoppedService?.component?.className,
            "stopped from outside once foreground",
        )
    }

    @Test
    fun `a stop without a start does nothing`() {
        ShortServiceKeepAlive(app).stop()
        assertNull(shadowOf(app).nextStoppedService)
    }

    /**
     * TUVORA-ANDROID-PHONE-2 (1.29.1, Realme/vivo on Android 15/16): the browser opened right after
     * startForegroundService(), the OEM froze the backgrounded app before the service's onCreate ran, and Android
     * killed it for never calling startForeground(). Sign-in now waits for the service to go foreground first.
     */
    @Test
    fun `awaitStarted returns only once the service has gone foreground`() = runTest {
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { keepAlive.awaitStarted() }
        assertFalse(waiting.isCompleted, "still waiting: the service has not gone foreground")
        Robolectric.buildService(SignInForegroundService::class.java).create().get()
        waiting.await()
        assertTrue(waiting.isCompleted)
    }

    @Test
    fun `awaitStarted does not wait when the start was refused`() = runTest {
        SignInServiceGate.onStartRequested()
        SignInServiceGate.onStartRefused()
        ShortServiceKeepAlive(app).awaitStarted()
    }

    /**
     * TUVORA-ANDROID-PHONE-2: store (Play) builds strip FOREGROUND_SERVICE. Starting the keep-alive there left a
     * service that could never go foreground and Android killed the app 30 s later. No permission: no service.
     */
    @Test
    fun `without the foreground-service permission nothing is started`() = runTest {
        shadowOf(app).denyPermissions(android.Manifest.permission.FOREGROUND_SERVICE)
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        assertNull(shadowOf(app).nextStartedService, "no service in a build that cannot run one in the foreground")
        keepAlive.awaitStarted() // returns at once: nothing to wait for
        keepAlive.stop()
        assertNull(shadowOf(app).nextStoppedService)
    }

    /**
     * Store builds now keep FOREGROUND_SERVICE (the recorder needs it) but do not declare this service. The permission
     * alone must not start it: a service that is not there (or cannot go foreground) is never started.
     */
    @Test
    fun `a build that does not declare the service starts nothing even with FOREGROUND_SERVICE`() = runTest {
        shadowOf(app.packageManager).removeService(component)
        val keepAlive = ShortServiceKeepAlive(app)
        keepAlive.start()
        assertNull(shadowOf(app).nextStartedService, "no keep-alive where the manifest has none")
        withTimeout(1_000) { keepAlive.awaitStarted() }
    }

    /** startService() answers null when there is no such service: the sign-in must not wait the 3 s ready() bound for it. */
    @Test
    fun `when startService finds no service the wait is released at once`() = runTest {
        val noService = object : android.content.ContextWrapper(app) {
            override fun startService(service: android.content.Intent?): android.content.ComponentName? = null
        }
        val keepAlive = ShortServiceKeepAlive(noService)
        keepAlive.start()
        withTimeout(1_000) { keepAlive.awaitStarted() }
        keepAlive.stop()
        assertNull(shadowOf(app).nextStoppedService, "nothing to stop")
    }

    /**
     * B338 (TUVORA-ANDROID-PHONE-2/5, 21 crashes on 1.29.1): startForegroundService() makes Android kill the app if the
     * service has not called startForeground() in time, which some phones' freezers delay past the limit. The keep-alive
     * must use a plain startService(), which carries no such deadline; going back to startForegroundService() fails here.
     */
    @Test
    fun `the keep-alive starts with a plain startService never startForegroundService`() = runTest {
        var plainStarts = 0
        val guarded = object : android.content.ContextWrapper(app) {
            override fun startForegroundService(service: android.content.Intent?): android.content.ComponentName? =
                throw AssertionError("startForegroundService() can crash the app (B338); use startService()")
            override fun startService(service: android.content.Intent?): android.content.ComponentName? {
                plainStarts++
                return super.startService(service)
            }
        }
        ShortServiceKeepAlive(guarded).start()
        assertEquals(1, plainStarts, "the keep-alive must start with startService()")
    }
}

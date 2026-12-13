package com.nuvio.app.core.foreground

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.nuvio.app.features.recordings.internal.RecordingService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Store builds keep FOREGROUND_SERVICE for the recorder, so "the permission is granted" no longer says a given service
 * may go foreground (TUVORA-ANDROID-PHONE-2). The service must be declared and enabled, and on Android 14+ hold the
 * permission of its type.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundServiceAvailabilityTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val recorder = ComponentName(app, RecordingService::class.java)

    private fun declare(type: Int) = shadowOf(app.packageManager).addOrUpdateService(
        ServiceInfo().apply {
            name = RecordingService::class.java.name
            packageName = app.packageName
            setForegroundTypeForTest(type)
        },
    )

    @Before
    fun grantBase() = shadowOf(app).grantPermissions(Manifest.permission.FOREGROUND_SERVICE)

    @Test
    fun `each type asks for its own permission and shortService for none`() {
        assertEquals(listOf(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC), ForegroundServiceAvailability.typePermissions(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
        assertEquals(listOf(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK), ForegroundServiceAvailability.typePermissions(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK))
        assertEquals(emptyList(), ForegroundServiceAvailability.typePermissions(ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE))
    }

    @Test
    fun `a declared dataSync service with both permissions may go foreground`() {
        declare(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        shadowOf(app).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, ForegroundServiceAvailability.declaredType(app, RecordingService::class.java))
        assertTrue(ForegroundServiceAvailability.canRunInForeground(app, RecordingService::class.java))
    }

    @Test
    fun `FOREGROUND_SERVICE alone is not enough without the type permission`() {
        declare(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        shadowOf(app).denyPermissions(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK)
        assertFalse(ForegroundServiceAvailability.canRunInForeground(app, RecordingService::class.java))
    }

    @Test
    fun `a service the build does not declare never goes foreground`() {
        shadowOf(app.packageManager).removeService(recorder)
        shadowOf(app).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        assertNull(ForegroundServiceAvailability.declaredType(app, RecordingService::class.java))
        assertFalse(ForegroundServiceAvailability.canRunInForeground(app, RecordingService::class.java))
    }

    @Test
    fun `a disabled service never goes foreground`() {
        declare(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        shadowOf(app).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        app.packageManager.setComponentEnabledSetting(recorder, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0)
        assertFalse(ForegroundServiceAvailability.canRunInForeground(app, RecordingService::class.java))
    }

    @Test
    fun `without FOREGROUND_SERVICE nothing goes foreground`() {
        declare(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        shadowOf(app).grantPermissions(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        shadowOf(app).denyPermissions(Manifest.permission.FOREGROUND_SERVICE)
        assertFalse(ForegroundServiceAvailability.canRunInForeground(app, RecordingService::class.java))
    }
}

/** ServiceInfo keeps its type in a private field (getForegroundServiceType() only); tests set it reflectively. */
internal fun android.content.pm.ServiceInfo.setForegroundTypeForTest(type: Int) {
    val field = android.content.pm.ServiceInfo::class.java.declaredFields
        .first { it.name == "mForegroundServiceType" || it.name == "foregroundServiceType" }
    field.isAccessible = true
    field.setInt(this, type)
}

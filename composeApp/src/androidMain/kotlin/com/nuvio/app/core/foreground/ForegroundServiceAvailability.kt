package com.nuvio.app.core.foreground

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Whether a given service of this build may go foreground. Store (Play) builds keep FOREGROUND_SERVICE for the
 * recorder (dataSync) but remove the other foreground services from their manifest, so "FOREGROUND_SERVICE is granted"
 * no longer means "this service may go foreground" (TUVORA-ANDROID-PHONE-2: a service started with
 * startForegroundService() that cannot call startForeground() kills the app 30 s later).
 *
 * A service may go foreground when it is declared and enabled in the merged manifest, FOREGROUND_SERVICE is granted
 * (API 28+), and on API 34+ the permission of every type it declares is granted
 * (developer.android.com/develop/background-work/services/fgs/service-types). All of these are normal (install-time)
 * permissions, so each is granted exactly when the merged manifest declares it.
 */
object ForegroundServiceAvailability {

    /** The type-specific permissions Android 14+ requires for [types] (a bit set of `ServiceInfo.FOREGROUND_SERVICE_TYPE_*`). Pure. */
    fun typePermissions(types: Int): List<String> = buildList {
        if (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC != 0) add(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
        if (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK != 0) add(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK)
        if (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING != 0) add(Manifest.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING)
        // shortService needs no type permission.
    }

    /**
     * The foreground-service types the merged manifest declares for [service], 0 before API 29 (no types then); null when
     * the service is not declared (removed in this build) or is disabled.
     */
    fun declaredType(context: Context, service: Class<*>): Int? {
        val component = ComponentName(context, service)
        val info = try {
            @Suppress("DEPRECATION")
            context.packageManager.getServiceInfo(component, PackageManager.GET_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val setting = context.packageManager.getComponentEnabledSetting(component)
        val enabled = when (setting) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> info.enabled
            else -> false
        }
        if (!enabled) return null
        return if (Build.VERSION.SDK_INT >= 29) info.foregroundServiceType else 0
    }

    /** True when [service] is declared and enabled, and every permission its foreground start needs is granted. */
    fun canRunInForeground(context: Context, service: Class<*>): Boolean {
        val types = declaredType(context, service) ?: return false
        if (Build.VERSION.SDK_INT >= 28 && !granted(context, Manifest.permission.FOREGROUND_SERVICE)) return false
        if (Build.VERSION.SDK_INT >= 34 && !typePermissions(types).all { granted(context, it) }) return false
        return true
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

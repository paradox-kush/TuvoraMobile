package com.nuvio.app.core.sync

import co.touchlab.kermit.Logger
import com.nuvio.app.core.build.AppVersionConfig
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Tells the account which device this is, so the Devices list in the web dashboard can say
 * "Kush's iPhone" instead of "Phone or tablet".
 *
 * The server already learns that a device exists from the origin client id stamped on every push;
 * this adds the human name, which nothing else can supply, and keeps `last_seen` fresh for an app that
 * stays open without pushing. It is the device row's single writer from the app (upstream's
 * register_current_device is not called). Best-effort: when [DeviceReportPolicy] says it is due
 * (sign-in, then at most every 15 min on foreground), failures swallowed, and nothing waits on it.
 */
object SyncDeviceReporter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("SyncDeviceReporter")

    private val stateLock = SynchronizedObject()
    private var lastReport: LastReport? = null

    private class LastReport(val clientId: String, val atMs: Long)

    /**
     * Sends `report_device` when [DeviceReportPolicy] says it is due. Call when the account syncs and
     * whenever the app comes to the front; repeat calls inside the window are no-ops.
     */
    internal fun reportIfDue(nowMs: Long = EpisodeReleaseDatePlatform.nowEpochMs()) {
        val signedIn = SyncSession.hasAccount()
        val hasToken = SyncSession.hasLiveAccessToken()
        // Read the id only with a session: the policy would skip anyway, and the id is account-scoped.
        val clientId = if (signedIn && hasToken) SyncClientIdentity.currentClientId() else null
        val claim = synchronized(stateLock) {
            val last = lastReport?.takeIf { it.clientId == clientId }?.atMs
            if (clientId != null && DeviceReportPolicy.shouldReport(last, nowMs, signedIn, hasToken)) {
                LastReport(clientId, nowMs).also { lastReport = it }
            } else {
                null
            }
        } ?: return

        scope.launch {
            runCatching {
                SupabaseProvider.client.postgrest.rpc(
                    "report_device",
                    reportDeviceParams(claim.clientId, syncDeviceName(), AppVersionConfig.VERSION_NAME),
                )
                log.d { "reported device name" }
            }.onFailure { e ->
                // An older backend without the RPC, or simply offline. The device is already listed by its
                // sync traffic, just without a name.
                // Forget the claim so the next foreground tries again (not a retry loop).
                synchronized(stateLock) { if (lastReport === claim) lastReport = null }
                log.d(e) { "device name report failed (harmless)" }
            }
        }
    }

    /** Forget the last report so the next sign-in reports again. */
    fun clearAccountState() {
        synchronized(stateLock) { lastReport = null }
    }
}

/** Arguments of the `report_device` RPC. `p_app_version` lets the backend split devices by app version. */
internal fun reportDeviceParams(clientId: String, deviceName: String, appVersion: String): JsonObject = buildJsonObject {
    put("p_client_id", clientId)
    put("p_device_name", deviceName)
    put("p_platform", MOBILE_SYNC_PLATFORM)
    put("p_app_version", appVersion)
}

/**
 * A name for this device that a person would recognise. Android has no user-set name to read on a
 * phone, so it's the hardware model; iOS has UIDevice.name.
 */
internal expect fun syncDeviceName(): String

package com.nuvio.app.features.iptv.stalker

/**
 * UX146 — the Stalker form's optional box-identity fields (serial, device ids, signature, model,
 * hardware, portal login) sit under an "Advanced" disclosure that starts closed. It opens by itself
 * when any of them already holds a value, so an edit never hides what was saved. Collapsing only
 * hides the fields; their state is owned by the form and is never cleared or dropped on save.
 * Pure, so every platform's form (and the tvOS SwiftUI mirror) applies the same rule.
 */
object StalkerIdentityDisclosure {
    fun startsOpen(
        serial: String?,
        deviceId: String?,
        deviceId2: String?,
        deviceIdMode: StalkerDeviceIdMode,
        sendDeviceId: Boolean,
        signature: String?,
        stbModel: String?,
        hwVersion: String?,
        portalUsername: String?,
        portalPassword: String?,
    ): Boolean =
        deviceIdMode != StalkerDeviceIdMode.AUTOMATIC ||
            !sendDeviceId ||
            listOf(serial, deviceId, deviceId2, signature, stbModel, hwVersion, portalUsername, portalPassword)
                .any { !it.isNullOrBlank() }
}

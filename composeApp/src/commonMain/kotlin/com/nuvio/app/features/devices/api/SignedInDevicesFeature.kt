package com.nuvio.app.features.devices.api

import com.nuvio.app.core.contracts.SignedInDevicesSection
import com.nuvio.app.features.devices.internal.SignedInDevicesSectionImpl

/**
 * Signed-in devices (fork feature, absent upstream): the account's live sessions with "Sign out" for each.
 * The composition root registers [settingsSection] into [com.nuvio.app.core.contracts.SignedInDevicesSectionAccess].
 * Backend contract: nuvio-backend 20261210180000_signed_in_devices.sql (list_my_sessions / revoke_my_session).
 */
object SignedInDevicesFeature {
    val settingsSection: SignedInDevicesSection get() = SignedInDevicesSectionImpl
}

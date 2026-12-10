package com.nuvio.app.core.contracts

import androidx.compose.runtime.Composable

/**
 * Settings › Account › "Signed-in devices" (fork feature features/devices, registered by FeatureWiring).
 *
 * The Account page is upstream's; it only asks this section to draw itself for a signed-in, non-guest account,
 * and hands it the page's own sign-out (with its confirm), which is what the current device's row does.
 * No-op default: null until the feature registers, and then the section simply is not drawn.
 */
interface SignedInDevicesSection {
    @Composable
    fun SignedInDevices(isTablet: Boolean, onSignOutThisDevice: () -> Unit)
}

object SignedInDevicesSectionAccess {
    private var section: SignedInDevicesSection? = null
    fun register(s: SignedInDevicesSection) { section = s }
    fun current(): SignedInDevicesSection? = section
    fun resetForTest() { section = null }
}

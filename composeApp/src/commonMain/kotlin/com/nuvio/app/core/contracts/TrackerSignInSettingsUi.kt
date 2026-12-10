package com.nuvio.app.core.contracts

import androidx.compose.runtime.Composable

/**
 * UI slot (Invariant S): the fork's "Keep tracker sign-ins in my Tuvora account" row inside the upstream Tracking
 * settings page, which must not import the fork feature. No-op default: nothing renders.
 * (Compose file: tvosCore excludes it; Apple TV draws its own row in SwiftUI.)
 */
interface TrackerSignInSettingsSection {
    @Composable
    fun Content(isTablet: Boolean)
}

object TrackerSignInSettingsSectionAccess {
    private var section: TrackerSignInSettingsSection? = null

    fun register(s: TrackerSignInSettingsSection) {
        section = s
    }

    fun current(): TrackerSignInSettingsSection? = section
}

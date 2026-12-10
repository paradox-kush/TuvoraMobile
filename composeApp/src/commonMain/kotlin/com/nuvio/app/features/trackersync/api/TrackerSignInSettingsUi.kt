package com.nuvio.app.features.trackersync.api

import androidx.compose.runtime.Composable
import com.nuvio.app.core.contracts.TrackerSignInSettingsSection
import com.nuvio.app.features.trackersync.internal.TrackerSignInSettingsRow

/**
 * The Compose settings row (phone, iPad, Desktop). A separate (Compose) file so tvosCore excludes it and the logic API
 * stays free of Compose for Apple TV.
 */
object TrackerSignInSettingsUi {
    fun section(settings: TrackerSignInSettings): TrackerSignInSettingsSection = object : TrackerSignInSettingsSection {
        @Composable
        override fun Content(isTablet: Boolean) = TrackerSignInSettingsRow(settings, isTablet)
    }
}

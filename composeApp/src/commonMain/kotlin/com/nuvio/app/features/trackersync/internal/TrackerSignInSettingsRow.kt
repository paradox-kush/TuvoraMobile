package com.nuvio.app.features.trackersync.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSection
import com.nuvio.app.features.settings.SettingsSwitchRow
import com.nuvio.app.features.trackersync.api.TrackerKeepStatus
import com.nuvio.app.features.trackersync.api.TrackerSignInSettings

/**
 * Settings > Tracking: one switch, per profile, default off (phone, iPad; Desktop ports it). Thin: reads the state
 * holder and calls its actions. A failed read or save says so and offers Retry (DR-46), never shows as "off".
 */
@Composable
internal fun TrackerSignInSettingsRow(settings: TrackerSignInSettings, isTablet: Boolean) {
    // Opening the page is the event that reads the setting (and picks up a sign-in another device kept).
    LaunchedEffect(settings) { settings.refresh() }
    val view by settings.view.collectAsStateWithLifecycle()
    val status = view.status
    SettingsSection(title = TrackerSignInCopy.SECTION, isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsSwitchRow(
                title = TrackerSignInCopy.TITLE,
                description = TrackerSignInCopy.description(view),
                checked = (status as? TrackerKeepStatus.Ready)?.enabled == true,
                enabled = view.accountSignedIn && status is TrackerKeepStatus.Ready && !view.saving,
                isTablet = isTablet,
                onCheckedChange = settings::setEnabled,
            )
            if (view.accountSignedIn && status is TrackerKeepStatus.Failed) {
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = TrackerSignInCopy.RETRY,
                    description = null,
                    isTablet = isTablet,
                    onClick = settings::refresh,
                )
            }
        }
    }
}

package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.chat.RecentChatsUi
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSection
import com.nuvio.app.features.settings.SettingsSwitchRow

/**
 * Settings › Assistant (PATTERN §7), drawn inside the Ask sheet with upstream's settings rows (D2/D3, C3): the
 * device's "Assistant" switch (show or hide Ask), the ChatGPT connection, Connect a TV, the chats, and "Use this
 * profile's watch history". Thin: every row calls back.
 */
@Composable
internal fun AskSettingsPage(
    state: AssistantPanelState,
    isTablet: Boolean,
    canConnectTv: Boolean,
    shownOnDevice: Boolean,
    onShownOnDevice: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onManageUsage: () -> Unit,
    onConnectTv: () -> Unit,
    onDisconnect: () -> Unit,
    onRecentChats: () -> Unit,
    onDeleteChats: () -> Unit,
    onWatchSharing: (Boolean) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val connected = state.connection as? ConnectionUi.SignedIn
    val chatCount = (state.recent as? RecentChatsUi.Loaded)?.chats?.size
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = tokens.spacing.controlGap),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sectionGap),
    ) {
        SettingsSection(title = PhoneAskCopy.SETTINGS_GROUP_ASSISTANT, isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = PhoneAskCopy.SETTINGS_SHOW_TITLE,
                    description = PhoneAskCopy.SETTINGS_SHOW_BODY,
                    checked = shownOnDevice,
                    isTablet = isTablet,
                    onCheckedChange = onShownOnDevice,
                )
            }
        }
        SettingsSection(title = PhoneAskCopy.SETTINGS_GROUP_CHATGPT, isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                if (connected != null) {
                    SettingsNavigationRow(
                        title = PhoneAskCopy.STATUS_CONNECTED,
                        description = connected.email?.let { "${AssistantCopy.SIGNED_IN_AS} $it" },
                        isTablet = isTablet,
                        onClick = onManageUsage,
                    )
                    SettingsGroupDivider(isTablet)
                    SettingsNavigationRow(title = AssistantCopy.MANAGE_USAGE, description = null, isTablet = isTablet, onClick = onManageUsage)
                    if (canConnectTv) {
                        SettingsGroupDivider(isTablet)
                        SettingsNavigationRow(title = AssistantCopy.CONNECT_A_TV, description = null, isTablet = isTablet, onClick = onConnectTv)
                    }
                    SettingsGroupDivider(isTablet)
                    SettingsNavigationRow(title = AssistantCopy.DISCONNECT, description = null, isTablet = isTablet, onClick = onDisconnect)
                } else {
                    SettingsNavigationRow(
                        title = if (state.connection == ConnectionUi.Expired) PhoneAskCopy.STATUS_SIGNED_OUT else PhoneAskCopy.STATUS_NOT_CONNECTED,
                        description = AssistantCopy.CONTINUE_WITH_CHATGPT,
                        isTablet = isTablet,
                        onClick = onConnect,
                    )
                }
            }
        }
        SettingsSection(title = PhoneAskCopy.SETTINGS_GROUP_CHATS, isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = AssistantCopy.RECENT_CHATS,
                    description = chatCount?.let { if (it == 0) PhoneAskCopy.RECENT_CHATS_NONE else PhoneAskCopy.recentChatsCount(it) },
                    isTablet = isTablet,
                    onClick = onRecentChats,
                )
                SettingsGroupDivider(isTablet)
                SettingsNavigationRow(
                    title = AssistantCopy.DELETE_CHATS,
                    description = if (chatCount == 0) PhoneAskCopy.NO_CHATS_TO_DELETE else PhoneAskCopy.DELETE_CHATS_DESCRIPTION,
                    enabled = chatCount != 0,
                    isTablet = isTablet,
                    onClick = onDeleteChats,
                )
            }
        }
        SettingsSection(title = PhoneAskCopy.SETTINGS_GROUP_DATA, isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = AssistantCopy.SETTINGS_WATCH_TITLE,
                    description = AssistantCopy.SETTINGS_WATCH_BODY,
                    checked = state.watchSharingOn,
                    isTablet = isTablet,
                    onCheckedChange = onWatchSharing,
                )
            }
        }
    }
}

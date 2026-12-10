package com.nuvio.app.features.devices.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.contracts.SignedInDevicesSection
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.shimmer
import com.nuvio.app.features.iptv.LoadStatus
import com.nuvio.app.features.iptv.rememberEffectiveLoadStatus
import com.nuvio.app.features.settings.SettingsGroup
import com.nuvio.app.features.settings.SettingsGroupDivider
import com.nuvio.app.features.settings.SettingsNavigationRow
import com.nuvio.app.features.settings.SettingsSection

/**
 * Settings › Account › Signed-in devices (phone, tablet, desktop). Built only from existing components:
 * settings section + group (D2) of list rows (D3), the confirm dialog (E2, destructive: signing a device out
 * cannot be undone, DR-23), a shimmer while loading and the error state with Retry (F5) inside the group.
 */
internal object SignedInDevicesSectionImpl : SignedInDevicesSection {
    @Composable
    override fun SignedInDevices(isTablet: Boolean, onSignOutThisDevice: () -> Unit) {
        SignedInDevicesContent(SignedInDevicesHolder.controller, isTablet, onSignOutThisDevice)
    }
}

@Composable
private fun SignedInDevicesContent(
    controller: SignedInDevicesController,
    isTablet: Boolean,
    onSignOutThisDevice: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    // One load per appearance of the Account page; Retry and a sign-out re-ask. No timer.
    LaunchedEffect(controller) { controller.load() }
    val status = rememberEffectiveLoadStatus(state.status)
    val tokens = MaterialTheme.nuvio

    SettingsSection(title = SignedInDevicesCopy.SECTION_TITLE, isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            when (status) {
                is LoadStatus.Idle, is LoadStatus.Loading -> {
                    repeat(2) { index ->
                        if (index > 0) SettingsGroupDivider(isTablet = isTablet)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 14.dp),
                        ) {
                            Spacer(Modifier.fillMaxWidth(0.5f).height(18.dp).shimmer().background(tokens.colors.shimmer))
                            Spacer(Modifier.height(6.dp))
                            Spacer(Modifier.fillMaxWidth(0.35f).height(14.dp).shimmer().background(tokens.colors.shimmer))
                        }
                    }
                }
                is LoadStatus.Failed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = SignedInDevicesCopy.LOAD_FAILED_TITLE,
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.colors.textPrimary,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (status.timedOut) SignedInDevicesCopy.LOAD_TIMED_OUT_BODY else SignedInDevicesCopy.LOAD_FAILED_BODY,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                        )
                        Spacer(Modifier.height(12.dp))
                        NuvioPrimaryButton(text = SignedInDevicesCopy.RETRY, onClick = controller::load)
                    }
                }
                is LoadStatus.Empty -> {
                    Text(
                        text = SignedInDevicesCopy.EMPTY,
                        modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textMuted,
                    )
                }
                is LoadStatus.Loaded -> {
                    state.devices.forEachIndexed { index, device ->
                        if (index > 0) SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = device.name,
                            description = device.detail,
                            isTablet = isTablet,
                            trailingContent = {
                                Text(
                                    text = SignedInDevicesCopy.SIGN_OUT,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.colors.danger,
                                    fontWeight = FontWeight.Medium,
                                )
                            },
                            onClick = { controller.select(device, onSignOutThisDevice) },
                        )
                    }
                }
            }
        }
    }

    val pending = state.pendingRevoke
    NuvioStatusModal(
        title = pending?.let { SignedInDevicesCopy.confirmTitle(it.name) }.orEmpty(),
        message = listOfNotNull(SignedInDevicesCopy.CONFIRM_BODY, state.revokeError).joinToString("\n\n"),
        isVisible = pending != null,
        isBusy = state.revoking,
        destructive = true,
        confirmText = SignedInDevicesCopy.SIGN_OUT,
        dismissText = SignedInDevicesCopy.CANCEL,
        onConfirm = { controller.confirmRevoke(onSignOutThisDevice) },
        onDismiss = controller::cancelRevoke,
    )
}

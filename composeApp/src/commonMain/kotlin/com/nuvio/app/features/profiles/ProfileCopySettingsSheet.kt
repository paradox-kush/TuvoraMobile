package com.nuvio.app.features.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyUiState
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * NuvioTV's "Copy Settings to <profile>" dialog (ProfileSettingsCopyDialogs.kt) as a phone/desktop sheet:
 * pick the source, choose whether missing API keys come along, read what is and is not copied, then confirm.
 * A failure stays here with its reason and the button becomes Retry. Pure UI over [ProfileCopyUiState].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileCopySettingsSheet(
    state: ProfileCopyUiState,
    onSelectSource: (Int) -> Unit,
    onToggleApiKeys: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val target = state.target ?: return
    NuvioModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                text = stringResource(Res.string.profile_copy_settings_title, target.name),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(Res.string.profile_copy_settings_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(Res.string.profile_copy_settings_from),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.sources.forEach { source ->
            NuvioBottomSheetActionRow(
                title = if (source.isPrimary) stringResource(Res.string.profile_copy_settings_primary_source, source.name) else source.name,
                icon = if (source.profileId == state.selectedSourceId) Icons.Rounded.CheckCircle else Icons.Rounded.Person,
                selected = source.profileId == state.selectedSourceId,
                onClick = { onSelectSource(source.profileId) },
            )
        }
        NuvioBottomSheetDivider(Modifier.padding(vertical = 8.dp))
        NuvioBottomSheetActionRow(
            title = stringResource(
                if (state.copyApiKeys) Res.string.profile_copy_settings_credentials_on
                else Res.string.profile_copy_settings_credentials_off,
            ),
            // DS fork fix (DR-29): upstream's sheet row shows the on state itself (selected + check),
            // instead of a raw Switch; it ignores taps while a copy runs, as the Switch did.
            icon = if (state.copyApiKeys) Icons.Rounded.CheckCircle else Icons.Rounded.Key,
            selected = state.copyApiKeys,
            onClick = { if (!state.isCopying) onToggleApiKeys() },
        )
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(
                text = stringResource(Res.string.profile_copy_settings_details),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.failure?.let { failure ->
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(failure.message()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !state.isCopying,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) { Text(stringResource(Res.string.action_cancel)) }
                Button(
                    onClick = onConfirm,
                    enabled = state.canCopy,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        stringResource(
                            when {
                                state.isCopying -> Res.string.profile_copy_settings_copying
                                state.failure != null -> Res.string.profile_copy_settings_retry
                                else -> Res.string.profile_copy_settings_action
                            },
                        ),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

internal fun ProfileCopyFailure.message(): StringResource = when (this) {
    ProfileCopyFailure.SignInRequired -> Res.string.profile_copy_settings_error_sign_in
    ProfileCopyFailure.SourceHasNoSettings -> Res.string.profile_copy_settings_error_no_settings
    ProfileCopyFailure.RateLimited -> Res.string.profile_copy_settings_error_rate_limited
    ProfileCopyFailure.TimedOut -> Res.string.profile_copy_settings_error_timeout
    ProfileCopyFailure.Unavailable -> Res.string.profile_copy_settings_error
}

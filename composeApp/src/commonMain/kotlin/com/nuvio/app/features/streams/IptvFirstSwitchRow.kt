package com.nuvio.app.features.streams

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.settings.SettingsSwitchRow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.streams_iptv_first
import org.jetbrains.compose.resources.stringResource

/**
 * F100 inline "IPTV first" switch at the top of a source list. Same setting as Settings → Playback,
 * drawn with the app's own settings switch row (DR-29: no raw Material toggle in fork UI).
 * Draws nothing unless [IptvFirstSwitchPolicy] says the list mixes IPTV and add-on sources.
 */
@Composable
internal fun IptvFirstSwitchRow(
    uiState: StreamsUiState,
    onCheckedChange: ((Boolean) -> Unit)?,
    @Suppress("UNUSED_PARAMETER") modifier: Modifier = Modifier,
) {
    if (onCheckedChange == null || !uiState.showIptvFirstSwitch) return
    SettingsSwitchRow(
        title = stringResource(Res.string.streams_iptv_first),
        checked = uiState.orderContext?.iptvFirst == true,
        isTablet = false,
        horizontalPadding = 12.dp,
        onCheckedChange = onCheckedChange,
    )
}

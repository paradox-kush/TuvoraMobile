package com.nuvio.app.features.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.nuvio.app.core.ui.NuvioIconActionButton
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.calendar_open
import org.jetbrains.compose.resources.stringResource

/** Library header shortcut to the Calendar, drawn like upstream's Downloads button beside it. */
@Composable
internal fun LibraryCalendarButton(onClick: () -> Unit) {
    NuvioIconActionButton(
        icon = Icons.Rounded.CalendarMonth,
        contentDescription = stringResource(Res.string.calendar_open),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = onClick,
    )
}

package com.nuvio.app.features.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_auth_age_terms_confirmation
import nuvio.composeapp.generated.resources.compose_auth_terms_link
import org.jetbrains.compose.resources.stringResource

/** Upstream's auth primary-button text colour (private in `AuthScreen.kt`), used for the checkmark. */
private val AuthCheckmark = Color(0xFF111111)

/**
 * The sign-up 18+/Terms acknowledgement. A fork addition, kept out of upstream's `AuthScreen.kt`
 * (DR-29). It is a consent checkbox, so it follows upstream's own consent row
 * (`TrackingAddonConsentDialog`): the whole row toggles with `Role.Checkbox` and the box itself is
 * display-only, in the auth screen's palette.
 */
@Composable
internal fun AuthTermsAcknowledgement(
    checked: Boolean,
    scale: Float,
    onCheckedChange: (Boolean) -> Unit,
    onTermsClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = AuthTextPrimary,
                    checkmarkColor = AuthCheckmark,
                    uncheckedColor = AuthTextSecondary,
                ),
            )
            Text(
                text = stringResource(Res.string.compose_auth_age_terms_confirmation),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = AuthTextSecondary,
                    fontSize = (13f * scale).sp,
                    lineHeight = (18f * scale).sp,
                    fontWeight = FontWeight.Normal,
                ),
            )
        }
        Spacer(modifier = Modifier.width(4.dp * scale))
        Text(
            text = stringResource(Res.string.compose_auth_terms_link),
            modifier = Modifier.clickable(onClick = onTermsClick),
            style = MaterialTheme.typography.bodyMedium.copy(
                color = AuthTextPrimary,
                fontSize = (13f * scale).sp,
                lineHeight = (18f * scale).sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}

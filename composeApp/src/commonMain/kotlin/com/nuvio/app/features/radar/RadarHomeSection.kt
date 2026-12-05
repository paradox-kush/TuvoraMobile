package com.nuvio.app.features.radar

import com.nuvio.app.core.contracts.SportsReplay

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioShelfSection
import com.nuvio.app.core.ui.NuvioViewAllPillSize
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioTokens

/**
 * The Sports Centre's only home-screen presence (R3, slim by design):
 *  - one-time opt-in dialog when a featured event (World Cup…) is in its window
 *  - the featured match rail once accepted — cards open the channel-matching sheet
 *  - a dismissible "set up Radar" promo card until the user follows something
 * Everything else lives in the Sports tab.
 */
@Composable
fun RadarHomeSection(
    onOpenSportsTab: () -> Unit,
    onPlayChannel: (String) -> Unit,
    onAddPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenRecording: (String) -> Unit = {},
    onPlayReplay: (SportsReplay) -> Unit = {},
) {
    val state by RadarRepository.uiState.collectAsStateWithLifecycle()
    // Current time, plus one local re-render when a delayed score falls due (no network, only while RESUMED).
    val nowMs = rememberScoreNowMs(state)
    val featured = state.activeFeatured(nowMs).firstOrNull()
    var sheetFixture by remember { mutableStateOf<RadarFixture?>(null) }
    // Outside-tap/back is NOT an answer: hide for this session only, ask again next launch.
    // (Another dialog stacking above ours — e.g. the updater — would otherwise silently
    // persist "declined" when the user taps through to it.)
    var optInHiddenThisSession by remember { mutableStateOf(false) }

    val optInPending = featured != null &&
        (state.prefs.featuredEventId != featured.id || state.prefs.optInState == RadarOptIn.UNSET)
    val optedIn = featured != null &&
        state.prefs.featuredEventId == featured.id && state.prefs.optInState == RadarOptIn.ACCEPTED

    Column(modifier = modifier) {
        if (featured != null && optedIn) {
            val fixtures = state.upcoming(listOf(featured.leagueId), nowMs, cap = 16)
            if (fixtures.isNotEmpty()) {
                // Upstream's Home shelf (catalog H4, K1): its header and view-all pill, not a bespoke row and text button.
                NuvioShelfSection(
                    title = featured.title,
                    entries = fixtures,
                    headerHorizontalPadding = NuvioTokens.Space.s16,
                    rowContentPadding = PaddingValues(horizontal = NuvioTokens.Space.s16),
                    onViewAllClick = onOpenSportsTab,
                    viewAllPillSize = NuvioViewAllPillSize.Compact,
                    key = { it.id ?: it.hashCode().toString() },
                ) { fx ->
                    MatchCard(
                        fx,
                        live = state.isLive(fx, nowMs),
                        onClick = { sheetFixture = fx },
                        liveScore = fx.id?.let { state.liveScores[it] },
                        scores = state.scoreSlots(fx, nowMs),
                    )
                }
            }
        }

        if (state.follows.isEmpty() && !state.prefs.promoDismissed) {
            // NuvioSurfaceCard + NuvioPrimaryButton = the app's card/CTA building blocks
            // (HomeEmptyStateCard pattern) so this doesn't read as a foreign surface.
            NuvioSurfaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NuvioTokens.Space.s16, vertical = NuvioTokens.Space.s8),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        "Follow your sports, find your channels",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    NuvioIconActionButton(
                        icon = Icons.Filled.Close,
                        contentDescription = "Dismiss",
                        tint = MaterialTheme.nuvio.colors.textMuted,
                        onClick = { RadarRepository.dismissPromo() },
                    )
                }
                Text(
                    "Pick leagues and events to follow — Tuvora shows you what's coming up and which of your channels is showing it.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(NuvioTokens.Space.s12))
                NuvioPrimaryButton(text = "Set up Radar", onClick = onOpenSportsTab)
            }
        }
    }

    if (optInPending && !optInHiddenThisSession && featured != null) {
        // Upstream's dialog (catalog E1): DialogSurface + DialogButtons, never a raw AlertDialog.
        DialogSurface(
            onDismissRequest = { optInHiddenThisSession = true },
            title = featured.title,
            message = "See live and upcoming ${featured.title} matches (${featured.from} – ${featured.to}) " +
                "on your home screen. Either way, everything stays available in the Sports tab.",
        ) {
            DialogButtons {
                DialogButton(
                    text = "No thanks",
                    onClick = { RadarRepository.setOptIn(featured.id, accepted = false) },
                )
                DialogButton(
                    text = "Yes, show matches",
                    onClick = { RadarRepository.setOptIn(featured.id, accepted = true) },
                    style = DialogButtonStyle.Primary,
                )
            }
        }
    }

    sheetFixture?.let { fixture ->
        MatchChannelsSheet(
            fixture = fixture,
            league = fixture.leagueId?.let { state.leagueById(it) },
            isLive = state.isLive(fixture, RadarTime.nowMs()),
            onPlayChannel = onPlayChannel,
            onAddPlaylist = onAddPlaylist,
            onDismiss = { sheetFixture = null },
            onOpenRecording = onOpenRecording,
            onPlayReplay = onPlayReplay,
        )
    }
}

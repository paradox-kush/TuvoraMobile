package com.nuvio.app.features.radar

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.contracts.LiveGamePanel
import com.nuvio.app.core.contracts.LiveProgrammeNow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * The Sports Centre's side of the live player's Game control: [NowShowingGamePolicy] over the cached Sports slate, and
 * the same game page the Sports tab opens, drawn over the player.
 *
 * Network: none of its own. The slate is whatever the Sports feature already holds; [RadarRepository.ensureLoaded] is
 * asked once per process (cache from disk, then the feature's normal TTL-throttled refresh), never on a timer.
 */
internal object RadarLiveGamePanel : LiveGamePanel {
    private var askedToLoad = false

    override fun nowShowing(channelName: String, programme: LiveProgrammeNow?, nowMs: Long): Flow<String?> {
        val airing = programme?.let { NowShowingGamePolicy.Programme(it.title, it.description, it.startMs, it.endMs) }
        return RadarRepository.uiState
            .map { state -> NowShowingGamePolicy.decide(channelName, airing, NowShowingGamePolicy.slate(state), nowMs)?.fixture }
            .map { fixture -> fixture?.takeIf { it.opensGameScreen() }?.let(::radarFixtureKey) }
            .distinctUntilChanged()
            .onStart {
                if (!askedToLoad) {
                    askedToLoad = true
                    RadarRepository.ensureLoaded()
                }
            }
    }

    @Composable
    override fun Panel(gameKey: String, onClose: () -> Unit, onPlayChannel: (String) -> Unit) {
        val state by RadarRepository.uiState.collectAsStateWithLifecycle()
        val fx = state.fixtureByKey(gameKey)
        val ref = fx?.toGameRef()
        if (fx == null || ref == null) {
            // The slate moved on (a profile switch, a refresh that dropped the game): nothing to show, so close.
            LaunchedEffect(gameKey) { onClose() }
            return
        }
        // Opaque to the pointer (a click or wheel on an empty area must not reach the player's controls underneath) and a
        // focus target of its own, so a keyboard / D-pad lands on the page rather than on the player behind it (desktop).
        val panelFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { panelFocus.requestFocus() } }
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final).changes.forEach { it.consume() }
                        }
                    }
                }
                .focusRequester(panelFocus)
                .focusable(),
        ) {
            com.nuvio.app.features.sportsdetail.api.GameDetailScreen(
                ref = ref,
                onBack = onClose,
                // No source has this game: there is no page to show over the player.
                onNoData = onClose,
                onPlayChannel = { onPlayChannel(it); onClose() },
                // A channel is already playing, so the Watch block reads "Watching"; these lead out of the player.
                onAddPlaylist = {},
                onFindChannels = onClose,
                onFreshState = { live, period -> fx.id?.let { id -> RadarRepository.setFreshState(id, live, period) } },
                scoreSettings = state.scoreSpoilerFor(radarFixtureKey(fx)),
                revealedHere = radarFixtureKey(fx) in state.revealedGames,
                globalScoresShown = state.scoreSpoiler.shown,
                onRevealGame = { RadarRepository.revealGame(radarFixtureKey(fx)) },
                onHideGame = { RadarRepository.hideGame(radarFixtureKey(fx)) },
                alertsChip = gameAlertsChip(state, fx),
                onAlertsChip = {
                    val start = fx.startEpochMs
                    if (start != null) com.nuvio.app.features.radar.alerts.SportsAlerts.cycleGame(radarFixtureKey(fx), start)
                },
            )
        }
    }
}

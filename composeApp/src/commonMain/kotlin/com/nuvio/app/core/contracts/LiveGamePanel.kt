package com.nuvio.app.core.contracts

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow

/** The programme on air on a live channel, as the live player's guide knows it. */
data class LiveProgrammeNow(val title: String, val description: String, val startMs: Long, val endMs: Long)

/**
 * The live player's Game control (S1b): the Sports game this channel is confidently showing now, and the game page shown
 * as a panel over the player. Implemented by the Sports Centre (radar), wired in `FeatureWiring`, so the live player names
 * no radar type. Absent (null access) where the build has no Sports Centre: the player then shows no control.
 */
interface LiveGamePanel {
    /**
     * The game key the channel is showing at [nowMs] (null = none, or not confident). Re-emits when the Sports slate changes;
     * the caller re-asks when the channel, its programme or the minute changes. Never fetches on its own schedule.
     */
    fun nowShowing(channelName: String, programme: LiveProgrammeNow?, nowMs: Long): Flow<String?>

    /** The game page for [gameKey], over the player. [onPlayChannel] switches the player to another channel id. */
    @Composable
    fun Panel(gameKey: String, onClose: () -> Unit, onPlayChannel: (String) -> Unit)
}

object LiveGamePanelAccess {
    private var panel: LiveGamePanel? = null
    fun register(p: LiveGamePanel) { panel = p }
    fun current(): LiveGamePanel? = panel
    fun resetForTest() { panel = null }
}

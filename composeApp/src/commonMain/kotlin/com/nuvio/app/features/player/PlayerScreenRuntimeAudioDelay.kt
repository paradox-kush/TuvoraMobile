package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nuvio.app.features.streams.normalizeStreamType

/**
 * Restores the audio delay saved for the output media plays on, when the player remembers it per
 * device, and keeps the engine on the current delay. Without that setting the delay lasts until
 * the player closes.
 *
 * F4a: a live channel also remembers its own delay ([ChannelAudioDelayPolicy]). Its saved value wins
 * over the per-output one, and a change made while it plays is saved under the channel.
 */
@Composable
internal fun PlayerScreenRuntime.BindAudioDelayEffects() {
    val outputKey = rememberAudioOutputKey(enabled = playerSettingsUiState.rememberAudioDelayPerDevice)
    val channelKey = liveChannelAudioDelayKey()

    LaunchedEffect(outputKey, channelKey) {
        audioOutputKey = outputKey
        if (channelKey != null) {
            audioDelayMs = ChannelAudioDelayStore.initialDelayMs(activeVideoId, outputKey)
        } else if (outputKey != null) {
            audioDelayMs = PlayerTrackPreferenceStorage.loadAudioDelayMs(outputKey) ?: 0
        }
    }

    LaunchedEffect(playerController, audioDelayMs) {
        playerController?.setAudioDelayMs(audioDelayMs)
    }
}

/** The per-channel key while a live stream plays, else null (VOD keeps the per-output behaviour). */
internal fun PlayerScreenRuntime.liveChannelAudioDelayKey(): String? =
    if (isLivePlayback()) ChannelAudioDelayPolicy.storageKey(activeVideoId) else null

internal fun PlayerScreenRuntime.isLivePlayback(): Boolean =
    normalizeStreamType(activeStreamType) == "live" || contentType.equals("live", ignoreCase = true)

internal fun PlayerScreenRuntime.setAudioDelay(delayMs: Int) {
    val clamped = if (liveChannelAudioDelayKey() != null) {
        // A channel's offset is the channel's, not the speakers': it never overwrites the per-output value.
        ChannelAudioDelayStore.change(activeVideoId, delayMs, engineSupportsDelay = playerController?.supportsAudioDelay == true)
    } else {
        delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS).also { clamped ->
            audioOutputKey?.let { PlayerTrackPreferenceStorage.saveAudioDelayMs(it, clamped) }
        }
    }
    audioDelayMs = clamped
    playerController?.setAudioDelayMs(clamped)
}

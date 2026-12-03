package com.nuvio.app.features.player

/**
 * F4a storage glue: reads and writes a live channel's audio offset through the profile-scoped
 * player preference storage, with every decision taken by [ChannelAudioDelayPolicy]. Live players
 * call this instead of naming the storage, so they keep no I/O of their own.
 */
internal object ChannelAudioDelayStore {

    /** The delay to apply when [channelId] opens; [outputKey] is the per-output key, when that setting is on. */
    fun initialDelayMs(
        channelId: String?,
        outputKey: String?,
        engineMinMs: Int = AUDIO_DELAY_MIN_MS,
        engineMaxMs: Int = AUDIO_DELAY_MAX_MS,
    ): Int = ChannelAudioDelayPolicy.initialDelayMs(
        channelSavedMs = ChannelAudioDelayPolicy.storageKey(channelId)?.let(PlayerTrackPreferenceStorage::loadAudioDelayMs),
        outputSavedMs = outputKey?.let(PlayerTrackPreferenceStorage::loadAudioDelayMs),
        engineMinMs = engineMinMs,
        engineMaxMs = engineMaxMs,
    )

    /**
     * Clamps [delayMs] and saves it under [channelId] when the policy says it belongs to the channel.
     * Returns the clamped value for the engine.
     */
    fun change(
        channelId: String?,
        delayMs: Int,
        engineSupportsDelay: Boolean,
        engineMinMs: Int = AUDIO_DELAY_MIN_MS,
        engineMaxMs: Int = AUDIO_DELAY_MAX_MS,
    ): Int {
        val clamped = ChannelAudioDelayPolicy.clamp(delayMs, engineMinMs, engineMaxMs)
        val key = ChannelAudioDelayPolicy.storageKey(channelId)
        if (key != null && ChannelAudioDelayPolicy.persistsForChannel(isLive = true, engineSupportsDelay = engineSupportsDelay)) {
            PlayerTrackPreferenceStorage.saveAudioDelayMs(key, clamped)
        }
        return clamped
    }
}

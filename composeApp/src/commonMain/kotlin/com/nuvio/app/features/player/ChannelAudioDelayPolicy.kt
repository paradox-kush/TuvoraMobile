package com.nuvio.app.features.player

/**
 * F4a: an audio sync offset per live channel.
 *
 * Out-of-sync audio on IPTV comes from the channel, not from the viewer's speakers: one channel's
 * encoder is 400 ms late while the next is fine. A player-wide or per-output delay fixes one channel
 * and breaks the rest. So a delay set while a live channel plays is saved under that channel and
 * applied again the next time that channel plays, on any of this device's players.
 *
 * Precedence on open: the channel's own saved value, then the per-output value when "Remember audio
 * delay per device" is on (it corrects speaker latency, which applies to every channel), then 0.
 *
 * Pure: the key, the clamp and the restore are the same on every platform. Only the storage and the
 * engine call are per-platform.
 */
object ChannelAudioDelayPolicy {

    /**
     * ±10 s, the TV "Sound timing" range (B268, owner-approved prototype): ExoPlayer's audio-delay limit, the
     * narrower engine, so a value saved under libmpv stays valid on any engine. Apple TV narrows it further
     * to its own control's ±3 s through the engine bounds of [clamp].
     */
    const val MIN_MS = -10_000
    const val MAX_MS = 10_000

    private const val KEY_PREFIX = "live_channel_audio:"

    /**
     * The storage key for [channelId] (the channel's stable content id, never its stream URL: the
     * URL carries expiring tokens). Null for a blank id: then nothing is saved.
     */
    fun storageKey(channelId: String?): String? =
        channelId?.trim()?.takeIf { it.isNotEmpty() }?.let { KEY_PREFIX + it }

    /**
     * The clamp for a channel offset, within this policy's range and the engine's own range
     * (Apple TV's control stops at ±3 s, for example).
     */
    fun clamp(delayMs: Int, engineMinMs: Int = MIN_MS, engineMaxMs: Int = MAX_MS): Int {
        val lo = maxOf(MIN_MS, engineMinMs)
        val hi = minOf(MAX_MS, engineMaxMs)
        return delayMs.coerceIn(lo, maxOf(lo, hi))
    }

    /** The delay to apply when a channel opens: the channel's saved value, else the per-output value, else 0. */
    fun initialDelayMs(
        channelSavedMs: Int?,
        outputSavedMs: Int?,
        engineMinMs: Int = MIN_MS,
        engineMaxMs: Int = MAX_MS,
    ): Int = clamp(channelSavedMs ?: outputSavedMs ?: 0, engineMinMs, engineMaxMs)

    /**
     * Whether a change is saved under the channel. Live channels and their catch-up replays share
     * it, because a replay is the channel's own recorded feed with the same encoder offset. It is
     * saved only when the engine can apply a delay at all, so a value the viewer never heard is
     * never saved.
     */
    fun persistsForChannel(isLive: Boolean, engineSupportsDelay: Boolean): Boolean =
        isLive && engineSupportsDelay
}

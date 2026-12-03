package com.tuvora.tvos.screens

import com.nuvio.app.features.livetv.StreamQualityBadges.RecheckOutcome
import com.nuvio.app.features.livetv.StreamQualityProbePolicy.Refusal

/**
 * F61: Apple TV's words for a "Recheck quality" outcome — the same sentences as the phone's
 * `strings_stream_quality.xml`, kept here because Apple TV's SwiftUI screens carry their own English copy
 * (as [com.tuvora.tvos.player.TvLiveStatusText]). Pure.
 */
object TvStreamQualityText {
    fun recheckMessage(outcome: RecheckOutcome, channelName: String): String = when (outcome) {
        is RecheckOutcome.Updated -> "$channelName now shows ${outcome.quality.label}"
        RecheckOutcome.Unknown -> "Couldn't read $channelName's quality. Play the channel to measure it."
        is RecheckOutcome.OnNextPlay -> when (outcome.refusal) {
            Refusal.PLAYING_NOW -> "$channelName is playing: its quality is being measured now."
            Refusal.TOO_SOON -> "$channelName was checked moments ago. Try again in a few minutes."
            else -> "$channelName will show its quality next time it plays. This provider can't be checked without opening the stream."
        }
    }
}

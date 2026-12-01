package com.tuvora.tvos.player

import com.nuvio.app.features.player.normalizeLanguageCode

/**
 * One audio or subtitle track as the player overlay lists it. [formatBadge] is upstream's subtitle format
 * badge ("ASS", "PGS", "VobSub", "DVB"; [TvAssSubtitleStylePolicy.badgeLabel]), drawn as a chip beside the
 * name instead of the codec in brackets. Null for audio and plain text subtitles.
 */
data class TvTrack(
    val id: Int,
    val label: String,
    val language: String,
    val selected: Boolean,
    val formatBadge: String? = null,
)

/**
 * Which subtitle track to turn on for the viewer's preferred languages (targets resolved by the shared
 * resolvePreferredSubtitleLanguageTargets). Pure, so tested without a player.
 */
object TvTrackLanguagePolicy {
    /** Track id to select, [OFF] to turn subtitles off, or null to leave the engine's choice alone. */
    fun subtitleChoice(tracks: List<TvTrack>, targets: List<String>, preferenceIsNone: Boolean): Int? {
        if (targets.isEmpty()) return if (preferenceIsNone) OFF else null
        for (target in targets) {
            tracks.firstOrNull { matches(it, target) }?.let { return it.id }
        }
        return if (preferenceIsNone) OFF else null
    }

    const val OFF = -1

    /**
     * P3 (W2 device pass, Apple TV parity): an embedded CEA-608/708 caption track arrives named after
     * its codec ("Subtitle 1 (eia_608)") with no language; it is listed as "Closed captions" (the
     * shared ClosedCaptionTracks rule). A caption track with a real language keeps it. The codec is a
     * hint too: since the format badge replaced the codec in the label, an untitled caption track is
     * known by its codec alone.
     */
    fun subtitleTrack(id: Int, label: String, language: String, selected: Boolean, codec: String = ""): TvTrack {
        if (!com.nuvio.app.features.player.ClosedCaptionTracks.isClosedCaption(label, language, codec)) {
            return TvTrack(id, label, language, selected, TvAssSubtitleStylePolicy.badgeLabel(codec))
        }
        val realLanguage = language.takeUnless { com.nuvio.app.features.player.ClosedCaptionTracks.isClosedCaption(it) }.orEmpty()
        return TvTrack(id, CLOSED_CAPTIONS, realLanguage, selected)
    }

    const val CLOSED_CAPTIONS = "Closed captions"

    private fun matches(track: TvTrack, target: String): Boolean {
        val lang = normalizeLanguageCode(track.language) ?: normalizeLanguageCode(track.label) ?: return false
        return lang == target || lang.substringBefore('-') == target.substringBefore('-')
    }
}

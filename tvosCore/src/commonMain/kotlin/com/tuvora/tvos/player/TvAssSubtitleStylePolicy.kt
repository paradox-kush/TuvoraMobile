package com.tuvora.tvos.player

import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.player.SubtitleFormatBadge
import com.nuvio.app.features.player.SubtitleStyleState
import com.nuvio.app.features.player.assScale
import com.nuvio.app.features.player.formatBadge
import com.nuvio.app.features.player.subtitleFormatBadgeForCodec

/**
 * Upstream's separate ASS/SSA subtitle style and format badges (2026-12-01 sync), for the Apple TV player
 * session. The phone decides these in PlayerScreenRuntime (isAssSubtitleStyleActive / activeSubtitleStyle,
 * excluded from tvosCore); this is the same rule as a pure object, so it is tested without a player.
 *
 * - A track's badge comes from its codec ("ASS", "PGS", "VobSub", "DVB"); plain text tracks have none.
 * - The ASS style is the one edited and applied while the picked subtitle is ASS/SSA AND the engine draws
 *   ASS itself: libmpv does, AVPlayer never does (it cannot open ASS at all; an add-on .ass moves the
 *   title to libmpv first).
 * - An add-on subtitle is judged by its URL (upstream AddonSubtitle.formatBadge), an embedded one by the
 *   selected track's codec.
 */
object TvAssSubtitleStylePolicy {
    /** The badge label for a track's codec, or null when the track is plain text. */
    fun badgeLabel(codec: String?): String? = subtitleFormatBadgeForCodec(codec)?.label

    /** An add-on subtitle's badge, from its URL (upstream AddonSubtitle.formatBadge: .ass / .ssa). */
    fun addonBadgeLabel(subtitle: AddonSubtitle): String? = subtitle.formatBadge?.label

    fun isActive(
        rendersAssNatively: Boolean,
        addonSubtitle: AddonSubtitle?,
        selectedTrackCodec: String?,
    ): Boolean {
        if (!rendersAssNatively) return false
        if (addonSubtitle != null) return addonSubtitle.formatBadge == SubtitleFormatBadge.ASS
        return subtitleFormatBadgeForCodec(selectedTrackCodec) == SubtitleFormatBadge.ASS
    }

    /** The style the Style tab edits and the engine draws: the ASS one while [assActive]. */
    fun activeStyle(assActive: Boolean, normal: SubtitleStyleState, ass: SubtitleStyleState): SubtitleStyleState =
        if (assActive) ass else normal

    /** The engine's ASS arguments for [style]: the upstream "Customize ASS/SSA styling" switch and size scale. */
    fun customizeAss(style: SubtitleStyleState, assActive: Boolean): Boolean = assActive && style.appearance.customizeAss

    fun assScale(style: SubtitleStyleState, assActive: Boolean): Double = if (assActive) style.assScale else 1.0
}

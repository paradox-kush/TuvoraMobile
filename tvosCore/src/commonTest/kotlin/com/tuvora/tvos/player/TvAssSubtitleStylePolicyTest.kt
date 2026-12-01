package com.tuvora.tvos.player

import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.player.SubtitleRendering
import com.nuvio.app.features.player.SubtitleStyleState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvAssSubtitleStylePolicyTest {
    private fun addon(url: String) = AddonSubtitle(id = url, url = url, language = "en", display = "English")

    private val normal = SubtitleStyleState.DEFAULT
    private val ass = SubtitleStyleState.DEFAULT.copy(fontSizeSp = 27)

    @Test
    fun `badges name image and ASS formats and leave text tracks plain`() {
        assertEquals("ASS", TvAssSubtitleStylePolicy.badgeLabel("ass"), "ass codec")
        assertEquals("ASS", TvAssSubtitleStylePolicy.badgeLabel("SSA"), "ssa codec")
        assertEquals("PGS", TvAssSubtitleStylePolicy.badgeLabel("hdmv_pgs_subtitle"), "pgs codec")
        assertEquals("VobSub", TvAssSubtitleStylePolicy.badgeLabel("dvd_subtitle"), "vobsub codec")
        assertEquals("DVB", TvAssSubtitleStylePolicy.badgeLabel("dvb_subtitle"), "dvb codec")
        assertNull(TvAssSubtitleStylePolicy.badgeLabel("subrip"), "srt has no badge")
        assertNull(TvAssSubtitleStylePolicy.badgeLabel(""), "unknown codec (AVPlayer) has no badge")
    }

    @Test
    fun `an add-on subtitle badge comes from its URL`() {
        assertEquals("ASS", TvAssSubtitleStylePolicy.addonBadgeLabel(addon("https://x/sub.SSA?x=1#t")))
        assertNull(TvAssSubtitleStylePolicy.addonBadgeLabel(addon("https://x/sub.srt")))
    }

    @Test
    fun `an embedded ASS track on libmpv uses the ASS style`() {
        assertTrue(TvAssSubtitleStylePolicy.isActive(rendersAssNatively = true, addonSubtitle = null, selectedTrackCodec = "ass"))
        assertFalse(TvAssSubtitleStylePolicy.isActive(rendersAssNatively = true, addonSubtitle = null, selectedTrackCodec = "subrip"))
        assertFalse(TvAssSubtitleStylePolicy.isActive(rendersAssNatively = true, addonSubtitle = null, selectedTrackCodec = null))
    }

    @Test
    fun `AVPlayer never uses the ASS style`() {
        assertFalse(TvAssSubtitleStylePolicy.isActive(rendersAssNatively = false, addonSubtitle = null, selectedTrackCodec = "ass"))
        assertFalse(TvAssSubtitleStylePolicy.isActive(rendersAssNatively = false, addonSubtitle = addon("https://x/s.ass"), selectedTrackCodec = null))
    }

    @Test
    fun `an add-on subtitle is judged by its URL not the embedded track`() {
        assertTrue(TvAssSubtitleStylePolicy.isActive(true, addon("https://x/a/Show.S01E01.ass?token=1"), selectedTrackCodec = "subrip"))
        assertFalse(TvAssSubtitleStylePolicy.isActive(true, addon("https://x/a/Show.S01E01.srt"), selectedTrackCodec = "ass"))
    }

    @Test
    fun `the active style and engine arguments follow the format`() {
        assertEquals(ass, TvAssSubtitleStylePolicy.activeStyle(true, normal, ass), "ASS playing")
        assertEquals(normal, TvAssSubtitleStylePolicy.activeStyle(false, normal, ass), "text playing")
        assertEquals(1.5, TvAssSubtitleStylePolicy.assScale(ass, assActive = true), "27 sp over the 18 sp default")
        assertEquals(1.0, TvAssSubtitleStylePolicy.assScale(ass, assActive = false), "no ASS scale for text")
        val customized = ass.copy(appearance = ass.appearance.copy(customizeAss = true))
        assertTrue(TvAssSubtitleStylePolicy.customizeAss(customized, assActive = true))
        assertFalse(TvAssSubtitleStylePolicy.customizeAss(customized, assActive = false))
    }

    @Test
    fun `the bridge override matches upstream for each choice`() {
        // What the Apple TV MPV bridge writes to sub-ass-override (upstream SubtitleRendering).
        assertEquals("force", SubtitleRendering.assOverride("ass", customizeAss = true, assScale = 1.0))
        assertEquals("scale", SubtitleRendering.assOverride("ass", customizeAss = false, assScale = 1.5))
        assertEquals("no", SubtitleRendering.assOverride("ass", customizeAss = false, assScale = 1.0))
        assertEquals("no", SubtitleRendering.assOverride("subrip", customizeAss = true, assScale = 1.5))
    }

    @Test
    fun `the editor toggles customize ASS and the view shows it only for the ASS style`() {
        val toggled = TvSubtitleStyleEditor.customizeAss(ass)
        assertTrue(toggled.appearance.customizeAss)
        assertTrue(TvSubtitleStyleEditor.view(toggled, assStyle = true).customizeAss)
        assertTrue(TvSubtitleStyleEditor.view(toggled, assStyle = true).assStyle)
        assertFalse(TvSubtitleStyleEditor.view(toggled, assStyle = false).customizeAss)
        assertFalse(TvSubtitleStyleEditor.customizeAss(toggled).appearance.customizeAss)
    }
}

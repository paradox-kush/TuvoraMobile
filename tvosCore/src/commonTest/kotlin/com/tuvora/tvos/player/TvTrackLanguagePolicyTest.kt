package com.tuvora.tvos.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TvTrackLanguagePolicyTest {
    private val tracks = listOf(TvTrack(3, "English", "en", false), TvTrack(4, "Español", "es", false), TvTrack(5, "Français", "fr-FR", false))

    @Test
    fun `the first preferred language that exists wins`() {
        assertEquals(4, TvTrackLanguagePolicy.subtitleChoice(tracks, listOf("de", "es", "en"), preferenceIsNone = false))
    }

    @Test
    fun `a regional track matches a base language`() {
        assertEquals(5, TvTrackLanguagePolicy.subtitleChoice(tracks, listOf("fr"), preferenceIsNone = false))
    }

    @Test
    fun `preference none turns subtitles off`() {
        assertEquals(TvTrackLanguagePolicy.OFF, TvTrackLanguagePolicy.subtitleChoice(tracks, emptyList(), preferenceIsNone = true))
    }

    @Test
    fun `no match leaves the engine's choice alone`() {
        assertNull(TvTrackLanguagePolicy.subtitleChoice(tracks, listOf("ja"), preferenceIsNone = false))
    }

    /** P3: Apple TV lists an embedded caption track as "Closed captions", not "Subtitle 1 (eia_608)". */
    @Test
    fun `an embedded caption track reads Closed captions`() {
        assertEquals(TvTrack(1, "Closed captions", "", false), TvTrackLanguagePolicy.subtitleTrack(1, "Subtitle 1 (eia_608)", "", false))
        assertEquals(TvTrack(2, "Closed captions", "en", true), TvTrackLanguagePolicy.subtitleTrack(2, "eia_608", "en", true))
        assertEquals(TvTrack(3, "English", "en", false), TvTrackLanguagePolicy.subtitleTrack(3, "English", "en", false))
    }

    /** The label no longer carries the codec (the format badge replaced it), so the codec alone finds a caption track. */
    @Test
    fun `an untitled caption track is known by its codec`() {
        assertEquals(TvTrack(1, "Closed captions", "", false), TvTrackLanguagePolicy.subtitleTrack(1, "Subtitle 1", "", false, codec = "eia_608"))
    }

    @Test
    fun `a subtitle track carries its format badge`() {
        assertEquals(TvTrack(4, "English", "en", true, formatBadge = "ASS"), TvTrackLanguagePolicy.subtitleTrack(4, "English", "en", true, codec = "ass"))
        assertEquals(TvTrack(5, "English", "en", false, formatBadge = "PGS"), TvTrackLanguagePolicy.subtitleTrack(5, "English", "en", false, codec = "hdmv_pgs_subtitle"))
        assertEquals(TvTrack(6, "English", "en", false), TvTrackLanguagePolicy.subtitleTrack(6, "English", "en", false, codec = "subrip"))
    }
}

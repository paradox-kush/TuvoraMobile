package com.nuvio.app.features.trailer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Trailer requests say Tuvora (sync 19 follow-up), except to an IPTV / own-source host (sync 18 owner rule). */
class TrailerRequestHeadersTest {
    private val noPanels: (String) -> Boolean = { false }
    private val tuvora = mapOf("User-Agent" to "Tuvora/1.28.0")

    @Test
    fun a_youtube_trailer_names_the_app() {
        assertEquals(
            tuvora,
            TrailerRequestHeaders.forSource(
                "https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&itag=137",
                "https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&itag=140",
                "1.28.0",
                noPanels,
            ),
        )
    }

    @Test
    fun an_addon_direct_url_trailer_names_the_app() {
        assertEquals(tuvora, TrailerRequestHeaders.forSource("https://cdn.example.com/trailers/x.mp4", null, "1.28.0", noPanels))
    }

    @Test
    fun a_trailer_from_an_iptv_host_keeps_its_old_agent() {
        val panels: (String) -> Boolean = { it == "panel.example.net" }
        assertTrue(TrailerRequestHeaders.forSource("http://panel.example.net/movie/u/p/1.mp4", null, "1", panels).isEmpty())
        assertTrue(TrailerRequestHeaders.forSource("http://new.example.net/get.php?x=1", null, "1", noPanels).isEmpty(), "panel path")
    }

    @Test
    fun one_iptv_url_in_a_split_trailer_keeps_both_on_the_old_agent() {
        val panels: (String) -> Boolean = { it == "panel.example.net" }
        assertTrue(
            TrailerRequestHeaders.forSource("https://cdn.example.com/v.mp4", "http://panel.example.net/a.m4a", "1", panels).isEmpty(),
        )
    }

    @Test
    fun a_non_http_or_unparsable_trailer_is_left_alone() {
        assertTrue(TrailerRequestHeaders.forSource("file:///tmp/t.mp4", null, "1", noPanels).isEmpty())
        assertTrue(TrailerRequestHeaders.forSource("not a url", null, "1", noPanels).isEmpty())
    }

    @Test
    fun a_blank_version_says_dev() {
        assertEquals(mapOf("User-Agent" to "Tuvora/dev"), TrailerRequestHeaders.forSource("https://cdn.example.com/t.mp4", " ", "", noPanels))
    }
}

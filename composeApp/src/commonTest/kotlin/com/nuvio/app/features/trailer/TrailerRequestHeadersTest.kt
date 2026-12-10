package com.nuvio.app.features.trailer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Trailer requests say Tuvora (sync 19 follow-up), except to an IPTV / own-source host (sync 18 owner rule) or YouTube. */
class TrailerRequestHeadersTest {
    private val noPanels: (String) -> Boolean = { false }
    private val tuvora = mapOf("User-Agent" to "Tuvora/1.28.0")

    @Test
    fun a_googlevideo_url_gets_no_app_agent() {
        assertTrue(
            TrailerRequestHeaders.forSource("https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&itag=18", null, "1.28.0", noPanels)
                .isEmpty(),
        )
    }

    @Test
    fun a_youtube_extracted_source_gets_no_app_agent() {
        // The shapes InAppYouTubeExtractor hands the engine: split adaptive streams and an HLS manifest.
        assertTrue(
            TrailerRequestHeaders.forSource(
                "https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&itag=137",
                "https://rr1---sn-abc.googlevideo.com/videoplayback?id=1&itag=140",
                "1.28.0",
                noPanels,
            ).isEmpty(),
        )
        assertTrue(
            TrailerRequestHeaders.forSource(
                "https://manifest.googlevideo.com/api/manifest/hls_variant/id/1/file/index.m3u8", null, "1.28.0", noPanels,
            ).isEmpty(),
        )
    }

    @Test
    fun youtube_hosts_and_their_subdomains_get_no_app_agent() {
        listOf(
            "https://googlevideo.com/v.mp4",
            "https://www.youtube.com/watch?v=abc",
            "https://YOUTUBE.COM./x",
            "https://i.ytimg.com/vi/abc/hq.jpg",
            "https://www.youtube-nocookie.com/embed/abc",
        ).forEach { assertTrue(TrailerRequestHeaders.forSource(it, null, "1", noPanels).isEmpty(), it) }
    }

    @Test
    fun a_youtube_audio_track_keeps_a_split_trailer_on_the_old_agent() {
        assertTrue(
            TrailerRequestHeaders.forSource("https://cdn.example.com/v.mp4", "https://rr2---sn-x.googlevideo.com/a", "1", noPanels).isEmpty(),
        )
    }

    @Test
    fun a_lookalike_host_is_not_youtube() {
        assertEquals(tuvora, TrailerRequestHeaders.forSource("https://notyoutube.com/t.mp4", null, "1.28.0", noPanels))
        assertEquals(tuvora, TrailerRequestHeaders.forSource("https://youtube.com.example.net/t.mp4", null, "1.28.0", noPanels))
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

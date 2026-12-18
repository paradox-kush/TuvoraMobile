package com.nuvio.app.features.iptv.match

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The container extension a movie URL is built with (2026-12-19 device pass: synced match played 202.mp4 → 404). */
class XtreamMovieExtensionPolicyTest {

    @Test
    fun `a synced match with no extension takes the panel's container extension`() = runTest {
        val asked = mutableListOf<Int>()
        val exts = XtreamMovieExtensionPolicy.extensions(listOf(202 to null)) { sid -> asked += sid; "mkv" }
        assertEquals(listOf("mkv"), exts, "the panel's mkv, not the mp4 guess")
        assertEquals(listOf(202), asked, "one get_vod_info for the one unknown sid")
    }

    @Test
    fun `a blank catalog extension is asked of the panel too`() = runTest {
        val exts = XtreamMovieExtensionPolicy.extensions(listOf(9 to "  ")) { "mkv" }
        assertEquals(listOf("mkv"), exts, "blank is unknown, not an extension")
    }

    @Test
    fun `a known catalog extension is used without asking the panel`() = runTest {
        var calls = 0
        val exts = XtreamMovieExtensionPolicy.extensions(listOf(1 to "mkv", 2 to "avi")) { calls++; "mp4" }
        assertEquals(listOf("mkv", "avi"), exts, "catalog extensions kept")
        assertEquals(0, calls, "no lookup when every extension is known")
    }

    @Test
    fun `a lookup that fails or says nothing falls back to mp4`() = runTest {
        val exts = XtreamMovieExtensionPolicy.extensions(listOf(1 to null, 2 to "")) { sid ->
            if (sid == 1) null else error("panel down")
        }
        assertEquals(listOf("mp4", "mp4"), exts, "fallback keeps the old behaviour and never drops the source")
    }

    @Test
    fun `a lookup that never returns is cut off at the deadline`() = runTest {
        val exts = XtreamMovieExtensionPolicy.extensions(listOf(7 to null)) {
            delay(XtreamMovieExtensionPolicy.LOOKUP_TIMEOUT_MS * 10); "mkv"
        }
        assertEquals(listOf("mp4"), exts, "deadline then fallback")
    }

    @Test
    fun `lookups are capped and each sid is asked once`() = runTest {
        val asked = mutableListOf<Int>()
        val items = listOf(1 to null, 1 to null, 2 to null, 3 to "mkv", 4 to null, 5 to null)
        val exts = XtreamMovieExtensionPolicy.extensions(items) { sid -> asked += sid; "mkv" }
        assertEquals(listOf(1, 2, 4), asked.sorted(), "first MAX_LOOKUPS distinct unknown sids")
        assertEquals(listOf("mkv", "mkv", "mkv", "mkv", "mkv", "mp4"), exts, "past the cap falls back")
    }

    @Test
    fun `an extension that is not a short token is rejected`() {
        assertEquals("mkv", XtreamMovieExtensionPolicy.usable(".mkv"), "leading dot dropped")
        assertEquals("MKV", XtreamMovieExtensionPolicy.usable(" MKV "), "panel spelling kept")
        assertNull(XtreamMovieExtensionPolicy.usable("  "), "blank")
        assertNull(XtreamMovieExtensionPolicy.usable("mkv/../x"), "path")
        assertNull(XtreamMovieExtensionPolicy.usable("mkv?token=1"), "query")
        assertNull(XtreamMovieExtensionPolicy.usable("averyverylongext"), "too long")
        assertEquals("mp4", XtreamMovieExtensionPolicy.choose(null, "mkv?x"), "junk panel answer falls back")
    }
}

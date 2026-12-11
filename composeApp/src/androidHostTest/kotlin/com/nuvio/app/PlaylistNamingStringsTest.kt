package com.nuvio.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DR-41: what a person adds is a "playlist". In the English strings, "provider" means only the company selling the
 * service, never the thing added. Pins the keys that used to say "IPTV provider" / "this provider" about a playlist.
 */
class PlaylistNamingStringsTest {
    private fun english(): Map<String, String> {
        val rel = "src/commonMain/composeResources/values/strings.xml"
        val cwd = File(System.getProperty("user.dir"))
        val file = listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isFile } ?: error("strings.xml not found")
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        return entry.findAll(file.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `the hub names a playlist where it used to say provider`() {
        val s = english()
        assertEquals("Add playlist", s["compose_iptv_hub_add_provider"])
        assertEquals("No playlist yet", s["compose_iptv_hub_no_provider_title"])
        assertEquals("This playlist has no series", s["compose_iptv_hub_no_series_title"])
    }

    @Test
    fun `the empty home hint and the save and details texts say playlist`() {
        val s = english()
        assertTrue("IPTV provider" !in s.getValue("home_empty_iptv_hint_message"), "home hint")
        assertTrue("provider" !in s.getValue("iptv_playlist_saved_unverified"), "saved but unchecked")
        assertTrue("account" !in s.getValue("iptv_details_turn_on_to_check"), "details turn-on")
        assertEquals("Show IPTV playlists first", s["settings_playback_iptv_first"])
    }

    @Test
    fun `the stream copies of a channel are called copies not sources`() {
        val s = english()
        assertEquals("Copies · %1\$d", s["compose_livetv_sources_chip"])
        assertEquals("Copies of %1\$s", s["compose_livetv_sources_title"])
        assertTrue("source" !in s.getValue("compose_livetv_sources_hint"), "hint")
    }

    @Test
    fun `no fork string uses the wrong noun for a level`() {
        // UX390 / DR-41: IPTV is the section (never "the IPTV tab"); a playlist is not an account or a source.
        val rel = "src/commonMain/composeResources/values"
        val cwd = File(System.getProperty("user.dir"))
        val dir = listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isDirectory } ?: error("values not found")
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val bad = Regex("""IPTV tab|IPTV account|IPTV provider|Xtream account""", RegexOption.IGNORE_CASE)
        listOf("strings.xml", "strings_provider_setup.xml").map { File(dir, it) }.filter { it.isFile }.forEach { f ->
            entry.findAll(f.readText()).forEach { m ->
                assertTrue(!bad.containsMatchIn(m.groupValues[2]), "${m.groupValues[1]} says '${m.groupValues[2]}'")
            }
        }
    }
}

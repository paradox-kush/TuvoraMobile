package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** UX360 / DR-64: the pure "is this login already saved" check. */
class PlaylistDuplicatePolicyTest {

    private fun stalker(portal: String, mac: String, name: String = "saved") =
        stalkerAccountFromForm(
            XtreamFormInput(
                serverUrl = portal, username = "", password = "", name = name,
                epgUrl = null, dnsProvider = "system", autoRefreshHours = 24,
                sourceType = SOURCE_TYPE_STALKER, macAddress = mac,
            ),
        )!!

    @Test
    fun `same portal and MAC in a different case and with a default port is a match`() {
        val saved = stalker("http://portal.example.test", "00:1A:79:AB:CD:EF")
        val candidate = stalker("HTTP://Portal.Example.Test:80/c/", "00:1a:79:ab:cd:ef", name = "other")
        assertEquals(saved, PlaylistDuplicatePolicy.find(candidate.id, listOf(saved)))
    }

    @Test
    fun `same portal with another MAC is not a match`() {
        val saved = stalker("http://portal.example.test", "00:1A:79:AB:CD:EF")
        val candidate = stalker("http://portal.example.test", "00:1A:79:AB:CD:00")
        assertNull(PlaylistDuplicatePolicy.find(candidate.id, listOf(saved)))
    }

    @Test
    fun `another portal with the same MAC is not a match`() {
        val saved = stalker("http://portal.example.test", "00:1A:79:AB:CD:EF")
        val candidate = stalker("http://other.example.test", "00:1A:79:AB:CD:EF")
        assertNull(PlaylistDuplicatePolicy.find(candidate.id, listOf(saved)))
    }

    @Test
    fun `xtream matches on server and username only`() {
        val saved = XtreamAccount(
            id = PlaylistKey.xtream("http://panel.example.test:8080", "alice")!!,
            name = "panel", baseUrl = "http://panel.example.test:8080", username = "alice", password = "one",
        )
        val sameLogin = PlaylistKey.xtream("HTTP://PANEL.example.test:8080/", "alice")
        val otherUser = PlaylistKey.xtream("http://panel.example.test:8080", "bob")
        assertEquals(saved, PlaylistDuplicatePolicy.find(sameLogin, listOf(saved)))
        assertNull(PlaylistDuplicatePolicy.find(otherUser, listOf(saved)))
    }

    @Test
    fun `a legacy row whose stored id differs still matches by its own fields`() {
        val legacy = XtreamAccount(
            id = "legacy-id", name = "legacy", baseUrl = "http://panel.example.test", username = "alice", password = "p",
        )
        assertEquals(legacy, PlaylistDuplicatePolicy.find(PlaylistKey.xtream("http://panel.example.test", "alice"), listOf(legacy)))
    }

    @Test
    fun `an M3U link matches the same link`() {
        val id = PlaylistKey.m3uUrl("http://lists.example.test/uk.m3u")!!
        val saved = XtreamAccount(id = id, name = "uk", baseUrl = "http://lists.example.test/uk.m3u", username = "", password = "", sourceType = SOURCE_TYPE_M3U_URL)
        assertEquals(saved, PlaylistDuplicatePolicy.find(PlaylistKey.m3uUrl("lists.example.test/uk.m3u"), listOf(saved)))
    }

    @Test
    fun `an M3U file never matches`() {
        val file = XtreamAccount(id = "m3u_file|a.m3u|1", name = "a", baseUrl = "", username = "", password = "", sourceType = SOURCE_TYPE_M3U_FILE)
        assertNull(PlaylistDuplicatePolicy.find("m3u_file|a.m3u|1", listOf(file)))
        assertNull(PlaylistDuplicatePolicy.find(PlaylistKey.m3uFile("a.m3u", 2), listOf(file)))
    }

    @Test
    fun `a null or blank candidate matches nothing`() {
        val saved = stalker("http://portal.example.test", "00:1A:79:AB:CD:EF")
        assertNull(PlaylistDuplicatePolicy.find(null, listOf(saved)))
        assertNull(PlaylistDuplicatePolicy.find("", listOf(saved)))
    }

    @Test
    fun `an unnamed playlist is shown as Playlist N`() {
        val a = XtreamAccount(id = "a", name = "A", baseUrl = "http://a.example.test", username = "u", password = "p")
        val b = a.copy(id = "b", name = "  ")
        assertEquals("Playlist 2", PlaylistDuplicatePolicy.displayName(b, listOf(a, b)))
        assertEquals("A", PlaylistDuplicatePolicy.displayName(a, listOf(a, b)))
    }
}

package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** kotlin.test argument order: assertEquals(expected, actual, message). */
class SourceFailoverPolicyTest {

    private val a1 = SourceFailoverPolicy.Source("a:1", "A", "Playlist A")
    private val a2 = SourceFailoverPolicy.Source("a:2", "A", "Playlist A")
    private val b1 = SourceFailoverPolicy.Source("b:1", "B", "Playlist B")
    private val c1 = SourceFailoverPolicy.Source("c:1", "C", "Playlist C")

    private fun input(
        sources: List<SourceFailoverPolicy.Source> = listOf(a1, a2, b1),
        failed: String = "a:1",
        tried: Set<String> = setOf("a:1"),
        switches: Int = 0,
        offline: Boolean = false,
        replay: Boolean = false,
        playlistWide: Boolean = false,
    ) = SourceFailoverPolicy.Input(sources, failed, tried, switches, offline, replay, playlistWide)

    @Test
    fun `a dead source switches to a copy on another playlist first`() {
        assertEquals(SourceFailoverPolicy.Decision.SwitchTo(b1), SourceFailoverPolicy.next(input()), "B before A's twin")
    }

    @Test
    fun `a playlist-wide failure skips the other copies on that playlist`() {
        val remaining = SourceFailoverPolicy.remaining(input(sources = listOf(a1, a2), playlistWide = true))
        assertTrue(remaining.isEmpty(), "A's connection cap would refuse a2 too")
    }

    @Test
    fun `a channel-level failure may still try a twin on the same playlist`() {
        val decision = SourceFailoverPolicy.next(input(sources = listOf(a1, a2)))
        assertEquals(SourceFailoverPolicy.Decision.SwitchTo(a2), decision, "the FHD copy may live on another server")
    }

    @Test
    fun `no copies means the ordinary error`() {
        assertEquals(SourceFailoverPolicy.Decision.ShowError, SourceFailoverPolicy.next(input(sources = listOf(a1))), "nothing to switch to")
    }

    @Test
    fun `offline never fails over`() {
        assertEquals(SourceFailoverPolicy.Decision.ShowError, SourceFailoverPolicy.next(input(offline = true)), "every copy would fail")
    }

    @Test
    fun `a replay never fails over`() {
        assertEquals(SourceFailoverPolicy.Decision.ShowError, SourceFailoverPolicy.next(input(replay = true)), "the dialect walk owns it")
    }

    @Test
    fun `the switch budget ends the walk`() {
        val decision = SourceFailoverPolicy.next(input(switches = SourceFailoverPolicy.MAX_SWITCHES))
        assertEquals(SourceFailoverPolicy.Decision.ShowError, decision, "capped per tune")
    }

    @Test
    fun `playlist-wide reasons are the provider ones`() {
        assertTrue(SourceFailoverPolicy.isPlaylistWide(LiveTvFailureReasonPolicy.Reason.TOO_MANY_CONNECTIONS), "connection cap")
        assertFalse(SourceFailoverPolicy.isPlaylistWide(LiveTvFailureReasonPolicy.Reason.UNSUPPORTED), "a codec is per channel")
        assertFalse(SourceFailoverPolicy.isPlaylistWide(LiveTvFailureReasonPolicy.Reason.NOT_STARTED), "unknown is per channel")
    }

    @Test
    fun `a session walks every copy once then gives the error`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1, b1, c1))
        assertEquals(b1, session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false), "first backup")
        assertEquals(c1, session.onTerminalFailure("b:1", offline = false, replay = false, playlistWide = false), "second backup")
        assertNull(session.onTerminalFailure("c:1", offline = false, replay = false, playlistWide = false), "all spent")
    }

    @Test
    fun `the backup on screen is named and the picked source is not`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1, b1))
        assertNull(session.backupShown("a:1"), "the picked source is not a backup")
        session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false)
        assertEquals(b1, session.backupShown("b:1"), "Playing from Playlist B")
    }

    @Test
    fun `a viewer's pick restarts the walk`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1, b1))
        session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false)
        session.start("a:1", listOf(a1, b1))
        assertEquals(b1, session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false), "Retry starts over")
    }

    @Test
    fun `copies found later join without resetting what was tried`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1))
        session.addSources(listOf(a1, b1))
        assertEquals(listOf(a1, b1), session.sources, "no duplicate a1")
        assertEquals(b1, session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false), "the late copy is used")
    }

    // F2 port of TuvoraTV#70: the walk always ends, and its notice never sits over a failure.

    @Test
    fun `one attempt's failure is acted on once and never burns a second copy`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1, b1, c1))
        assertEquals(b1, session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false, attempt = 1), "first backup")
        assertNull(
            session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false, attempt = 1),
            "the same failed attempt seen again (an effect relaunch) is not a new failure",
        )
        assertEquals(c1, session.onTerminalFailure("b:1", offline = false, replay = false, playlistWide = false, attempt = 2), "c1 was not skipped")
    }

    @Test
    fun `a backup that fails at once still moves the walk on to the next copy`() {
        val session = SourceFailoverSession()
        session.start("a:1", listOf(a1, b1, c1))
        session.onTerminalFailure("a:1", offline = false, replay = false, playlistWide = false, attempt = 1)
        // b1 could not even be resolved: its failure arrives in the very next attempt, the flag never cleared between.
        assertEquals(c1, session.onTerminalFailure("b:1", offline = false, replay = false, playlistWide = false, attempt = 2), "next copy")
        assertNull(session.onTerminalFailure("c:1", offline = false, replay = false, playlistWide = false, attempt = 3), "walk ends")
    }

    @Test
    fun `the backup notice never sits over a failure`() {
        assertEquals(b1, SourceFailoverPolicy.backupNotice(b1, failing = false), "a playing backup is named")
        assertNull(SourceFailoverPolicy.backupNotice(b1, failing = true), "a failed backup shows the error, not 'Backup · B'")
        assertNull(SourceFailoverPolicy.backupNotice(null, failing = false), "no backup, no notice")
    }
}

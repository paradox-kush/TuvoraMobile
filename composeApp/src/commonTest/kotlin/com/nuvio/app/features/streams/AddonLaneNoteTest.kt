package com.nuvio.app.features.streams

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * F38 sim pass on main: the streams screen named "No links from: QA Placeholder" but could not show why, because
 * its add-on lane was built from the stream list alone and dropped the add-on's own note. Every add-on lane (streams
 * screen, player sources) is built by [loadAddonLane], which must keep it.
 */
class AddonLaneNoteTest {

    private val placeholderAnswer = """
        {"streams":[{"name":"QA Placeholder","title":"No links available"}]}
    """.trimIndent()

    @Test
    fun `a placeholder-only answer keeps the add-on note on the lane`() = runTest {
        val group = loadAddonLane("QA Placeholder", "addon:qa-placeholder", addonLogo = null) { placeholderAnswer }

        assertTrue(group.streams.isEmpty(), "a placeholder is never a stream")
        assertNull(group.error, "an answer is not a failure")
        assertEquals("No links available", group.noLinkNote, "the add-on's own reason reaches the lane")
        assertEquals(
            listOf(NoLinkSource("QA Placeholder", "No links available")),
            NoLinkSourcePolicy.noLinkSources(listOf(group)),
            "the streams screen can show the reason",
        )
    }

    @Test
    fun `a failed fetch is a failed lane without a note`() = runTest {
        val group = loadAddonLane("Down", "addon:down", addonLogo = null) { throw IllegalStateException("HTTP 503") }

        assertNotNull(group.error, "the failure is kept")
        assertNull(group.noLinkNote, "a failure is never a no-link answer")
        assertTrue(NoLinkSourcePolicy.noLinkSources(listOf(group)).isEmpty(), "a failure is not named as no links")
    }

    @Test
    fun `a playable answer keeps its streams and no note`() = runTest {
        val group = loadAddonLane("Good", "addon:good", addonLogo = "https://logo.test/g.png") {
            """{"streams":[{"name":"Good 1080p","url":"https://cdn.test/a.mkv"}]}"""
        }

        assertEquals(1, group.streams.size, "the playable stream is kept")
        assertNull(group.noLinkNote, "no note when something is playable")
    }
}

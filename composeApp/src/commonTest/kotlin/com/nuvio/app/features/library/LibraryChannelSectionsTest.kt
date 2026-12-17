package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.TrackingListStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryChannelSectionsTest {
    private fun item(id: String, type: String, savedAt: Long, status: TrackingListStatus? = null) =
        LibraryItem(id = id, type = type, name = id, savedAtEpochMs = savedAt, status = status)

    @Test
    fun `live favourites keep their own TV section instead of a watch status`() {
        val sections = LibraryChannelSections.sections(
            listOf(
                item("xtream:1:live:10", "tv", savedAt = 1),
                item("tt1", "movie", savedAt = 2),
                item("xtream:1:live:11", "tv", savedAt = 3),
                item("tt2", "series", savedAt = 4, status = TrackingListStatus.WATCHING),
            ),
        )

        val channels = sections.last()
        assertEquals("tv", channels.type)
        assertEquals(listOf("xtream:1:live:11", "xtream:1:live:10"), channels.items.map { it.id })
        val titled = sections.dropLast(1).flatMap { it.items }.map { it.id }.toSet()
        assertEquals(setOf("tt1", "tt2"), titled)
        assertTrue(sections.dropLast(1).none { section -> section.items.any { it.type == "tv" } })
    }

    @Test
    fun `no channels means only upstream status sections`() {
        val items = listOf(item("tt1", "movie", savedAt = 1))
        assertEquals(localLibraryStatusSections(items), LibraryChannelSections.sections(items))
    }
}

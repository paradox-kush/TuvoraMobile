package com.tuvora.tvos.screens

import com.nuvio.app.features.livetv.LiveGuideChannel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TUVORA-TVOS-8: the guide's quick filters over a coverage that stays in Kotlin (Swift only holds the handle). */
class TvLiveListOptionsTest {
    private fun channel(id: String, archive: Boolean = false) =
        LiveGuideChannel(contentId = id, name = id, logo = null, streamId = 0, categoryId = null, hasArchive = archive)

    private val rows = listOf(channel("a", archive = true), channel("b"), channel("c"))

    @BeforeTest fun start() = TvLiveListOptions.clearFilters()

    @AfterTest fun reset() = TvLiveListOptions.clearFilters()

    private fun kept(favourites: Set<String> = emptySet(), covered: TvGuideCoverage? = null) =
        TvLiveListOptions.filter(rows, favourites, covered).map { it.contentId }

    @Test
    fun `no filter keeps every channel`() = assertEquals(listOf("a", "b", "c"), kept(covered = TvGuideCoverage(listOf("a"))))

    @Test
    fun `Has guide keeps the covered channels in order`() {
        TvLiveListOptions.toggleFilter("has_guide")
        val covered = TvGuideCoverage(listOf("c", "a", "a"))
        assertEquals(2, covered.count)
        assertEquals(listOf("a", "c"), kept(covered = covered))
    }

    @Test
    fun `Has guide without a stored guide never empties the list`() {
        TvLiveListOptions.toggleFilter("has_guide")
        assertEquals(listOf("a", "b", "c"), kept(covered = null))
        assertTrue(TvLiveListOptions.activeFilterLabels(null).isEmpty())
    }

    @Test
    fun `Favourites and Has guide together keep only channels with both`() {
        TvLiveListOptions.toggleFilter("has_guide")
        TvLiveListOptions.toggleFilter("favourites")
        assertEquals(listOf("c"), kept(favourites = setOf("b", "c"), covered = TvGuideCoverage(listOf("a", "c"))))
    }

    @Test
    fun `the guide marks saved channels only and ignores a film with the same id`() {
        fun saved(id: String, type: String) =
            com.nuvio.app.features.library.LibraryItem(id = id, type = type, name = id, savedAtEpochMs = 1L)
        assertEquals(listOf("b"), TvLiveGuide.favoriteIds(rows, listOf(saved("b", "tv"), saved("c", "movie"), saved("other", "tv"))))
        assertEquals(emptyList(), TvLiveGuide.favoriteIds(rows, emptyList()))
    }
}

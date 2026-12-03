package com.nuvio.app.features.collection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PickedTitlesPolicyTest {
    private fun items(n: Int, media: String = "MOVIE") =
        (1..n).map { CollectionTitleItem(tmdbId = it, mediaType = media) }

    @Test
    fun `page one holds the first twenty items in order`() {
        val page = PickedTitlesPolicy.pageItems(items(45), 1)
        assertEquals((1..20).toList(), page.map { it.tmdbId }, "page 1 ids")
    }

    @Test
    fun `later pages continue and the last page is partial`() {
        assertEquals((21..40).toList(), PickedTitlesPolicy.pageItems(items(45), 2).map { it.tmdbId }, "page 2 ids")
        assertEquals((41..45).toList(), PickedTitlesPolicy.pageItems(items(45), 3).map { it.tmdbId }, "page 3 ids")
        assertEquals(emptyList(), PickedTitlesPolicy.pageItems(items(45), 4), "past the end")
    }

    @Test
    fun `next page exists only while more items remain`() {
        assertEquals(2, PickedTitlesPolicy.nextPage(items(45), 1), "after page 1")
        assertEquals(3, PickedTitlesPolicy.nextPage(items(45), 2), "after page 2")
        assertNull(PickedTitlesPolicy.nextPage(items(45), 3), "after last page")
        assertNull(PickedTitlesPolicy.nextPage(items(20), 1), "exactly one full page")
        assertNull(PickedTitlesPolicy.nextPage(null, 1), "no items")
    }

    @Test
    fun `same media and id is shown once and order is kept`() {
        val picked = listOf(
            CollectionTitleItem(5, "TV"),
            CollectionTitleItem(9, "MOVIE"),
            CollectionTitleItem(5, "tv", "dup"),
            CollectionTitleItem(5, "MOVIE"),
        )
        assertEquals(
            listOf(5 to "TV", 9 to "MOVIE", 5 to "MOVIE"),
            PickedTitlesPolicy.distinctItems(picked).map { it.tmdbId to it.mediaType },
        )
    }

    @Test
    fun `non-positive ids are dropped`() {
        assertEquals(listOf(3), PickedTitlesPolicy.distinctItems(listOf(CollectionTitleItem(0, "TV"), CollectionTitleItem(-1, "TV"), CollectionTitleItem(3, "TV"))).map { it.tmdbId })
    }

    @Test
    fun `endpoint maps media type to movie or tv`() {
        assertEquals("movie/27205", PickedTitlesPolicy.endpoint(CollectionTitleItem(27205, "MOVIE")))
        assertEquals("tv/1399", PickedTitlesPolicy.endpoint(CollectionTitleItem(1399, "TV")))
        assertEquals("tv/1399", PickedTitlesPolicy.endpoint(CollectionTitleItem(1399, "series")))
        assertEquals("movie/1", PickedTitlesPolicy.endpoint(CollectionTitleItem(1, "whatever")))
    }

    @Test
    fun `ids TMDB did not return are skipped and order is kept`() {
        val results: List<String?> = listOf("movie:1", null, "tv:2", "movie:1", null)
        assertEquals(listOf("movie:1", "tv:2"), PickedTitlesPolicy.assemble(results) { it })
        assertEquals(emptyList(), PickedTitlesPolicy.assemble(listOf<String?>(null, null)) { it }, "all unknown")
    }

    @Test
    fun `items key joins type and id`() {
        assertEquals("tv:1,movie:2", PickedTitlesPolicy.itemsKey(listOf(CollectionTitleItem(1, "TV"), CollectionTitleItem(2, "MOVIE"))))
    }
}

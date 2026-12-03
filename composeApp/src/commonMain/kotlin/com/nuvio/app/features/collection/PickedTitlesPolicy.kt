package com.nuvio.app.features.collection

/**
 * Pure decisions for the "picked titles" source (`provider: "titles"`): which items to load for a
 * page, which TMDB endpoint each one uses, and how the loaded results combine. No I/O here.
 */
internal object PickedTitlesPolicy {
    const val PAGE_SIZE = 20
    const val MAX_CONCURRENT_FETCHES = 6

    /** Normalised "movie" / "tv" for a stored media type ("MOVIE", "TV", "series" all accepted). */
    fun normalizedMedia(mediaType: String?): TmdbCollectionMediaType =
        TmdbCollectionMediaType.fromString(mediaType)

    /** TMDB detail endpoint for an item: `movie/{id}` or `tv/{id}`. */
    fun endpoint(item: CollectionTitleItem): String =
        "${normalizedMedia(item.mediaType).value}/${item.tmdbId}"

    /** Valid items only (id > 0), same media+id shown once, order kept. */
    fun distinctItems(items: List<CollectionTitleItem>?): List<CollectionTitleItem> =
        items.orEmpty()
            .filter { it.tmdbId > 0 }
            .distinctBy { "${normalizedMedia(it.mediaType).value}:${it.tmdbId}" }

    /** Items of 1-based [page] (20 per page). Pages below 1 are treated as page 1. */
    fun pageItems(items: List<CollectionTitleItem>?, page: Int): List<CollectionTitleItem> {
        val all = distinctItems(items)
        val from = (page.coerceAtLeast(1) - 1) * PAGE_SIZE
        if (from >= all.size) return emptyList()
        return all.subList(from, minOf(all.size, from + PAGE_SIZE))
    }

    /** Page number to ask for next (the repo's nextSkip is a page number for TMDB), or null. */
    fun nextPage(items: List<CollectionTitleItem>?, page: Int): Int? {
        val total = distinctItems(items).size
        val p = page.coerceAtLeast(1)
        return if (p * PAGE_SIZE < total) p + 1 else null
    }

    /** Stable id for a list of items: "type:id" joined; used for route and preserver keys. */
    fun itemsKey(items: List<CollectionTitleItem>?): String =
        items.orEmpty().joinToString(",") { "${normalizedMedia(it.mediaType).value}:${it.tmdbId}" }

    /** Keeps item order, drops ids TMDB did not return (null), and shows a media+id once. */
    fun <T> assemble(results: List<T?>, keyOf: (T) -> String): List<T> =
        results.filterNotNull().distinctBy(keyOf)

    fun subtitleCount(items: List<CollectionTitleItem>?): Int = distinctItems(items).size
}

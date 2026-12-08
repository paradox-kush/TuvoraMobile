package com.nuvio.app.features.assistant.chat

import com.nuvio.app.features.assistant.internal.chat.OpenTitle
import com.nuvio.app.features.assistant.internal.chat.PickTargets
import com.nuvio.app.features.assistant.internal.chat.TitleArt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A poster in an answer opens its details page (owner report 12-07: the picks could not be clicked). */
class PickTargetsTest {
    @Test
    fun `a discovered movie opens the movie details page`() {
        assertEquals(OpenTitle("movie", "tmdb:146233", "Prisoners"), PickTargets.of("m146233", TitleArt("Prisoners", null)))
    }

    @Test
    fun `a discovered series opens the series details page`() {
        assertEquals(OpenTitle("series", "tmdb:95396", "Severance"), PickTargets.of("tv95396", TitleArt("Severance", null)))
    }

    @Test
    fun `a watch-history title opens with the app's own id and the row's type`() {
        assertEquals(OpenTitle("series", "tt5753856", "Dark"), PickTargets.of("tt5753856", TitleArt("Dark", null, type = "series")))
        assertEquals(OpenTitle("movie", "tmdb:603", "The Matrix"), PickTargets.of("tmdb:603", TitleArt("The Matrix", null, type = "movie")))
    }

    @Test
    fun `a title with no known type or an unknown id shape does not open`() {
        assertNull(PickTargets.of("tt5753856", TitleArt("Dark", null)), "no type: never guess the page")
        assertNull(PickTargets.of("tt5753856", null))
        assertNull(PickTargets.of("iptv:123", TitleArt("A channel", null, type = "movie")), "not a title-database id")
        assertNull(PickTargets.of("m0", TitleArt("x", null)), "not a valid database id")
    }
}

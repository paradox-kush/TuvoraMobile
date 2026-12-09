package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** B325: removing an in-progress series came back as "Up Next" on the next rebuild. */
class ContinueWatchingRemovalTest {
    @Test
    fun `removing an in-progress series also dismisses its Next Up`() {
        val plan = continueWatchingRemovalPlan(item(type = "series", isNextUp = false))

        assertEquals("show", plan.removeProgressForContentId)
        assertEquals(nextUpDismissKey("show", 1, 4), plan.dismissNextUpKey)
    }

    @Test
    fun `removing a movie only removes its progress`() {
        val plan = continueWatchingRemovalPlan(item(type = "movie", isNextUp = false))

        assertEquals("show", plan.removeProgressForContentId)
        assertNull(plan.dismissNextUpKey)
    }

    @Test
    fun `removing a Next Up card dismisses it and keeps progress`() {
        val plan = continueWatchingRemovalPlan(item(type = "series", isNextUp = true))

        assertNull(plan.removeProgressForContentId)
        assertEquals(nextUpDismissKey("show", 1, 3), plan.dismissNextUpKey)
    }

    private fun item(type: String, isNextUp: Boolean) = ContinueWatchingItem(
        parentMetaId = "show",
        parentMetaType = type,
        videoId = "show:1:4",
        title = "Show",
        subtitle = "",
        imageUrl = null,
        seasonNumber = 1,
        episodeNumber = 4,
        isNextUp = isNextUp,
        nextUpSeedSeasonNumber = if (isNextUp) 1 else null,
        nextUpSeedEpisodeNumber = if (isNextUp) 3 else null,
        resumePositionMs = 0L,
        durationMs = 1_000L,
        progressFraction = 0.3f,
    )
}

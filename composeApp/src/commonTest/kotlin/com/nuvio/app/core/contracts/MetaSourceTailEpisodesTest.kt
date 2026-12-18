package com.nuvio.app.core.contracts

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** B340: the port's tail episodes, across every registered source. */
class MetaSourceTailEpisodesTest {

    private val meta = MetaDetails(id = "tt1", type = "series", name = "Show")

    private fun source(vararg eps: Pair<Int, Int>?) = object : MetaSourceProvider {
        override fun handlesId(id: String) = false
        override suspend fun buildNativeMeta(id: String): MetaDetails? = null
        override suspend fun ensureStreamRegistered(id: String, forceFresh: Boolean, forceMint: Boolean) = false
        override suspend fun tailEpisodes(meta: MetaDetails) =
            eps.filterNotNull().map { (s, e) -> MetaVideo(id = "tt1:$s:$e", title = "Episode $e", season = s, episode = e) }
    }

    private val noTail = object : MetaSourceProvider {
        override fun handlesId(id: String) = false
        override suspend fun buildNativeMeta(id: String): MetaDetails? = null
        override suspend fun ensureStreamRegistered(id: String, forceFresh: Boolean, forceMint: Boolean) = false
    }

    @Test
    fun `a source that does not implement it adds nothing`() = runBlocking {
        assertTrue(CompositeMetaSourceProvider { listOf(noTail) }.tailEpisodes(meta).isEmpty())
    }

    @Test
    fun `two sources carrying the same episode list it once`() = runBlocking {
        val tail = CompositeMetaSourceProvider { listOf(source(1 to 141, 1 to 142), noTail, source(1 to 142, 1 to 143)) }
            .tailEpisodes(meta)
        assertEquals(listOf(141, 142, 143), tail.map { it.episode })
    }
}

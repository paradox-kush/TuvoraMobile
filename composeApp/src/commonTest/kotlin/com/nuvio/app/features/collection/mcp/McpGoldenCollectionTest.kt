package com.nuvio.app.features.collection

import com.nuvio.app.features.home.PosterShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCP collection builder v1: the MCP server writes collections into the synced `collections_json`;
 * released apps must decode them and turn each brick into the right TMDB discover query.
 *
 * The fixture below is a byte-for-byte copy of the canonical
 * `research/custom-discovery-v1/golden-collection.json`. Keep them identical.
 */
class McpGoldenCollectionTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun golden(): Collection {
        val element = json.parseToJsonElement(GOLDEN)
        // Same call the sync pull path makes (CollectionSyncService / CollectionRepository).
        val decoded = assertNotNull(CollectionListDecoder.decode(json, element))
        assertEquals(0, decoded.undecodable.size, "no golden entry may fall into the undecodable bucket")
        return decoded.collections.single()
    }

    private fun sourceOf(folderIndex: Int): CollectionSource {
        val source = golden().folders[folderIndex].resolvedSources.single()
        assertTrue(source.isTmdb, "brick must be a tmdb source")
        return source
    }

    private fun queryFor(folderIndex: Int): Map<String, String> {
        val source = sourceOf(folderIndex)
        return TmdbCollectionSourceResolver.buildDiscoverQuery(
            source = source,
            sourceType = TmdbCollectionSourceType.DISCOVER,
            mediaType = TmdbCollectionMediaType.fromString(source.mediaType),
            language = "en-US",
            page = 1,
            filters = source.filters ?: TmdbCollectionFilters(),
        )
    }

    @Test
    fun `fixture decodes to one collection with four folders`() {
        val collection = golden()
        assertEquals("mcp-golden-0001", collection.id)
        assertEquals("Korean picks", collection.title)
        assertTrue(collection.pinToTop, "pinToTop")
        assertEquals("TABBED_GRID", collection.viewMode)
        assertTrue(collection.showAllTab, "showAllTab")
        assertEquals(4, collection.folders.size)
        assertEquals(
            listOf("Korean thrillers on Netflix", "Top K-dramas since 2015", "A24", "HBO series"),
            collection.folders.map { it.title },
        )
        assertEquals(
            listOf("mcp-golden-0001-tab-1", "mcp-golden-0001-tab-2", "mcp-golden-0001-tab-3", "mcp-golden-0001-tab-4"),
            collection.folders.map { it.id },
        )
        collection.folders.forEach {
            assertEquals("poster", it.tileShape, "tileShape of ${it.title}")
            assertEquals(PosterShape.Poster, it.posterShape, "posterShape of ${it.title}")
            assertFalse(it.hideTitle, "hideTitle of ${it.title}")
            assertEquals(1, it.sources.size, "sources of ${it.title}")
        }
    }

    @Test
    fun `folder covers are one image or one emoji never both`() {
        val folders = golden().folders
        assertEquals("https://image.tmdb.org/t/p/w500/golden-netflix.png", folders[0].coverImageUrl)
        assertNull(folders[0].coverEmoji, "netflix folder emoji")
        assertNull(folders[1].coverImageUrl, "k-drama folder image")
        assertEquals("🎭", folders[1].coverEmoji)
        assertEquals("https://image.tmdb.org/t/p/w500/golden-a24.png", folders[2].coverImageUrl)
        assertNull(folders[2].coverEmoji, "a24 folder emoji")
        assertEquals("https://image.tmdb.org/t/p/w500/golden-hbo.png", folders[3].coverImageUrl)
        assertNull(folders[3].coverEmoji, "hbo folder emoji")
    }

    @Test
    fun `brick 1 korean thrillers on netflix is a movie discover`() {
        val source = sourceOf(0)
        assertEquals("DISCOVER", source.tmdbSourceType)
        assertEquals(TmdbCollectionMediaType.MOVIE, TmdbCollectionMediaType.fromString(source.mediaType))
        val query = queryFor(0)
        assertEquals("popularity.desc", query["sort_by"])
        assertEquals("53", query["with_genres"])
        assertEquals("ko", query["with_original_language"])
        assertEquals("IN", query["watch_region"])
        assertEquals("8", query["with_watch_providers"])
        // The app always widens a provider filter to every monetization type (not in the fixture).
        assertEquals("flatrate|free|ads|rent|buy", query["with_watch_monetization_types"])
        assertFalse("without_genres" in query)
        assertFalse("with_origin_country" in query)
        assertFalse("vote_average.gte" in query)
    }

    @Test
    fun `brick 2 top k-dramas is a tv discover with every filter honoured`() {
        val source = sourceOf(1)
        assertEquals(TmdbCollectionMediaType.TV, TmdbCollectionMediaType.fromString(source.mediaType))
        val query = queryFor(1)
        assertEquals("vote_average.desc", query["sort_by"])
        assertEquals("18", query["with_genres"])
        assertEquals("16", query["without_genres"])
        assertEquals("ko", query["with_original_language"])
        assertEquals("KR", query["with_origin_country"])
        // The app sends Double.toString(): "8.0", not "8".
        assertEquals("8.0", query["vote_average.gte"])
        assertEquals("200", query["vote_count.gte"])
        assertEquals("2015-01-01", query["first_air_date.gte"])
        assertFalse("primary_release_date.gte" in query, "a tv brick must use first_air_date.*")
        assertEquals("8|119", query["with_watch_providers"], "pipe (any-of) is kept verbatim")
        assertEquals("IN", query["watch_region"])
    }

    @Test
    fun `brick 3 a24 is a movie company discover capped at the end of the year`() {
        val source = sourceOf(2)
        assertEquals(TmdbCollectionMediaType.MOVIE, TmdbCollectionMediaType.fromString(source.mediaType))
        val query = queryFor(2)
        assertEquals("primary_release_date.desc", query["sort_by"])
        assertEquals("41077", query["with_companies"])
        assertEquals("2026-12-31", query["primary_release_date.lte"])
        assertFalse("first_air_date.lte" in query)
        // KNOWN GAP (harmless): watchRegion with no provider filter is dropped, because
        // buildDiscoverQuery only emits watch_region next to with/without_watch_providers.
        assertFalse("watch_region" in query)
    }

    @Test
    fun `brick 4 hbo series is a tv discover on a network`() {
        val source = sourceOf(3)
        assertEquals("DISCOVER", source.tmdbSourceType)
        assertEquals(TmdbCollectionMediaType.TV, TmdbCollectionMediaType.fromString(source.mediaType))
        val query = queryFor(3)
        assertEquals("popularity.desc", query["sort_by"])
        assertEquals("49", query["with_networks"])
        // Same known gap as brick 3.
        assertFalse("watch_region" in query)
    }

    @Test
    fun `entries with unknown extra keys still decode and keep those keys through a push`() {
        val collection = json.parseToJsonElement(GOLDEN).jsonArray.single().jsonObject
        val folders = collection["folders"]!!.jsonArray
        val folder = folders[1].jsonObject
        val source = folder["sources"]!!.jsonArray.single().jsonObject
        val filters = source["filters"]!!.jsonObject

        val extendedFilters = JsonObject(filters + ("mcpFutureFilter" to JsonPrimitive("f")))
        val extendedSource = JsonObject(
            source + mapOf("mcpFutureSource" to JsonPrimitive("s"), "filters" to extendedFilters),
        )
        val extendedFolder = JsonObject(
            folder + mapOf("mcpFutureFolder" to JsonPrimitive(7), "sources" to JsonArray(listOf(extendedSource))),
        )
        val extendedFolders = folders.mapIndexed { i, f -> if (i == 1) extendedFolder else f }
        val extended = JsonArray(
            listOf(
                JsonObject(
                    collection + mapOf("mcpFutureTop" to JsonPrimitive("t"), "folders" to JsonArray(extendedFolders)),
                ),
            ),
        )

        val decoded = assertNotNull(CollectionListDecoder.decode(json, extended))
        assertEquals(0, decoded.undecodable.size)
        val c = decoded.collections.single()
        assertEquals(4, c.folders.size)
        assertEquals("8|119", c.folders[1].sources.single().filters?.withWatchProviders)

        val pushed: JsonElement = CollectionJsonPreserver.merge(json, extended, decoded.collections, decoded.undecodable)
        val pc = pushed.jsonArray.single().jsonObject
        assertEquals("t", pc["mcpFutureTop"]?.jsonPrimitive?.content)
        val pf = pc["folders"]!!.jsonArray[1].jsonObject
        assertEquals("7", pf["mcpFutureFolder"]?.jsonPrimitive?.content)
        val ps = pf["sources"]!!.jsonArray.single().jsonObject
        assertEquals("s", ps["mcpFutureSource"]?.jsonPrimitive?.content)
        assertEquals("f", ps["filters"]!!.jsonObject["mcpFutureFilter"]?.jsonPrimitive?.content)
    }

    private companion object {
        // Canonical copy: research/custom-discovery-v1/golden-collection.json (byte-for-byte).
        const val GOLDEN = """
[
  {
    "id": "mcp-golden-0001",
    "title": "Korean picks",
    "pinToTop": true,
    "viewMode": "TABBED_GRID",
    "showAllTab": true,
    "folders": [
      {
        "id": "mcp-golden-0001-tab-1",
        "title": "Korean thrillers on Netflix",
        "coverImageUrl": "https://image.tmdb.org/t/p/w500/golden-netflix.png",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          {
            "provider": "tmdb",
            "tmdbSourceType": "DISCOVER",
            "title": "Korean thrillers on Netflix",
            "mediaType": "MOVIE",
            "sortBy": "popularity.desc",
            "filters": {
              "withGenres": "53",
              "withOriginalLanguage": "ko",
              "watchRegion": "IN",
              "withWatchProviders": "8"
            }
          }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-2",
        "title": "Top K-dramas since 2015",
        "coverEmoji": "🎭",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          {
            "provider": "tmdb",
            "tmdbSourceType": "DISCOVER",
            "title": "Top K-dramas since 2015",
            "mediaType": "TV",
            "sortBy": "vote_average.desc",
            "filters": {
              "withGenres": "18",
              "withoutGenres": "16",
              "withOriginalLanguage": "ko",
              "withOriginCountry": "KR",
              "voteAverageGte": 8.0,
              "voteCountGte": 200,
              "releaseDateGte": "2015-01-01",
              "watchRegion": "IN",
              "withWatchProviders": "8|119"
            }
          }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-3",
        "title": "A24",
        "coverImageUrl": "https://image.tmdb.org/t/p/w500/golden-a24.png",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          {
            "provider": "tmdb",
            "tmdbSourceType": "DISCOVER",
            "title": "A24",
            "mediaType": "MOVIE",
            "sortBy": "primary_release_date.desc",
            "filters": {
              "withCompanies": "41077",
              "releaseDateLte": "2026-12-31",
              "watchRegion": "IN"
            }
          }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-4",
        "title": "HBO series",
        "coverImageUrl": "https://image.tmdb.org/t/p/w500/golden-hbo.png",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          {
            "provider": "tmdb",
            "tmdbSourceType": "DISCOVER",
            "title": "HBO series",
            "mediaType": "TV",
            "sortBy": "popularity.desc",
            "filters": {
              "withNetworks": "49",
              "watchRegion": "IN"
            }
          }
        ]
      }
    ]
  }
]
"""
    }
}

package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCP TMDB-list and picked-titles bricks (CONTRACT section 6). The assistant writes a TMDB list source and a
 * `titles` source; the app must decode both (nothing undecodable), never treat `titles` as an add-on or TMDB
 * source, and keep the titles source (items and every name) as written when it pushes.
 *
 * The fixture below is a byte-for-byte copy of `research/custom-discovery-v1/golden-list-titles-collection.json`.
 */
class McpGoldenListTitlesCollectionTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun decoded() = assertNotNull(CollectionListDecoder.decode(json, json.parseToJsonElement(GOLDEN)))

    private fun golden(): Collection {
        val d = decoded()
        assertEquals(0, d.undecodable.size, "no golden entry may fall into the undecodable bucket")
        return d.collections.single()
    }

    @Test
    fun `tab one is a TMDB list source in original order`() {
        val s = golden().folders[0].resolvedSources.single()
        assertTrue(s.isTmdb, "list source is tmdb")
        assertFalse(s.isTitles, "list source is not titles")
        assertEquals("LIST", s.tmdbSourceType)
        assertEquals(8301234, s.tmdbId)
        assertEquals("original", s.sortBy)
    }

    @Test
    fun `tab two is a picked titles source with the three items in order`() {
        val s = golden().folders[1].resolvedSources.single()
        assertTrue(s.isTitles, "titles source")
        assertFalse(s.isTmdb, "titles source is not tmdb")
        assertFalse(s.isTrakt, "titles source is not trakt")
        assertNull(s.addonCatalogSource(), "titles source is not an add-on catalog")
        assertEquals(
            listOf(
                CollectionTitleItem(1399, "TV", "Game of Thrones"),
                CollectionTitleItem(27205, "MOVIE", "Inception"),
                CollectionTitleItem(94605, "TV", null),
            ),
            s.items,
        )
        assertEquals(emptyList(), golden().folders[1].resolvedCatalogSources, "no add-on catalogs in the titles tab")
    }

    @Test
    fun `titles source has a stable route key from its items`() {
        val s = golden().folders[1].resolvedSources.single()
        assertEquals("titles_tv:1399,movie:27205,tv:94605", s.catalogRouteKey())
    }

    @Test
    fun `pushing the collection back keeps the titles source as written`() {
        val element: JsonElement = json.parseToJsonElement(GOLDEN)
        val d = decoded()
        val pushed = CollectionJsonPreserver.merge(json, element, d.collections, d.undecodable)
        // The app writes absent fields as null (its existing push shape for every source); compare the values.
        fun titlesSource(e: JsonElement) = e.jsonArray.single().jsonObject["folders"]!!.jsonArray[1]
            .jsonObject["sources"]!!.jsonArray.single().jsonObject
            .filterValues { it !is JsonNull }
            .mapValues { (key, value) ->
                if (key == "items") JsonArrayWithoutNulls.of(value) else value
            }
        assertEquals(titlesSource(element), titlesSource(pushed))
    }

    @Test
    fun `pushing keeps an item field this build does not model`() {
        val raw = GOLDEN.replace(
            "{ \"tmdbId\": 27205, \"mediaType\": \"MOVIE\", \"name\": \"Inception\" }",
            "{ \"tmdbId\": 27205, \"mediaType\": \"MOVIE\", \"name\": \"Inception\", \"futureField\": 7 }",
        )
        val element = json.parseToJsonElement(raw)
        val d = assertNotNull(CollectionListDecoder.decode(json, element))
        val pushed = CollectionJsonPreserver.merge(json, element, d.collections, d.undecodable)
        val items = pushed.jsonArray.single().jsonObject["folders"]!!.jsonArray[1].jsonObject["sources"]!!
            .jsonArray.single().jsonObject["items"]!!.jsonArray
        assertEquals(7, items[1].jsonObject["futureField"]!!.toString().toInt(), "unknown item key survives")
        assertEquals("\"Inception\"", items[1].jsonObject["name"].toString(), "item name survives")
    }

    /** Drops JSON nulls inside an items array so pushed (nulls written) and raw (absent) compare by value. */
    private object JsonArrayWithoutNulls {
        fun of(value: JsonElement): JsonElement =
            kotlinx.serialization.json.JsonArray(
                value.jsonArray.map { item ->
                    kotlinx.serialization.json.JsonObject(item.jsonObject.filterValues { it !is JsonNull })
                },
            )
    }

    private companion object {
        // Canonical copy: research/custom-discovery-v1/golden-list-titles-collection.json (byte-for-byte).
        const val GOLDEN = """
[
  {
    "id": "mcp-golden-0001",
    "title": "Picks",
    "pinToTop": true,
    "viewMode": "TABBED_GRID",
    "showAllTab": true,
    "folders": [
      {
        "id": "mcp-golden-0001-tab-1",
        "title": "Star Plus serials",
        "coverEmoji": "📺",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          { "provider": "tmdb", "tmdbSourceType": "LIST", "title": "Star Plus serials", "tmdbId": 8301234, "mediaType": "MOVIE", "sortBy": "original" }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-2",
        "title": "Weekend picks",
        "coverEmoji": "🍿",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          { "provider": "titles", "title": "Weekend picks", "items": [
            { "tmdbId": 1399, "mediaType": "TV", "name": "Game of Thrones" },
            { "tmdbId": 27205, "mediaType": "MOVIE", "name": "Inception" },
            { "tmdbId": 94605, "mediaType": "TV" }
          ] }
        ]
      }
    ]
  }
]
"""
    }
}

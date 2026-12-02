package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCP add-on bricks (CONTRACT section 5): the assistant writes add-on catalog sources into collections, in the
 * same shape this app's own collection editor writes. Released apps must decode them, read each one as an add-on
 * catalog, find it among the installed add-ons' catalogs, and keep it byte-for-byte when they push.
 *
 * The fixture below is a byte-for-byte copy of `research/custom-discovery-v1/golden-addon-collection.json`.
 */
class McpGoldenAddonCollectionTest {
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

    /** The catalogs the golden add-on (org.golden.desitv, "Desi TV") offers, as the app lists them. */
    private val available = listOf(
        AvailableCatalog("org.golden.desitv", "Desi TV", "series", "desi-soaps", "Soaps", listOf("Hindi", "Gujarati")),
        AvailableCatalog("org.golden.desitv", "Desi TV", "series", "desi-top", "Top Picks"),
        AvailableCatalog("org.golden.desitv", "Desi TV", "movie", "desi-popular", "Popular", listOf("Bollywood", "Dhollywood"), genreRequired = true),
        AvailableCatalog("org.other", "Other", "series", "desi-soaps", "Not this one"),
    )

    @Test
    fun `fixture decodes to one collection with three folders and emoji covers`() {
        val c = golden()
        assertEquals("mcp-golden-0001", c.id)
        assertEquals("Desi soaps", c.title)
        assertEquals(listOf("Indian soaps", "Soaps and K-dramas", "Desi movies"), c.folders.map { it.title })
        assertEquals(listOf("📺", "🍿", "🎬"), c.folders.map { it.coverEmoji })
        c.folders.forEach { assertNull(it.coverImageUrl, "cover image of ${it.title}") }
    }

    @Test
    fun `each add-on brick reads as the add-on catalog the assistant named`() {
        val f = golden().folders
        assertEquals(
            listOf(CollectionCatalogSource("org.golden.desitv", "series", "desi-soaps", "Hindi")),
            f[0].resolvedCatalogSources,
        )
        assertEquals(
            listOf(CollectionCatalogSource("org.golden.desitv", "series", "desi-top", null)),
            f[1].resolvedCatalogSources,
        )
        assertEquals(
            listOf(CollectionCatalogSource("org.golden.desitv", "movie", "desi-popular", "Bollywood")),
            f[2].resolvedCatalogSources,
        )
        f.flatMap { it.resolvedSources }.filter { it.addonId != null }.forEach {
            assertFalse(it.isTmdb, "add-on source is not tmdb")
            assertFalse(it.isTrakt, "add-on source is not trakt")
        }
    }

    @Test
    fun `a tab can mix an add-on catalog with a TMDB discover brick`() {
        val sources = golden().folders[1].resolvedSources
        assertEquals(2, sources.size)
        assertNotNull(sources[0].addonCatalogSource(), "first source is the add-on catalog")
        val tmdb = sources[1]
        assertTrue(tmdb.isTmdb, "second source is tmdb")
        assertEquals("DISCOVER", tmdb.tmdbSourceType)
        assertEquals(TmdbCollectionMediaType.TV, TmdbCollectionMediaType.fromString(tmdb.mediaType))
        assertEquals("ko", tmdb.filters?.withOriginalLanguage)
    }

    @Test
    fun `every add-on brick resolves to the named add-on's catalog`() {
        val names = golden().folders.flatMap { it.resolvedCatalogSources }.map { available.findAvailableCatalog(it)?.catalogName }
        assertEquals(listOf("Soaps", "Top Picks", "Popular"), names)
    }

    @Test
    fun `pushing the collection back keeps every add-on source as written`() {
        val element: JsonElement = json.parseToJsonElement(GOLDEN)
        val d = decoded()
        val pushed = CollectionJsonPreserver.merge(json, element, d.collections, d.undecodable)
        // The app writes absent fields as null (its existing push shape for every source); compare the values.
        fun sources(e: JsonElement) = e.jsonArray.single().jsonObject["folders"]!!.jsonArray.map { f ->
            f.jsonObject["sources"]!!.jsonArray.map { it.jsonObject }.filter { (it["addonId"] as? JsonPrimitive)?.isString == true }
                .map { s -> s.filterValues { it !is JsonNull } }
        }
        assertEquals(sources(element), sources(pushed))
    }

    private companion object {
        // Canonical copy: research/custom-discovery-v1/golden-addon-collection.json (byte-for-byte).
        const val GOLDEN = """
[
  {
    "id": "mcp-golden-0001",
    "title": "Desi soaps",
    "pinToTop": true,
    "viewMode": "TABBED_GRID",
    "showAllTab": true,
    "folders": [
      {
        "id": "mcp-golden-0001-tab-1",
        "title": "Indian soaps",
        "coverEmoji": "📺",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          { "provider": "addon", "addonId": "org.golden.desitv", "type": "series", "catalogId": "desi-soaps", "genre": "Hindi" }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-2",
        "title": "Soaps and K-dramas",
        "coverEmoji": "🍿",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          { "provider": "addon", "addonId": "org.golden.desitv", "type": "series", "catalogId": "desi-top" },
          { "provider": "tmdb", "tmdbSourceType": "DISCOVER", "title": "Soaps and K-dramas", "mediaType": "TV", "sortBy": "popularity.desc", "filters": { "withOriginalLanguage": "ko", "watchRegion": "IN" } }
        ]
      },
      {
        "id": "mcp-golden-0001-tab-3",
        "title": "Desi movies",
        "coverEmoji": "🎬",
        "tileShape": "poster",
        "hideTitle": false,
        "sources": [
          { "provider": "addon", "addonId": "org.golden.desitv", "type": "movie", "catalogId": "desi-popular", "genre": "Bollywood" }
        ]
      }
    ]
  }
]
"""
    }
}

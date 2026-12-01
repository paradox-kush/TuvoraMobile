package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 0 format safety: what a build cannot model must survive pull -> local -> push. */
class CollectionFormatSafetyTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val webWizardEntry = """
        {"id":"web-1","name":"Weekend","layout":"rows","folders":[{"name":"Action","sources":[{"type":"tmdb_list"}]}]}
    """.trimIndent()

    private val goodEntry = """
        {"id":"c1","title":"Mine","folders":[{"id":"f1","title":"Movies","sources":[
          {"provider":"addon","addonId":"a","type":"movie","catalogId":"top"}]}]}
    """.trimIndent()

    private fun pushed(raw: String): JsonArray {
        val element = json.parseToJsonElement(raw)
        val decoded = assertNotNull(CollectionListDecoder.decode(json, element))
        return CollectionJsonPreserver.merge(json, element, decoded.collections, decoded.undecodable)
    }

    @Test
    fun `unknown provider source survives a round trip with its unknown fields`() {
        val raw = """
            [{"id":"c1","title":"Mine","futureTop":1,"folders":[{"id":"f1","title":"Lists","futureFolder":"x","sources":[
              {"provider":"mdblist","catalogId":"123","title":"X","mediaType":"movie","sortBy":"rank","sortHow":"desc",
               "futureField":{"a":[1,2]},"limit":50}]}]}]
        """.trimIndent()

        val out = pushed(raw)

        val collection = out.single().jsonObject
        assertEquals("1", collection["futureTop"]?.jsonPrimitive?.content)
        val folder = collection["folders"]!!.jsonArray.single().jsonObject
        assertEquals("x", folder["futureFolder"]?.jsonPrimitive?.content)
        val source = folder["sources"]!!.jsonArray.single().jsonObject
        assertEquals("mdblist", source["provider"]?.jsonPrimitive?.content)
        assertEquals("123", source["catalogId"]?.jsonPrimitive?.content)
        assertEquals("desc", source["sortHow"]?.jsonPrimitive?.content)
        assertEquals("50", source["limit"]?.jsonPrimitive?.content)
        assertEquals("""{"a":[1,2]}""", source["futureField"].toString())
    }

    @Test
    fun `unknown extra fields on a source without addon id are not lost`() {
        val raw = """
            [{"id":"c1","title":"Mine","folders":[{"id":"f1","title":"F","sources":[
              {"provider":"addon","type":"movie","extra":"keep"}]}]}]
        """.trimIndent()

        val source = pushed(raw).single().jsonObject["folders"]!!.jsonArray.single().jsonObject["sources"]!!
            .jsonArray.single().jsonObject

        assertEquals("keep", source["extra"]?.jsonPrimitive?.content)
    }

    @Test
    fun `two unknown provider sources keep their own extra fields`() {
        val raw = """
            [{"id":"c1","title":"Mine","folders":[{"id":"f1","title":"F","sources":[
              {"provider":"mdblist","catalogId":"1","extra":"one"},
              {"provider":"mdblist","catalogId":"2","extra":"two"}]}]}]
        """.trimIndent()

        val sources = pushed(raw).single().jsonObject["folders"]!!.jsonArray.single().jsonObject["sources"]!!.jsonArray

        assertEquals(listOf("one", "two"), sources.map { it.jsonObject["extra"]?.jsonPrimitive?.content })
    }

    @Test
    fun `one malformed entry does not stop the others from decoding`() {
        val element = json.parseToJsonElement("[$goodEntry,$webWizardEntry]")

        val decoded = assertNotNull(CollectionListDecoder.decode(json, element))

        assertEquals(listOf("c1"), decoded.collections.map { it.id })
        assertEquals(1, decoded.undecodable.size)
    }

    @Test
    fun `malformed web wizard entry is still present verbatim on push`() {
        val out = pushed("[$webWizardEntry,$goodEntry]")

        assertEquals(2, out.size)
        val kept = out.first { it.jsonObject["id"]?.jsonPrimitive?.content == "web-1" }
        assertEquals(json.parseToJsonElement(webWizardEntry), kept)
    }

    @Test
    fun `web wizard entry with name but no title is kept raw and not mapped`() {
        val element = json.parseToJsonElement("[$webWizardEntry]")

        val decoded = assertNotNull(CollectionListDecoder.decode(json, element))
        assertTrue(decoded.collections.isEmpty(), "name must not be promoted to title")

        val out = CollectionJsonPreserver.merge(json, element, decoded.collections, decoded.undecodable)
        val entry = out.single().jsonObject
        assertNull(entry["title"], "no title is invented on push")
        assertEquals("Weekend", entry["name"]?.jsonPrimitive?.content)
        assertEquals("rows", entry["layout"]?.jsonPrimitive?.content)
    }

    @Test
    fun `local deletion of a decodable collection does not delete undecodable entries`() {
        val element = json.parseToJsonElement("[$goodEntry,$webWizardEntry]")
        val decoded = assertNotNull(CollectionListDecoder.decode(json, element))

        val out = CollectionJsonPreserver.merge(json, element, emptyList(), decoded.undecodable)

        assertEquals(listOf("web-1"), out.map { it.jsonObject["id"]?.jsonPrimitive?.content })
    }

    @Test
    fun `non array payload is unknown and not decoded as empty`() {
        assertNull(CollectionListDecoder.decode(json, JsonObject(emptyMap())))
    }
}

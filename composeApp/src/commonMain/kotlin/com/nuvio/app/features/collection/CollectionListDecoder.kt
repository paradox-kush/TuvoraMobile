package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/**
 * Result of decoding a synced collections array entry by entry.
 *
 * [undecodable] holds the raw JSON of every entry this build cannot model (for example the
 * tuvora.co wizard shape `{id, name, layout, folders:[{name, sources:[{type}]}]}`, or a future
 * schema). They are never shown, never edited, and are re-emitted verbatim on push so one bad
 * entry can neither block the others nor be deleted by a round trip.
 */
internal data class DecodedCollections(
    val collections: List<Collection>,
    val undecodable: List<JsonElement>,
)

internal object CollectionListDecoder {
    /**
     * Returns null when [element] is not an array at all: that is "don't know", the caller must
     * neither apply nor push anything derived from it (unknown is not empty).
     *
     * Compatibility decision: an entry with `name` but no `title` is NOT mapped name -> title.
     * Mapping would need generated folder ids and would rewrite web-owned entries (adding `title`,
     * ids, and `provider:"addon"` on wizard sources whose `type` is not an addon type) on the next
     * push without any user edit. Keeping it raw is lossless by construction.
     */
    fun decode(json: Json, element: JsonElement): DecodedCollections? {
        val array = element as? JsonArray ?: return null
        val decoded = ArrayList<Collection>(array.size)
        val raw = ArrayList<JsonElement>()
        array.forEach { entry ->
            val collection = runCatching {
                json.decodeFromJsonElement(Collection.serializer(), entry)
            }.getOrNull()
            if (collection != null) decoded += collection else raw += entry
        }
        return DecodedCollections(decoded, raw)
    }
}

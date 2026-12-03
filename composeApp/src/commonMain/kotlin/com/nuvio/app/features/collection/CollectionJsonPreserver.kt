package com.nuvio.app.features.collection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object CollectionJsonPreserver {
    private val KNOWN_SOURCE_FIELDS = listOf(
        "addonId", "type", "catalogId", "genre", "tmdbSourceType", "title",
        "tmdbId", "traktListId", "mediaType", "sortBy", "sortHow",
    )

    fun merge(
        json: Json,
        rawCollectionsJson: JsonElement,
        collections: List<Collection>,
        undecodable: List<JsonElement> = emptyList(),
    ): JsonArray {
        val rawById = rawCollectionsJson.asObjectArrayById()
        return buildJsonArray {
            collections.forEach { collection ->
                add(
                    mergeCollection(
                        json = json,
                        raw = rawById[collection.id],
                        collection = collection,
                    ),
                )
            }
            // Entries this build cannot decode are carried through verbatim, never dropped.
            undecodable.forEach { add(it) }
        }
    }

    private fun mergeCollection(
        json: Json,
        raw: JsonObject?,
        collection: Collection,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(Collection.serializer(), collection).jsonObject
        val rawFoldersById = raw?.get("folders").asObjectArrayById()
        val mergedFolders = buildJsonArray {
            collection.folders.forEach { folder ->
                add(
                    mergeFolder(
                        json = json,
                        raw = rawFoldersById[folder.id],
                        folder = folder,
                    ),
                )
            }
        }
        return mergeObjects(raw, encoded, mapOf("folders" to mergedFolders))
    }

    private fun mergeFolder(
        json: Json,
        raw: JsonObject?,
        folder: CollectionFolder,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionFolder.serializer(), folder).jsonObject
        val rawUnifiedSourcesByKey = raw?.get("sources").asObjectArrayByKey(::unifiedSourceKey)
        val mergedUnifiedSources = buildJsonArray {
            folder.resolvedSources.forEach { source ->
                val sourceElement = json.encodeToJsonElement(CollectionSource.serializer(), source)
                add(
                    mergeUnifiedSource(
                        json = json,
                        raw = rawUnifiedSourcesByKey[unifiedSourceKey(sourceElement)],
                        source = source,
                    ),
                )
            }
        }
        val rawSourcesByKey = raw?.get("catalogSources").asObjectArrayByKey(::sourceKey)
        val mergedSources = buildJsonArray {
            folder.resolvedCatalogSources.forEach { source ->
                val sourceElement =
                    json.encodeToJsonElement(CollectionCatalogSource.serializer(), source)
                add(
                    mergeSource(
                        json = json,
                        raw = rawSourcesByKey[sourceKey(sourceElement)],
                        source = source,
                    ),
                )
            }
        }
        return mergeObjects(
            raw,
            encoded,
            mapOf(
                "sources" to mergedUnifiedSources,
                "catalogSources" to mergedSources,
            ),
        )
    }

    private fun mergeUnifiedSource(
        json: Json,
        raw: JsonObject?,
        source: CollectionSource,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionSource.serializer(), source).jsonObject
        // `filters` is a nested object: merge it key by key too, so a filter this build doesn't model survives a push.
        val rawFilters = raw?.get("filters") as? JsonObject
        val encodedFilters = encoded["filters"] as? JsonObject
        val overrides = buildMap<String, JsonElement> {
            if (rawFilters != null && encodedFilters != null) {
                put("filters", mergeObjects(rawFilters, encodedFilters))
            }
            // Picked titles: merge each item with its raw twin (matched by media+id) so a field
            // this build doesn't model inside an item survives a push too.
            val rawItems = raw?.get("items") as? JsonArray
            val encodedItems = encoded["items"] as? JsonArray
            if (rawItems != null && encodedItems != null) {
                val rawByKey = rawItems.mapNotNull { it as? JsonObject }
                    .mapNotNull { obj -> titleItemKey(obj)?.let { it to obj } }
                    .toMap()
                put(
                    "items",
                    buildJsonArray {
                        encodedItems.forEach { item ->
                            val obj = item as? JsonObject
                            val rawItem = obj?.let { titleItemKey(it) }?.let { rawByKey[it] }
                            add(if (obj != null) mergeObjects(rawItem, obj) else item)
                        }
                    },
                )
            }
        }
        return mergeObjects(raw, encoded, overrides)
    }

    private fun mergeSource(
        json: Json,
        raw: JsonObject?,
        source: CollectionCatalogSource,
    ): JsonObject {
        val encoded = json.encodeToJsonElement(CollectionCatalogSource.serializer(), source).jsonObject
        return mergeObjects(raw, encoded)
    }

    private fun mergeObjects(
        raw: JsonObject?,
        encoded: JsonObject,
        overrides: Map<String, JsonElement> = emptyMap(),
    ): JsonObject = buildJsonObject {
        raw?.forEach { (key, value) -> put(key, value) }
        encoded.forEach { (key, value) -> put(key, overrides[key] ?: value) }
    }

    private fun JsonElement?.asObjectArrayById(): Map<String, JsonObject> =
        asObjectArrayByKey { obj -> obj["id"]?.jsonPrimitive?.contentOrNull }

    private fun JsonElement?.asObjectArrayByKey(keySelector: (JsonObject) -> String?): Map<String, JsonObject> =
        (this as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                keySelector(obj)?.let { key -> key to obj }
            }
            ?.toMap()
            .orEmpty()

    private fun sourceKey(element: JsonElement): String? {
        val obj = element as? JsonObject ?: return null
        val addonId = obj["addonId"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val catalogId = obj["catalogId"]?.jsonPrimitive?.contentOrNull ?: return null
        return "$addonId|$type|$catalogId"
    }

    private fun unifiedSourceKey(element: JsonElement): String? {
        val obj = element as? JsonObject ?: return null
        val provider = obj["provider"]?.jsonPrimitive?.contentOrNull ?: "addon"
        return when {
            provider.equals("tmdb", ignoreCase = true) -> {
                val sourceType = obj["tmdbSourceType"]?.jsonPrimitive?.contentOrNull
                    ?: return knownFieldsKey(provider, obj)
                val tmdbId = obj["tmdbId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mediaType = obj["mediaType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortBy = obj["sortBy"]?.jsonPrimitive?.contentOrNull.orEmpty()
                "$provider|$sourceType|$tmdbId|$mediaType|$sortBy"
            }
            provider.equals("trakt", ignoreCase = true) -> {
                val listId = obj["traktListId"]?.jsonPrimitive?.contentOrNull
                    ?: return knownFieldsKey(provider, obj)
                val mediaType = obj["mediaType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortBy = obj["sortBy"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sortHow = obj["sortHow"]?.jsonPrimitive?.contentOrNull.orEmpty()
                "$provider|$listId|$mediaType|$sortBy|$sortHow"
            }
            provider.equals("titles", ignoreCase = true) -> {
                // Stable across a round trip: the ordered "type:id" list of its items.
                val items = (obj["items"] as? JsonArray).orEmpty()
                    .mapNotNull { it as? JsonObject }
                    .joinToString(",") { titleItemKey(it).orEmpty() }
                "$provider|$items"
            }
            provider.equals("addon", ignoreCase = true) -> {
                val addonId = obj["addonId"]?.jsonPrimitive?.contentOrNull
                val type = obj["type"]?.jsonPrimitive?.contentOrNull
                val catalogId = obj["catalogId"]?.jsonPrimitive?.contentOrNull
                if (addonId != null && type != null && catalogId != null) {
                    "$provider|$addonId|$type|$catalogId"
                } else {
                    knownFieldsKey(provider, obj)
                }
            }
            // Unknown (future) provider: identify by every field this build models, so the raw
            // object (with its unmodelled fields) matches the re-encoded source it decoded to.
            else -> knownFieldsKey(provider, obj)
        }
    }

    private fun titleItemKey(obj: JsonObject): String? {
        val id = obj["tmdbId"]?.jsonPrimitive?.contentOrNull ?: return null
        val media = obj["mediaType"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return "${TmdbCollectionMediaType.fromString(media).value}:$id"
    }

    private fun knownFieldsKey(provider: String, obj: JsonObject): String =
        KNOWN_SOURCE_FIELDS.joinToString("|", prefix = "$provider|") { field ->
            (obj[field] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
}

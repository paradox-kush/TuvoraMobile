package com.nuvio.app.features.watchprogress

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * B325 cause 3 — three-way merge of the synced Continue Watching preferences payload.
 *
 * The settings blob used to be applied server-wins on every pull, so a Next Up dismissal made here but not
 * yet pushed was overwritten by the older blob the pull carried, and the card came back. And a push whose
 * payload this device had edited kept its whole payload, dropping a dismissal another device had pushed.
 *
 * [base] is the payload as this device last synced it, [local] the payload now, [remote] the server's.
 *  - `dismissedNextUpKeys` merges as a set by what CHANGED: a key added here stays, a key removed here stays
 *    removed, and everything else follows the server (so another device's dismissal, and its undo when the
 *    show is watched again, both arrive). A set union would bring undone dismissals back.
 *  - every other key: the local value wins only where this device changed it since [base].
 * Pure; twins: NuvioMobile / NuvioDesktop commonMain, NuvioTV `core/sync/ContinueWatchingSettingsMerge.kt`.
 */
internal object ContinueWatchingSettingsMerge {
    private const val DISMISSED_KEY = "dismissedNextUpKeys"
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Returns the payload to adopt. [local] / [remote] are returned verbatim when they already are the
     * answer, so an unchanged payload never looks like an edit to the push signature.
     */
    fun merge(base: String?, local: String, remote: String): String {
        if (base == null) return remote
        if (local == remote) return remote
        if (local.isBlank()) return remote
        if (remote.isBlank()) return local
        val baseObj = parse(base) ?: return remote
        val localObj = parse(local) ?: return remote
        val remoteObj = parse(remote) ?: return remote

        val keys = LinkedHashSet<String>().apply { addAll(remoteObj.keys); addAll(localObj.keys) }
        val out = LinkedHashMap<String, JsonElement>()
        for (key in keys) {
            val value = if (key == DISMISSED_KEY) {
                mergeDismissed(baseObj[key], localObj[key], remoteObj[key])
            } else {
                if (localObj[key] != baseObj[key]) localObj[key] else remoteObj[key]
            }
            if (value != null) out[key] = value
        }
        val merged = JsonObject(out)
        return when (merged) {
            localObj -> local
            remoteObj -> remote
            else -> merged.toString()
        }
    }

    /** Set merge by delta against [base]; keys are normalised the way the repository normalises them. */
    fun mergeKeys(base: Set<String>, local: Set<String>, remote: Set<String>): Set<String> {
        val added = local - base
        val removed = base - local
        return (remote - removed) + added
    }

    private fun mergeDismissed(base: JsonElement?, local: JsonElement?, remote: JsonElement?): JsonElement? {
        val merged = mergeKeys(keysOf(base), keysOf(local), keysOf(remote))
        // Keep a side's own element when it already says the same thing, so order or legacy "key|x" spelling
        // alone never reads as an edit.
        if (remote != null && merged == keysOf(remote)) return remote
        if (merged.isEmpty() && remote == null) return local?.takeIf { keysOf(it).isEmpty() }
        if (local != null && merged == keysOf(local)) return local
        return JsonArray(merged.sorted().map { JsonPrimitive(it) })
    }

    private fun keysOf(element: JsonElement?): Set<String> =
        (element as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.map { it.trim().substringBefore("|") }
            ?.filter(String::isNotBlank)
            ?.toSet()
            .orEmpty()

    private fun parse(payload: String): JsonObject? =
        runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
}

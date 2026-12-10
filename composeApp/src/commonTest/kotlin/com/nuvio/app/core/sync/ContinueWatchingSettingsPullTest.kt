package com.nuvio.app.core.sync

import com.nuvio.app.features.watchprogress.ContinueWatchingSettingsMerge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** B325 cause 3: a settings pull carrying the older server blob must not undo a local Next Up dismissal. */
class ContinueWatchingSettingsPullTest {

    private fun payload(vararg dismissed: String, sortMode: String = "DEFAULT"): String =
        """{"isVisible":true,"sort_mode":"$sortMode","dismissedNextUpKeys":[${dismissed.joinToString(",") { "\"$it\"" }}]}"""

    private fun blob(cw: String) = MobileProfileSettingsBlob(
        features = MobileProfileSettingsFeatures(continueWatchingSettingsPayload = cw),
    )

    private fun dismissed(payload: String): Set<String> =
        ((Json.parseToJsonElement(payload) as JsonObject)["dismissedNextUpKeys"] as JsonArray)
            .map { it.jsonPrimitive.content }.toSet()

    @Test
    fun `a pull with an older blob does not resurrect a local dismissal`() {
        val base = blob(payload("tt1"))
        val local = blob(payload("tt1", "tt2"))      // dismissed tt2 here, not pushed yet
        val remote = blob(payload("tt1"))            // the server still has the older blob

        val adopted = holdLocalContinueWatchingEdits(base, local, remote)

        assertEquals(setOf("tt1", "tt2"), dismissed(adopted.features.continueWatchingSettingsPayload))
    }

    @Test
    fun `a dismissal made on another device arrives and the local one stays`() {
        val base = blob(payload("tt1"))
        val local = blob(payload("tt1", "tt2"))
        val remote = blob(payload("tt1", "tt3"))

        val adopted = holdLocalContinueWatchingEdits(base, local, remote)

        assertEquals(setOf("tt1", "tt2", "tt3"), dismissed(adopted.features.continueWatchingSettingsPayload))
    }

    @Test
    fun `an undo made elsewhere is not brought back by the merge`() {
        val base = blob(payload("tt1", "tt2"))
        val local = blob(payload("tt1", "tt2"))      // untouched here
        val remote = blob(payload("tt1"))            // tt2 was watched again elsewhere and undismissed

        assertEquals(remote, holdLocalContinueWatchingEdits(base, local, remote))
    }

    @Test
    fun `a dismissal removed locally stays removed`() {
        val merged = ContinueWatchingSettingsMerge.merge(
            base = payload("tt1", "tt2"),
            local = payload("tt1"),
            remote = payload("tt1", "tt2"),
        )

        assertEquals(setOf("tt1"), dismissed(merged))
    }

    @Test
    fun `other preferences follow the server unless changed here`() {
        val merged = ContinueWatchingSettingsMerge.merge(
            base = payload("tt1", sortMode = "DEFAULT"),
            local = payload("tt1", "tt2", sortMode = "DEFAULT"),
            remote = payload("tt1", sortMode = "RECENT"),
        )

        assertEquals(setOf("tt1", "tt2"), dismissed(merged))
        assertEquals("RECENT", (Json.parseToJsonElement(merged) as JsonObject)["sort_mode"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an untouched local payload adopts the server blob unchanged`() {
        val base = blob(payload("tt1"))
        val remote = blob(payload("tt1", "tt9"))

        assertEquals(remote, holdLocalContinueWatchingEdits(base, base, remote))
    }

    @Test
    fun `no baseline means the server wins as before`() {
        val remote = blob(payload("tt1"))

        assertEquals(remote, holdLocalContinueWatchingEdits(null, blob(payload("tt1", "tt2")), remote))
    }

    @Test
    fun `a push merge keeps a dismissal another device pushed`() {
        val merged = ContinueWatchingSettingsMerge.merge(
            base = payload("tt1"),
            local = payload("tt1", sortMode = "RECENT"),   // this device only changed the sort mode
            remote = payload("tt1", "tt5"),                // another device dismissed tt5
        )

        assertEquals(setOf("tt1", "tt5"), dismissed(merged))
        assertEquals("RECENT", (Json.parseToJsonElement(merged) as JsonObject)["sort_mode"]!!.jsonPrimitive.content)
    }
}

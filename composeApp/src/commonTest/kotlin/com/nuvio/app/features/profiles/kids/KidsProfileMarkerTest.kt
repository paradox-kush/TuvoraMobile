package com.nuvio.app.features.profiles.kids

// Own folder so tvosCore can run these (kids marker + management PIN gate) without the rest of the
// profiles tests: see tvosCore/build.gradle.kts commonTest.
import com.nuvio.app.features.profiles.*

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The kids-profile marker (D52): `is_kids` on sync_pull_profiles rows and on every
 * sync_push_profiles entry. The server keeps its stored flag when the key is absent, so a builder
 * that drops the field silently un-marks nothing and marks nothing — these tests fail if it does.
 */
class KidsProfileMarkerTest {

    // supabase-kt decodes leniently; mirror it for the pull side.
    private val pullJson = Json { ignoreUnknownKeys = true }

    // A plain Json (encodeDefaults = false): the key must be on the wire even when the value is false.
    private val pushJson = Json

    private val adult = NuvioProfile(profileIndex = 1, name = "Sam")
    private val kid = NuvioProfile(profileIndex = 2, name = "Mia", isKids = true)

    private fun encode(payloads: List<ProfilePushPayload>): List<JsonObject> =
        pushJson.encodeToJsonElement(ListSerializer(ProfilePushPayload.serializer()), payloads)
            .jsonArray.map { it.jsonObject }

    private fun List<JsonObject>.kidsFlagOf(profileIndex: Int): Boolean {
        val row = single { it.getValue("profile_index").jsonPrimitive.int == profileIndex }
        assertTrue("is_kids" in row, "payload row $profileIndex must carry is_kids")
        return row.getValue("is_kids").jsonPrimitive.boolean
    }

    // --- (a) pull decode ---------------------------------------------------------------------

    @Test
    fun `pull row with is_kids true decodes as a kids profile`() {
        val rows = pullJson.decodeFromString<List<NuvioProfile>>(
            """[{"profile_index":2,"name":"Mia","is_kids":true,"pin_enabled":false}]""",
        )
        assertTrue(rows.single().isKids)
    }

    @Test
    fun `pull row with is_kids false decodes as not kids`() {
        val rows = pullJson.decodeFromString<List<NuvioProfile>>(
            """[{"profile_index":1,"name":"Sam","is_kids":false}]""",
        )
        assertFalse(rows.single().isKids)
    }

    @Test
    fun `pull row from an older backend without is_kids defaults to false`() {
        val rows = pullJson.decodeFromString<List<NuvioProfile>>(
            """[{"profile_index":1,"name":"Sam","avatar_color_hex":"#1E88E5"}]""",
        )
        assertFalse(rows.single().isKids)
    }

    @Test
    fun `the local cache keeps the marker across a save and reload`() {
        val stored = pullJson.encodeToString(NuvioProfile.serializer(), kid)
        assertTrue(pullJson.decodeFromString(NuvioProfile.serializer(), stored).isKids)
    }

    // --- (b) push payload --------------------------------------------------------------------

    private fun editOf(profile: NuvioProfile, isKids: Boolean) = profile.toPushPayload().copy(isKids = isKids)

    @Test
    fun `update sends is_kids true when the editor turns it on`() {
        val rows = encode(
            ProfileSavePayloads.forUpdate(
                existing = listOf(adult, NuvioProfile(profileIndex = 2, name = "Mia")),
                edited = editOf(NuvioProfile(profileIndex = 2, name = "Mia"), isKids = true),
                editorActiveProfile = adult,
            ),
        )
        assertEquals(true, rows.kidsFlagOf(2), "edited row")
        assertEquals(false, rows.kidsFlagOf(1), "untouched adult row still sends is_kids false")
    }

    @Test
    fun `update sends is_kids false when the editor turns it off`() {
        val rows = encode(
            ProfileSavePayloads.forUpdate(
                existing = listOf(adult, kid),
                edited = editOf(kid, isKids = false),
                editorActiveProfile = adult,
            ),
        )
        assertEquals(false, rows.kidsFlagOf(2), "edited row")
    }

    @Test
    fun `editing another profile carries an existing kids marker through unchanged`() {
        val rows = encode(
            ProfileSavePayloads.forUpdate(
                existing = listOf(adult, kid),
                edited = editOf(adult, isKids = false).copy(name = "Sam renamed"),
                editorActiveProfile = null,
            ),
        )
        assertEquals(true, rows.kidsFlagOf(2), "the kid row must not be reset by an edit to row 1")
    }

    @Test
    fun `create sends is_kids for the new row and every existing row`() {
        val rows = encode(
            ProfileSavePayloads.forCreate(
                existing = listOf(adult, kid),
                newProfile = NuvioProfile(profileIndex = 3, name = "Leo").toPushPayload().copy(isKids = true),
                editorActiveProfile = null,
            ),
        )
        assertEquals(true, rows.kidsFlagOf(3), "new row")
        assertEquals(true, rows.kidsFlagOf(2), "existing kid row")
        assertEquals(false, rows.kidsFlagOf(1), "existing adult row")
    }

    // Picker context: the editor is opened from "Who's watching?", so editorActiveProfile is null even
    // though the repository's last-active profile was a kid. Red against the first commit, which
    // gated the save on ProfileRepository's last-active profile.

    @Test
    fun `save from the picker after a kids profile was last active applies the requested flag`() {
        val rows = encode(
            ProfileSavePayloads.forUpdate(
                existing = listOf(adult, kid),
                edited = editOf(kid, isKids = false),
                editorActiveProfile = null,
            ),
        )
        assertEquals(false, rows.kidsFlagOf(2), "a parent at the picker must be able to clear the kids flag")
    }

    @Test
    fun `create from the picker after a kids profile was last active applies the requested flag`() {
        val rows = encode(
            ProfileSavePayloads.forCreate(
                existing = listOf(adult, kid),
                newProfile = NuvioProfile(profileIndex = 3, name = "New").toPushPayload().copy(isKids = true),
                editorActiveProfile = null,
            ),
        )
        assertEquals(true, rows.kidsFlagOf(3), "a parent at the picker must be able to create a kids profile")
    }

    @Test
    fun `inside a kids session a save keeps the stored flag whatever the editor asked`() {
        val off = ProfileSavePayloads.forUpdate(
            existing = listOf(adult, kid),
            edited = editOf(kid, isKids = false),
            editorActiveProfile = kid,
        )
        assertEquals(true, encode(off).kidsFlagOf(2), "a kid cannot switch their own marker off")

        val on = ProfileSavePayloads.forUpdate(
            existing = listOf(adult, kid),
            edited = editOf(adult, isKids = true),
            editorActiveProfile = kid,
        )
        assertEquals(false, encode(on).kidsFlagOf(1), "a kid cannot mark another profile")

        val created = ProfileSavePayloads.forCreate(
            existing = listOf(adult, kid),
            newProfile = NuvioProfile(profileIndex = 3, name = "Leo").toPushPayload().copy(isKids = true),
            editorActiveProfile = kid,
        )
        assertEquals(false, encode(created).kidsFlagOf(3), "a profile created inside a kids session starts unmarked")
    }

    @Test
    fun `local-only saves keep the marker on the profile list`() {
        val payloads = ProfileSavePayloads.forUpdate(
            existing = listOf(adult, NuvioProfile(profileIndex = 2, name = "Mia")),
            edited = editOf(NuvioProfile(profileIndex = 2, name = "Mia"), isKids = true),
            editorActiveProfile = null,
        )
        val local = payloads.map { it.toLocalProfile(userId = "") }
        assertEquals(listOf(false, true), local.map { it.isKids })
    }

    // --- (c) policy --------------------------------------------------------------------------

    @Test
    fun `an adult profile can change the kids marker`() {
        assertTrue(KidsProfilePolicy.canChangeKidsFlag(adult))
    }

    @Test
    fun `a kids profile cannot change the kids marker`() {
        assertFalse(KidsProfilePolicy.canChangeKidsFlag(kid))
    }

    @Test
    fun `with no active profile the marker can be changed`() {
        assertTrue(KidsProfilePolicy.canChangeKidsFlag(null))
    }

    @Test
    fun `kidsFlagToSave takes the request only when the active profile may change it`() {
        assertEquals(true, KidsProfilePolicy.kidsFlagToSave(adult, current = false, requested = true))
        assertEquals(false, KidsProfilePolicy.kidsFlagToSave(adult, current = true, requested = false))
        assertEquals(true, KidsProfilePolicy.kidsFlagToSave(kid, current = true, requested = false))
        assertEquals(false, KidsProfilePolicy.kidsFlagToSave(kid, current = false, requested = true))
    }
}

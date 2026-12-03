package com.nuvio.app.features.profilecopy

import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import com.nuvio.app.features.profilecopy.internal.CopyCredential
import com.nuvio.app.features.profilecopy.internal.ProfileCopyPolicy
import com.nuvio.app.features.profilecopy.internal.ProfileSetupCopyRow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileCopyPolicyTest {
    private val p = ProfileCopyPolicy
    private val request = ProfileCopyRequest(sourceProfileId = 1, targetProfileId = 3, copyApiKeys = true)

    @Test
    fun `each app copies only its own settings platform`() {
        val mobile = p.rpcParams(request, "mobile")
        assertEquals(JsonPrimitive(1), mobile["p_source_profile_id"])
        assertEquals(JsonPrimitive(3), mobile["p_target_profile_id"])
        assertEquals(JsonPrimitive(false), mobile["p_copy_tv"])
        assertEquals(JsonPrimitive(true), mobile["p_copy_mobile"])
        assertEquals(JsonPrimitive(false), mobile["p_copy_desktop"])
        assertEquals(JsonPrimitive(true), p.rpcParams(request, "desktop")["p_copy_desktop"])
        assertEquals(JsonPrimitive(false), p.rpcParams(request, "desktop")["p_copy_mobile"])
    }

    @Test
    fun `only Apple TV sends the tvos flag so older servers still answer the others`() {
        assertNull(p.rpcParams(request, "mobile")["p_copy_tvos"])
        assertNull(p.rpcParams(request, "desktop")["p_copy_tvos"])
        val tvos = p.rpcParams(request, "tvos")
        assertEquals(JsonPrimitive(true), tvos["p_copy_tvos"])
        assertEquals(JsonPrimitive(false), tvos["p_copy_mobile"])
    }

    @Test
    fun `API keys never travel through the copy RPC`() {
        assertEquals(JsonPrimitive(false), p.rpcParams(request, "mobile")["p_copy_provider_credentials"])
        assertEquals(JsonPrimitive(false), p.rpcParams(request, "mobile")["p_replace_provider_credentials"])
    }

    @Test
    fun `an unknown platform is refused instead of copying nothing`() {
        assertFailsWith<IllegalArgumentException> { p.rpcParams(request, "home_catalog_shared") }
    }

    @Test
    fun `the copy landed only when this platform reports copied or unchanged for this pair`() {
        assertTrue(p.landed(ProfileSetupCopyRow(1, 3, mobileStatus = "copied"), request, "mobile"))
        assertTrue(p.landed(ProfileSetupCopyRow(1, 3, desktopStatus = "unchanged"), request, "desktop"))
        assertTrue(p.landed(ProfileSetupCopyRow(1, 3, tvosStatus = "copied"), request, "tvos"))
        // Another platform's status does not count, nor a missing column (server without tvos support).
        assertFalse(p.landed(ProfileSetupCopyRow(1, 3, tvStatus = "copied", mobileStatus = "not_selected"), request, "mobile"))
        assertFalse(p.landed(ProfileSetupCopyRow(1, 3, tvStatus = "copied"), request, "tvos"))
        // A row for other profiles, or no row at all, is not a success.
        assertFalse(p.landed(ProfileSetupCopyRow(2, 3, mobileStatus = "copied"), request, "mobile"))
        assertFalse(p.landed(null, request, "mobile"))
    }

    @Test
    fun `the server row decodes with its extra columns and an empty answer is no row`() {
        val body = """[{"source_profile_id":1,"target_profile_id":3,"tv_status":"not_selected","mobile_status":"copied",
            "desktop_status":"not_selected","provider_credentials_status":"not_selected","provider_credentials_found":0,
            "provider_credentials_written":0,"provider_credentials_preserved":0}]"""
        val row = p.decodeRow(body)
        assertEquals(ProfileSetupCopyRow(1, 3, "not_selected", "copied", "not_selected", null), row)
        assertTrue(p.landed(row, request, "mobile"))
        assertNull(p.decodeRow("[]"))
    }

    @Test
    fun `server errors read as reasons the user can act on`() {
        assertEquals(ProfileCopyFailure.RateLimited, p.classify("sync_copy_profile_setup: rate limited, try again in a few minutes"))
        assertEquals(ProfileCopyFailure.SourceHasNoSettings, p.classify("sync_copy_profile_setup: profile 2 has no mobile settings to copy"))
        assertEquals(ProfileCopyFailure.SignInRequired, p.classify("sync_copy_profile_setup: not authenticated"))
        assertEquals(ProfileCopyFailure.Unavailable, p.classify("Could not find the function public.sync_copy_profile_setup"))
        assertEquals(ProfileCopyFailure.Unavailable, p.classify(null))
    }

    @Test
    fun `only missing API keys are copied and existing ones are kept`() {
        val source = listOf(cred("tmdb", "src-tmdb"), cred("mdblist", "src-mdb"), cred("debrid:rd", "src-rd"), cred("introdb", ""))
        val target = listOf(cred("TMDB", "own-tmdb"), cred("mdblist", "  "))
        val missing = p.missingCredentials(source, target)
        assertEquals(listOf("mdblist", "debrid:rd"), missing.map { it.provider })
        assertEquals(JsonPrimitive("src-mdb"), missing.first().credentialJson["api_key"])
    }

    @Test
    fun `no source keys means nothing to copy`() {
        assertTrue(p.missingCredentials(emptyList(), listOf(cred("tmdb", "x"))).isEmpty())
    }

    private fun cred(provider: String, value: String) =
        CopyCredential(provider, buildJsonObject { put("api_key", value) })
}

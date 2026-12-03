package com.nuvio.app.features.profilecopy.internal

import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One row of `sync_copy_profile_setup`. Columns a client does not ask about may be absent on older servers. */
@Serializable
internal data class ProfileSetupCopyRow(
    @SerialName("source_profile_id") val sourceProfileId: Int,
    @SerialName("target_profile_id") val targetProfileId: Int,
    @SerialName("tv_status") val tvStatus: String? = null,
    @SerialName("mobile_status") val mobileStatus: String? = null,
    @SerialName("desktop_status") val desktopStatus: String? = null,
    @SerialName("tvos_status") val tvosStatus: String? = null,
)

/** A provider credential row as `sync_pull_provider_credentials` returns it (provider + its JSON). */
internal data class CopyCredential(val provider: String, val credentialJson: JsonObject)

/**
 * The decisions of a copy, pure so they test without Supabase: the RPC parameters for this app's settings
 * platform, whether the server's answer means the copy landed, how an error reads, and which API keys to copy.
 */
internal object ProfileCopyPolicy {
    private val COPIED_STATUSES = setOf("copied", "unchanged")
    private val rowJson = Json { ignoreUnknownKeys = true }

    /** The RPC's first row; extra columns (credential counters, future platforms) are ignored. Null when empty. */
    fun decodeRow(body: String): ProfileSetupCopyRow? =
        rowJson.decodeFromString<List<ProfileSetupCopyRow>>(body).firstOrNull()

    /**
     * Copies only this app's own blob ([platform] = the profile_settings platform key it syncs under), as
     * NuvioTV copies only "tv". `p_copy_tvos` is sent only by Apple TV, so the other apps keep working
     * against a server that predates it. Credentials never go through the RPC (see [missingCredentials]).
     */
    fun rpcParams(request: ProfileCopyRequest, platform: String): JsonObject {
        require(platform in SUPPORTED_PLATFORMS) { "unsupported settings platform $platform" }
        return buildJsonObject {
            put("p_source_profile_id", request.sourceProfileId)
            put("p_target_profile_id", request.targetProfileId)
            put("p_copy_tv", platform == "tv")
            put("p_copy_mobile", platform == "mobile")
            put("p_copy_desktop", platform == "desktop")
            if (platform == "tvos") put("p_copy_tvos", true)
            put("p_copy_provider_credentials", false)
            put("p_replace_provider_credentials", false)
        }
    }

    /** True when the row answers this request and this platform's blob was copied (or already equal). */
    fun landed(row: ProfileSetupCopyRow?, request: ProfileCopyRequest, platform: String): Boolean {
        if (row == null) return false
        if (row.sourceProfileId != request.sourceProfileId || row.targetProfileId != request.targetProfileId) return false
        val status = when (platform) {
            "tv" -> row.tvStatus
            "mobile" -> row.mobileStatus
            "desktop" -> row.desktopStatus
            "tvos" -> row.tvosStatus
            else -> null
        }
        return status in COPIED_STATUSES
    }

    /** Reads the server's error text (sync_copy_profile_setup's own messages) into a reason the user can act on. */
    fun classify(message: String?): ProfileCopyFailure {
        val text = message.orEmpty().lowercase()
        return when {
            "rate limited" in text -> ProfileCopyFailure.RateLimited
            "settings to copy" in text -> ProfileCopyFailure.SourceHasNoSettings
            "not authenticated" in text || "jwt" in text -> ProfileCopyFailure.SignInRequired
            else -> ProfileCopyFailure.Unavailable
        }
    }

    /**
     * NuvioTV's "API Keys: Copy Missing Keys": every source key the target does not have yet (absent or
     * blank). Keys the target already has are kept, never overwritten.
     */
    fun missingCredentials(source: List<CopyCredential>, target: List<CopyCredential>): List<CopyCredential> {
        val targetHas = target.filter { it.hasValue() }.map { it.provider.lowercase() }.toSet()
        return source.filter { it.hasValue() && it.provider.lowercase() !in targetHas }
            .distinctBy { it.provider.lowercase() }
    }

    private fun CopyCredential.hasValue(): Boolean =
        credentialJson.values.any { (it as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true }

    private val SUPPORTED_PLATFORMS = setOf("tv", "mobile", "desktop", "tvos")
}

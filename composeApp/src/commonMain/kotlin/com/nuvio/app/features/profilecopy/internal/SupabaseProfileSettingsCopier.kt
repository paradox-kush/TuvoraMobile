package com.nuvio.app.features.profilecopy.internal

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.MOBILE_SYNC_PLATFORM
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.core.sync.ProviderCredentialSync
import com.nuvio.app.core.sync.SupabaseProviderCredential
import com.nuvio.app.core.sync.SyncSession
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import com.nuvio.app.features.profilecopy.api.ProfileCopyResult
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopier
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The account-side copy (NuvioTV ProfileSettingsSyncService.copyProfileSetup, signed-in branch):
 *  1. the source is the profile in use → push its current settings first, so the server copies what is on screen;
 *  2. `sync_copy_profile_setup` copies this app's settings blob server-side (atomic, owner-scoped);
 *  3. optionally copy the API keys the target is missing (existing ones kept);
 *  4. the target is the profile in use → pull, so the new settings apply now (other profiles get them on switch).
 */
internal class SupabaseProfileSettingsCopier(
    private val platform: String = MOBILE_SYNC_PLATFORM,
) : ProfileSettingsCopier {
    private val log = Logger.withTag("ProfileSettingsCopy")

    override suspend fun copy(request: ProfileCopyRequest): ProfileCopyResult {
        if (request.sourceProfileId == request.targetProfileId) return ProfileCopyResult.Failed(ProfileCopyFailure.Unavailable)
        if (!SyncSession.canSync()) return ProfileCopyResult.Failed(ProfileCopyFailure.SignInRequired)
        return try {
            val active = ProfileRepository.activeProfileId
            if (request.sourceProfileId == active && !ProfileSettingsSync.pushCurrentProfileToRemote()) {
                return ProfileCopyResult.Failed(ProfileCopyFailure.Unavailable)
            }
            val params = buildJsonObject {
                ProfileCopyPolicy.rpcParams(request, platform).forEach { (k, v) -> put(k, v) }
                putSyncOriginClientId()
            }
            val row = ProfileCopyPolicy.decodeRow(
                SupabaseProvider.client.postgrest.rpc("sync_copy_profile_setup", params).data,
            )
            if (!ProfileCopyPolicy.landed(row, request, platform)) {
                log.w { "copy ${request.sourceProfileId}->${request.targetProfileId}: unexpected answer $row" }
                return ProfileCopyResult.Failed(ProfileCopyFailure.Unavailable)
            }
            if (request.copyApiKeys) copyMissingKeys(request)
            // The account now holds the copy. Applying it to the profile in use is best effort: a failed refresh
            // here must not report "could not copy" for a copy that landed (the next sync picks it up).
            if (request.targetProfileId == ProfileRepository.activeProfileId) {
                runCatching { ProfileSettingsSync.pull(request.targetProfileId) }
                    .onFailure { if (it is CancellationException) throw it; log.w(it) { "apply copied settings failed" } }
                if (request.copyApiKeys) {
                    runCatching { ProviderCredentialSync.syncFromRemote(request.targetProfileId) }
                        .onFailure { if (it is CancellationException) throw it; log.w(it) { "apply copied keys failed" } }
                }
            }
            ProfileCopyResult.Copied
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.e(e) { "copy ${request.sourceProfileId}->${request.targetProfileId} failed" }
            ProfileCopyResult.Failed(ProfileCopyPolicy.classify(e.message))
        }
    }

    private suspend fun copyMissingKeys(request: ProfileCopyRequest) {
        val missing = ProfileCopyPolicy.missingCredentials(
            source = pullCredentials(request.sourceProfileId),
            target = pullCredentials(request.targetProfileId),
        )
        if (missing.isEmpty()) return
        SupabaseProvider.client.postgrest.rpc(
            "sync_push_provider_credentials",
            buildJsonObject {
                put("p_profile_id", request.targetProfileId)
                put("p_credentials", buildJsonArray {
                    missing.forEach { c ->
                        add(buildJsonObject {
                            put("provider", c.provider)
                            put("credential_json", c.credentialJson)
                        })
                    }
                })
                putSyncOriginClientId()
            },
        )
    }

    private suspend fun pullCredentials(profileId: Int): List<CopyCredential> =
        SupabaseProvider.client.postgrest
            .rpc("sync_pull_provider_credentials", buildJsonObject { put("p_profile_id", profileId) })
            .decodeList<SupabaseProviderCredential>()
            .map { CopyCredential(it.provider, it.credentialJson) }
}

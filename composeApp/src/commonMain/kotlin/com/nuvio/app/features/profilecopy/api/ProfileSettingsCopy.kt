package com.nuvio.app.features.profilecopy.api

/**
 * "Copy Settings": one profile's supported settings for THIS app replace another profile's, once.
 * NuvioTV's ProfileSettingsSyncService.copyProfileSetup, ported as behaviour: the server half is the
 * `sync_copy_profile_setup` RPC (nuvio-backend 20261030120000), which copies the profile_settings blob of the
 * caller's platform (tv / mobile / desktop / tvos) inside one owner-scoped transaction. API keys never travel
 * through that RPC; when asked, the missing ones are copied after it (existing keys are kept).
 *
 * Not copied (NuvioTV's list): OAuth, addons, plugins, home layout, PIN, history, library, downloads and
 * device-specific settings.
 */
data class ProfileCopyRequest(
    val sourceProfileId: Int,
    val targetProfileId: Int,
    val copyApiKeys: Boolean,
)

/** Why a copy failed — each maps to a plain message with Retry; never "nothing happened". */
enum class ProfileCopyFailure {
    /** Copying goes through the account; a signed-out or guest session cannot copy. */
    SignInRequired,
    /** The source profile has never saved settings for this app, so there is nothing to copy. */
    SourceHasNoSettings,
    /** More than 20 copies in 10 minutes (server rate limit). */
    RateLimited,
    /** No answer before the deadline. */
    TimedOut,
    /** Network, server or an unexpected answer. */
    Unavailable,
}

sealed interface ProfileCopyResult {
    data object Copied : ProfileCopyResult
    data class Failed(val reason: ProfileCopyFailure) : ProfileCopyResult
}

/** The port: performs one copy. Provided at process init ([ProfileSettingsCopyAccess]). */
fun interface ProfileSettingsCopier {
    suspend fun copy(request: ProfileCopyRequest): ProfileCopyResult
}

/** A profile as the copy screens need it (neutral: no repository type crosses the port). */
data class ProfileCopyCandidate(
    val profileId: Int,
    val name: String,
    val isPrimary: Boolean,
)

/** Registry for the port, set once at process init (FeatureContributions) so iPhone and Apple TV find it too. */
object ProfileSettingsCopyAccess {
    private var copier: ProfileSettingsCopier? = null

    fun register(c: ProfileSettingsCopier) {
        copier = c
    }

    /** Null until registered: the entry point is hidden rather than offering a copy that cannot run. */
    fun current(): ProfileSettingsCopier? = copier

    fun resetForTest() {
        copier = null
    }
}

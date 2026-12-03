package com.tuvora.tvos.screens

import com.nuvio.app.features.profilecopy.api.ProfileCopyCandidate
import com.nuvio.app.features.profilecopy.api.ProfileCopyChoices
import com.nuvio.app.features.profilecopy.api.ProfileCopyController
import com.nuvio.app.features.profilecopy.api.ProfileCopyFailure
import com.nuvio.app.features.profilecopy.api.ProfileCopyRequest
import com.nuvio.app.features.profilecopy.api.ProfileCopyResult
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopier
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopyAccess
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.PRIMARY_PROFILE_INDEX
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Apple TV's "Copy Settings to <profile>" (NuvioTV ProfileSettingsCopyDialogs.kt): the decisions and copy for
 * the SwiftUI dialog in ProfileManageViews.swift. The copy itself is the shared [ProfileSettingsCopier] port
 * (sync_copy_profile_setup with p_copy_tvos), bounded by the same deadline the phone uses.
 * Copy is NuvioTV's English, with "TV settings" read as Apple TV's own.
 */
object TvProfileCopy {
    const val TITLE_PREFIX = "Copy Settings to "
    const val SUBTITLE = "Choose a source profile. Its supported Apple TV settings will replace this profile’s settings once."
    const val FROM = "Copy from"
    const val ACTION = "Copy Settings"
    const val COPYING = "Copying…"
    const val RETRY = "Retry"
    const val CANCEL = "Cancel"
    const val CREDENTIALS_ON = "API Keys: Copy Missing Keys"
    const val CREDENTIALS_OFF = "API Keys: Do Not Copy"
    /** The copy's deadline, for Swift (same as the phone's). */
    const val DEADLINE_MS: Long = ProfileCopyController.COPY_DEADLINE_MS
    const val DETAILS = "Existing API keys are kept. OAuth, addons, plugins, home layout, PIN, history, library, downloads, and device-specific settings stay unchanged."

    /** Null when no copier is registered: the option is then not offered at all. */
    var copierOverride: ProfileSettingsCopier? = null
    private fun copier(): ProfileSettingsCopier? = copierOverride ?: ProfileSettingsCopyAccess.current()

    fun isAvailable(): Boolean = copier() != null

    fun title(targetName: String): String = TITLE_PREFIX + targetName

    fun sourceLabel(name: String, isPrimary: Boolean): String = if (isPrimary) "$name (Primary)" else name

    fun credentialsLabel(copyApiKeys: Boolean): String = if (copyApiKeys) CREDENTIALS_ON else CREDENTIALS_OFF

    fun success(sourceName: String, targetName: String): String = "Settings copied from $sourceName to $targetName."

    /** Every other profile, primary first. */
    fun sources(targetIndex: Int, profiles: List<NuvioProfile>): List<ProfileCopyCandidate> =
        ProfileCopyChoices.sources(targetIndex, profiles.map { it.candidate() })

    fun defaultSourceIndex(targetIndex: Int, profiles: List<NuvioProfile>): Int? =
        ProfileCopyChoices.defaultSource(sources(targetIndex, profiles))

    fun message(failure: ProfileCopyFailure): String = when (failure) {
        ProfileCopyFailure.SignInRequired -> "Sign in to copy settings between profiles."
        ProfileCopyFailure.SourceHasNoSettings ->
            "That profile has no Apple TV settings saved yet, so there is nothing to copy. Open it once, then try again."
        ProfileCopyFailure.RateLimited -> "Too many copies in a short time. Try again in a few minutes."
        ProfileCopyFailure.TimedOut -> "Copying is taking too long. Check your connection and try again."
        ProfileCopyFailure.Unavailable -> "Could not copy settings. Check your connection and try again."
    }

    /**
     * Runs one copy. Returns null when it landed, else the message to show next to Retry. Never hangs past
     * [deadlineMs]; never reports success it did not get.
     * Name must not START with copy / mutableCopy / new / alloc / init: Kotlin/Native's Objective-C export prefixes
     * `do` to any such name (Objective-C method families), so `copy` became NSObject's copy() and `copySettings`
     * became `doCopySettings` in Swift.
     */
    suspend fun runProfileCopy(
        sourceIndex: Int,
        targetIndex: Int,
        copyApiKeys: Boolean,
        deadlineMs: Long = ProfileCopyController.COPY_DEADLINE_MS,
    ): String? {
        val c = copier() ?: return message(ProfileCopyFailure.Unavailable)
        val result = withTimeoutOrNull(deadlineMs) {
            c.copy(ProfileCopyRequest(sourceIndex, targetIndex, copyApiKeys))
        } ?: ProfileCopyResult.Failed(ProfileCopyFailure.TimedOut)
        return when (result) {
            ProfileCopyResult.Copied -> null
            is ProfileCopyResult.Failed -> message(result.reason)
        }
    }

    private fun NuvioProfile.candidate() = ProfileCopyCandidate(profileIndex, name, profileIndex == PRIMARY_PROFILE_INDEX)
}

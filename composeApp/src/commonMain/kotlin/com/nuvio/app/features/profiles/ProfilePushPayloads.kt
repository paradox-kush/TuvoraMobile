package com.nuvio.app.features.profiles

/**
 * The sync_push_profiles payloads for create / update, and their local-only mirror.
 *
 * sync_push_profiles takes the whole profile list, so every save rebuilds every row; a field one
 * builder forgets is a field that save resets. Pulled out of [ProfileRepository] so that is tested
 * without the network (the kids marker in particular).
 */
internal object ProfilePushPayloads {

    /** An unchanged row, carried as stored. */
    fun unchanged(profile: NuvioProfile): ProfilePushPayload = ProfilePushPayload(
        profileIndex = profile.profileIndex,
        name = profile.name,
        avatarColorHex = profile.avatarColorHex,
        usesPrimaryAddons = profile.usesPrimaryAddons,
        usesPrimaryPlugins = profile.usesPrimaryPlugins,
        avatarId = profile.avatarId,
        avatarUrl = profile.avatarUrl,
        profileBackgroundId = profile.profileBackgroundId,
        profileBackgroundUrl = profile.profileBackgroundUrl,
        isKids = profile.isKids,
    )

    fun forCreate(
        existing: List<NuvioProfile>,
        active: NuvioProfile?,
        nextIndex: Int,
        name: String,
        avatarColorHex: String,
        avatarId: String?,
        avatarUrl: String?,
        usesPrimaryAddons: Boolean,
        isKids: Boolean,
    ): List<ProfilePushPayload> = existing.map(::unchanged) + ProfilePushPayload(
        profileIndex = nextIndex,
        name = name,
        avatarColorHex = avatarColorHex,
        usesPrimaryAddons = usesPrimaryAddons,
        avatarId = avatarId,
        avatarUrl = avatarUrl,
        isKids = KidsProfilePolicy.kidsFlagToSave(active, current = false, requested = isKids),
    )

    fun forUpdate(
        profiles: List<NuvioProfile>,
        active: NuvioProfile?,
        profileIndex: Int,
        name: String,
        avatarColorHex: String,
        avatarId: String?,
        avatarUrl: String?,
        profileBackgroundId: String?,
        profileBackgroundUrl: String?,
        usesPrimaryAddons: Boolean,
        isKids: Boolean,
    ): List<ProfilePushPayload> = profiles.map { profile ->
        if (profile.profileIndex == profileIndex) {
            ProfilePushPayload(
                profileIndex = profileIndex,
                name = name,
                avatarColorHex = avatarColorHex,
                usesPrimaryAddons = usesPrimaryAddons,
                avatarId = avatarId,
                avatarUrl = avatarUrl,
                profileBackgroundId = profileBackgroundId,
                profileBackgroundUrl = profileBackgroundUrl,
                isKids = KidsProfilePolicy.kidsFlagToSave(active, current = profile.isKids, requested = isKids),
            )
        } else {
            unchanged(profile)
        }
    }

    /** Signed-out / local-only: the payloads become the profile list directly. */
    fun toLocalProfiles(payloads: List<ProfilePushPayload>, userId: String): List<NuvioProfile> =
        payloads.map { p ->
            NuvioProfile(
                id = "",
                userId = userId,
                profileIndex = p.profileIndex,
                name = p.name,
                avatarColorHex = p.avatarColorHex,
                avatarId = p.avatarId,
                avatarUrl = p.avatarUrl,
                profileBackgroundId = p.profileBackgroundId,
                profileBackgroundUrl = p.profileBackgroundUrl,
                usesPrimaryAddons = p.usesPrimaryAddons,
                usesPrimaryPlugins = p.usesPrimaryPlugins,
                isKids = p.isKids,
            )
        }.sortedBy { it.profileIndex }
}

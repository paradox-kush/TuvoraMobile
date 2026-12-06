package com.nuvio.app.features.profiles

/**
 * Builds the whole-account `sync_push_profiles` list for a create or an edit. Pure, so the kids gate
 * and the "every other profile is carried unchanged" rule test without the repository.
 *
 * [editorActiveProfile] is the profile whose session the editor was opened from — null from the
 * "Who's watching?" picker — and is the same value the editor screen gave [KidsProfilePolicy].
 */
object ProfileSavePayloads {
    fun forCreate(
        existing: List<NuvioProfile>,
        newProfile: ProfilePushPayload,
        editorActiveProfile: NuvioProfile?,
    ): List<ProfilePushPayload> =
        existing.map { it.toPushPayload() } + newProfile.copy(
            isKids = KidsProfilePolicy.kidsFlagToSave(
                active = editorActiveProfile,
                current = false,
                requested = newProfile.isKids,
            ),
        )

    /** [edited] carries the requested values; profiles other than its index are sent unchanged. */
    fun forUpdate(
        existing: List<NuvioProfile>,
        edited: ProfilePushPayload,
        editorActiveProfile: NuvioProfile?,
    ): List<ProfilePushPayload> =
        existing.map { profile ->
            if (profile.profileIndex == edited.profileIndex) {
                edited.copy(
                    isKids = KidsProfilePolicy.kidsFlagToSave(
                        active = editorActiveProfile,
                        current = profile.isKids,
                        requested = edited.isKids,
                    ),
                )
            } else {
                profile.toPushPayload()
            }
        }
}

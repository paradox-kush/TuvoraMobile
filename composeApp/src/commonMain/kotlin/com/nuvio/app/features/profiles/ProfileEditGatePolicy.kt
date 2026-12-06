package com.nuvio.app.features.profiles

/**
 * Who must enter a PIN before profiles can be managed (owner decision 2026-12-06: "require a PIN to
 * edit profiles"). Without it the kids marker ([NuvioProfile.isKids]) could be switched off by the
 * kid from the "Who's watching?" picker, where nobody is inside a profile.
 *
 * A guardian is an adult (non-kids) profile with a PIN. A kids profile's PIN never unlocks
 * management. Signed-out / local profiles carry no PIN, so they have no guardians and no gate.
 */
object ProfileEditGatePolicy {
    fun pinGuardians(profiles: List<NuvioProfile>): List<NuvioProfile> =
        profiles.filter { !it.isKids && it.pinEnabled }

    /**
     * True when management needs a guardian's PIN. [sessionProfile] is the profile whose session
     * management was opened from — null at the picker, so the picker asks whenever a guardian
     * exists. An adult already inside their own PIN-protected profile is not asked again.
     */
    fun requiresPin(profiles: List<NuvioProfile>, sessionProfile: NuvioProfile?): Boolean {
        val guardians = pinGuardians(profiles)
        if (guardians.isEmpty()) return false
        return sessionProfile == null || guardians.none { it.profileIndex == sessionProfile.profileIndex }
    }

    /** The account has a kids profile but no guardian: hint at setting a PIN, never block. */
    fun noPinHint(profiles: List<NuvioProfile>): Boolean =
        profiles.any { it.isKids } && pinGuardians(profiles).isEmpty()
}

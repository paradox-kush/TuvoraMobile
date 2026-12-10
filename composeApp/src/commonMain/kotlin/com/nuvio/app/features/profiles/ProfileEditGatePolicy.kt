package com.nuvio.app.features.profiles

/**
 * Who must enter a PIN before profiles can be managed (owner decision 2026-12-06: "require a PIN to
 * edit profiles"). Without it the kids marker ([NuvioProfile.isKids]) could be switched off by the
 * kid from the "Who's watching?" picker, where nobody is inside a profile.
 *
 * A guardian is an adult (non-kids) profile with a PIN. A kids profile's PIN never unlocks
 * management. Local-only profiles (never signed in) carry no PIN, so they have no guardians and no
 * gate. A signed-out session that kept its cached profiles can still list guardians: the gate then
 * applies and answers "sign in" ([ProfileEditGateState.SignInRequired]) without a network call,
 * since there is no session to check the PIN against.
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

    /**
     * The profile the editor treats as "inside" for the kids lock ([KidsProfilePolicy]): the session
     * profile, unless a guardian has unlocked management — a parent who entered their PIN during a
     * kid's session may change the flag. Null at the picker (no session).
     */
    fun editorActiveProfile(sessionProfile: NuvioProfile?, gateUnlocked: Boolean): NuvioProfile? =
        if (gateUnlocked) null else sessionProfile

    /** The account has a kids profile but no guardian: hint at setting a PIN, never block. */
    fun noPinHint(profiles: List<NuvioProfile>): Boolean =
        profiles.any { it.isKids } && pinGuardians(profiles).isEmpty()
}

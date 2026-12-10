package com.nuvio.app.features.profiles

/**
 * Who may change a profile's kids marker ([NuvioProfile.isKids]).
 *
 * Owner decision 2026-12-06 (design D52): the Tuvora Assistant is unavailable on kids profiles. The
 * marker would be pointless if the kid could switch it off from their own profile, so changing it is
 * refused while the editor is open from inside a kids profile's session. The marker does not filter
 * content.
 *
 * `active` is the EDITOR's context, never the repository's last-active profile: at the "Who's
 * watching?" picker nobody is inside a profile, so callers pass null there and the flag is unlocked
 * (coordinator decision 2026-12-06). Reading last-active state locked a parent out, and made the save
 * silently keep the old value, whenever a kid had used the app last. Kids at the picker are kept out
 * by the management PIN gate ([ProfileEditGatePolicy]) instead.
 */
object KidsProfilePolicy {
    /** False while the editor runs inside a kids profile's session; true otherwise, including null. */
    fun canChangeKidsFlag(active: NuvioProfile?): Boolean = active?.isKids != true

    /**
     * The flag to save: [requested] when [active] may change it, otherwise [current] unchanged.
     * Applied at the repository seam with the same [active] the UI checked.
     */
    fun kidsFlagToSave(active: NuvioProfile?, current: Boolean, requested: Boolean): Boolean =
        if (canChangeKidsFlag(active)) requested else current
}

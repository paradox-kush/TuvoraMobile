package com.nuvio.app.features.profiles

/**
 * Who may change a profile's kids marker ([NuvioProfile.isKids]).
 *
 * The marker switches the Tuvora Assistant off for that profile (D52); it does not filter content.
 * From inside a kids profile nobody can change it — not the profile's own flag (a kid can't switch
 * it off) and not anyone else's. Pure, so the editor, the repository gate and Apple TV share it.
 */
object KidsProfilePolicy {

    /** False while a kids profile is the active one; true otherwise (including before any is active). */
    fun canChangeKidsFlag(active: NuvioProfile?): Boolean = active?.isKids != true

    /**
     * The flag a save should carry: what the editor asked for when [active] may change it, otherwise
     * the stored value ([current]; false for a profile being created).
     */
    fun kidsFlagToSave(active: NuvioProfile?, current: Boolean, requested: Boolean): Boolean =
        if (canChangeKidsFlag(active)) requested else current
}

package com.nuvio.app.features.profiles

/**
 * Where a new profile may go, decided before anything is written (upstream 8799c78ab / c81c276b5, ported onto the
 * fork's local-only sessions). The profile list must be a successful, fresh read: a failed read is `null`, and
 * claiming an index from it is what overwrote the primary profile upstream (#2815).
 */
internal object ProfileCreationPolicy {

    sealed interface Decision {
        data class Create(val profileIndex: Int) : Decision
        data class Refuse(val result: ProfileCreationResult) : Decision
    }

    /**
     * @param existing the profiles just read for this account, or null when the read failed.
     * @param authChanged the session changed (signed out, switched account) while the list was read.
     */
    fun decide(existing: List<NuvioProfile>?, authChanged: Boolean, maxProfiles: Int = MAX_PROFILES): Decision {
        if (authChanged) return Decision.Refuse(ProfileCreationResult.SignInRequired)
        if (existing == null) return Decision.Refuse(ProfileCreationResult.Failed)
        val occupied = existing.mapTo(HashSet()) { it.profileIndex }
        val next = (1..maxProfiles).firstOrNull { it !in occupied }
            ?: return Decision.Refuse(ProfileCreationResult.LimitReached)
        return Decision.Create(next)
    }
}

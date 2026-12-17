package com.nuvio.app.features.profiles

import com.nuvio.app.features.profiles.ProfileCreationPolicy.Decision
import kotlin.test.Test
import kotlin.test.assertEquals

class ProfileCreationPolicyTest {

    private fun profile(index: Int) = NuvioProfile(profileIndex = index, name = "Viewer $index")

    @Test
    fun a_failed_read_never_claims_an_index() {
        // Upstream #2815: an empty list from a failed read looked like "no profiles", so index 1 (the primary) was reused.
        assertEquals(Decision.Refuse(ProfileCreationResult.Failed), ProfileCreationPolicy.decide(null, authChanged = false))
    }

    @Test
    fun a_fresh_read_takes_the_first_free_slot() {
        assertEquals(Decision.Create(2), ProfileCreationPolicy.decide(listOf(profile(1), profile(3)), authChanged = false))
        assertEquals(Decision.Create(1), ProfileCreationPolicy.decide(emptyList(), authChanged = false))
    }

    @Test
    fun a_full_account_reports_the_limit() {
        val full = (1..MAX_PROFILES).map(::profile)
        assertEquals(Decision.Refuse(ProfileCreationResult.LimitReached), ProfileCreationPolicy.decide(full, authChanged = false))
    }

    @Test
    fun a_session_that_changed_during_the_read_asks_for_sign_in() {
        assertEquals(
            Decision.Refuse(ProfileCreationResult.SignInRequired),
            ProfileCreationPolicy.decide(listOf(profile(1)), authChanged = true),
        )
    }
}

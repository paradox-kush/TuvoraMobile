package com.nuvio.app.features.profiles.kids

// Own folder so tvosCore can run these (kids marker + management PIN gate) without the rest of the
// profiles tests: see tvosCore/build.gradle.kts commonTest.
import com.nuvio.app.features.profiles.*

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileEditGatePolicyTest {
    private val adultNoPin = NuvioProfile(profileIndex = 1, name = "Parent")
    private val adultPin = NuvioProfile(profileIndex = 1, name = "Parent", pinEnabled = true)
    private val secondAdultPin = NuvioProfile(profileIndex = 3, name = "Other", pinEnabled = true)
    private val kid = NuvioProfile(profileIndex = 2, name = "Kid", isKids = true)
    private val kidPin = kid.copy(pinEnabled = true)

    @Test
    fun `no guardians means no pin is required`() {
        val profiles = listOf(adultNoPin, kid)
        assertEquals(emptyList(), ProfileEditGatePolicy.pinGuardians(profiles), "no adult has a PIN")
        assertFalse(ProfileEditGatePolicy.requiresPin(profiles, sessionProfile = null), "nothing to ask for")
    }

    @Test
    fun `one guardian is found`() {
        assertEquals(listOf(adultPin), ProfileEditGatePolicy.pinGuardians(listOf(adultPin, kid)), "the adult with a PIN")
    }

    @Test
    fun `several guardians are all found`() {
        assertEquals(
            listOf(adultPin, secondAdultPin),
            ProfileEditGatePolicy.pinGuardians(listOf(adultPin, kid, secondAdultPin)),
            "every adult with a PIN",
        )
    }

    @Test
    fun `a kids profile with a pin is not a guardian`() {
        val profiles = listOf(adultNoPin, kidPin)
        assertEquals(emptyList(), ProfileEditGatePolicy.pinGuardians(profiles), "kids PIN never unlocks management")
        assertFalse(ProfileEditGatePolicy.requiresPin(profiles, sessionProfile = null), "no guardian means no gate")
    }

    @Test
    fun `picker asks when a guardian exists`() {
        assertTrue(ProfileEditGatePolicy.requiresPin(listOf(adultPin, kid), sessionProfile = null), "picker has no session")
    }

    @Test
    fun `a guardian inside their own session is not asked again`() {
        assertFalse(ProfileEditGatePolicy.requiresPin(listOf(adultPin, kid), sessionProfile = adultPin), "already unlocked by entering")
    }

    @Test
    fun `a kids session is asked`() {
        assertTrue(ProfileEditGatePolicy.requiresPin(listOf(adultPin, kid), sessionProfile = kid), "kid must not skip the gate")
    }

    @Test
    fun `no pin hint shows for kids without a guardian`() {
        assertTrue(ProfileEditGatePolicy.noPinHint(listOf(adultNoPin, kid)), "kids and no guardian")
        assertFalse(ProfileEditGatePolicy.noPinHint(listOf(adultPin, kid)), "a guardian exists")
        assertFalse(ProfileEditGatePolicy.noPinHint(listOf(adultNoPin)), "no kids profile")
        assertTrue(ProfileEditGatePolicy.noPinHint(listOf(adultNoPin, kidPin)), "a kids PIN does not count")
    }
}

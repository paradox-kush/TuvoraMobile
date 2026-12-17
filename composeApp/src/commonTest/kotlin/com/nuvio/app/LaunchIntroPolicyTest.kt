package com.nuvio.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaunchIntroPolicyTest {
    @Test
    fun `no intro ships until Tuvora has its own animation`() {
        assertFalse(LaunchIntroPolicy.BRAND_ANIMATION_AVAILABLE)
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = true, animationScale = 1f))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = true, animationScale = null))
    }

    @Test
    fun `a branded animation keeps upstream conditions`() {
        assertTrue(LaunchIntroPolicy.shouldPlayIntro(true, 1f, brandAnimationAvailable = true))
        assertTrue(LaunchIntroPolicy.shouldPlayIntro(true, null, brandAnimationAvailable = true))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(true, 0f, brandAnimationAvailable = true))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(false, 1f, brandAnimationAvailable = true))
    }
}

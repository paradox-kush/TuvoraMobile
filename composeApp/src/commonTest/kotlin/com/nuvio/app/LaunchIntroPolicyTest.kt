package com.nuvio.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaunchIntroPolicyTest {
    @Test
    fun `the Tuvora intro plays by default when the app owns its runtime and animations are on`() {
        assertTrue(LaunchIntroPolicy.BRAND_ANIMATION_AVAILABLE)
        assertTrue(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = true, animationScale = 1f))
        assertTrue(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = true, animationScale = null))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = true, animationScale = 0f))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(ownsAppRuntime = false, animationScale = 1f))
        assertFalse(LaunchIntroPolicy.shouldPlayIntro(true, 1f, brandAnimationAvailable = false))
    }

    @Test
    fun `content ready always dismisses whatever frame the intro is on`() {
        // DR-63 regression: the intro used to hold Home back until it finished.
        assertEquals(LaunchPhase.Dismiss, LaunchIntroPolicy.phase(0, contentReady = true, reduceMotion = false))
        assertEquals(LaunchPhase.Dismiss, LaunchIntroPolicy.phase(300, contentReady = true, reduceMotion = false))
        assertEquals(LaunchPhase.Dismiss, LaunchIntroPolicy.phase(5_000, contentReady = true, reduceMotion = false))
        assertEquals(LaunchPhase.Dismiss, LaunchIntroPolicy.phase(300, contentReady = true, reduceMotion = true))
    }

    @Test
    fun `not ready plays the intro then loops`() {
        assertEquals(LaunchPhase.Intro, LaunchIntroPolicy.phase(0, contentReady = false, reduceMotion = false))
        assertEquals(LaunchPhase.Intro, LaunchIntroPolicy.phase(999, contentReady = false, reduceMotion = false))
        assertEquals(LaunchPhase.Loop, LaunchIntroPolicy.phase(1_000, contentReady = false, reduceMotion = false))
        assertEquals(LaunchPhase.Loop, LaunchIntroPolicy.phase(60_000, contentReady = false, reduceMotion = false))
    }

    @Test
    fun `reduce motion shows the static cue while loading`() {
        assertEquals(LaunchPhase.StaticCue, LaunchIntroPolicy.phase(0, contentReady = false, reduceMotion = true))
        assertEquals(LaunchPhase.StaticCue, LaunchIntroPolicy.phase(5_000, contentReady = false, reduceMotion = true))
    }

    @Test
    fun `the file shape constants match the splash timing`() {
        assertEquals(1_000, LaunchIntroPolicy.INTRO_MILLIS)
        assertEquals(1_600, LaunchIntroPolicy.LOOP_MILLIS)
        assertEquals(60f / 156f, LaunchIntroPolicy.INTRO_END_PROGRESS)
    }

    @Test
    fun `progress runs the intro once then wraps the loop at the seam`() {
        val eps = 1e-4f
        assertEquals(0f, LaunchIntroPolicy.progressAt(0))
        assertEquals(LaunchIntroPolicy.INTRO_END_PROGRESS, LaunchIntroPolicy.progressAt(1_000), eps)
        assertEquals(LaunchIntroPolicy.progressAt(1_000), LaunchIntroPolicy.progressAt(2_600), eps)
        assertEquals(LaunchIntroPolicy.progressAt(1_800), LaunchIntroPolicy.progressAt(3_400), eps)
        for (ms in 0L..20_000L step 7L) {
            val p = LaunchIntroPolicy.progressAt(ms)
            assertTrue(p in 0f..1f, "progress at $ms ms out of range: $p")
        }
    }
}

package com.nuvio.app

/** What the launch screen shows at a given moment of a cold launch (DR-63). */
internal enum class LaunchPhase { Dismiss, Intro, Loop, StaticCue }

/**
 * The Tuvora launch splash (DR-63, `research/design-system/splash/README.md`): the play tile settles
 * into the wordmark (intro, once), then the accent runs through the name (loop) until content is
 * ready. Content always wins: the splash never holds Home, the profile picker or sign-in back.
 *
 * The constants describe `files/splash*.json`; `LaunchSplashResourceTest` keeps them equal to the
 * files. Pure so it tests without Compose, and so Apple TV's SwiftUI splash can use the same rules.
 */
internal object LaunchIntroPolicy {
    const val BRAND_ANIMATION_AVAILABLE: Boolean = true

    const val FRAME_RATE = 60
    const val INTRO_FRAMES = 60
    const val LOOP_FRAMES = 96
    const val TOTAL_FRAMES = INTRO_FRAMES + LOOP_FRAMES
    const val INTRO_MILLIS = INTRO_FRAMES * 1000 / FRAME_RATE
    const val LOOP_MILLIS = LOOP_FRAMES * 1000 / FRAME_RATE
    const val INTRO_END_PROGRESS: Float = INTRO_FRAMES.toFloat() / TOTAL_FRAMES

    fun shouldPlayIntro(
        ownsAppRuntime: Boolean,
        animationScale: Float?,
        brandAnimationAvailable: Boolean = BRAND_ANIMATION_AVAILABLE,
    ): Boolean = brandAnimationAvailable && ownsAppRuntime && animationScale != 0f

    /** Content always wins: the splash never outlasts the load, whatever frame it is on. */
    fun phase(introElapsedMillis: Long, contentReady: Boolean, reduceMotion: Boolean): LaunchPhase = when {
        contentReady -> LaunchPhase.Dismiss
        reduceMotion -> LaunchPhase.StaticCue
        introElapsedMillis < INTRO_MILLIS -> LaunchPhase.Intro
        else -> LaunchPhase.Loop
    }

    /** Lottie progress (0..1 over the whole file) at [elapsedMillis] after the first frame. */
    fun progressAt(elapsedMillis: Long): Float {
        val frame = elapsedMillis.coerceAtLeast(0L) * FRAME_RATE / 1000f
        val shown = if (frame < INTRO_FRAMES) frame else INTRO_FRAMES + (frame - INTRO_FRAMES) % LOOP_FRAMES
        return shown / TOTAL_FRAMES
    }
}

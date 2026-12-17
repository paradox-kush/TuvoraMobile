package com.nuvio.app

/**
 * Whether the launch screen plays upstream's animated intro (sync 21, upstream a44d11fc6).
 *
 * Upstream's intro is a Lottie of the Nuvio mark (`files/splash*.json`). Tuvora has no branded
 * animation yet, so the intro stays off and the launch screen shows the Tuvora wordmark, exactly as
 * before the sync. Ship a Tuvora animation and flip [BRAND_ANIMATION_AVAILABLE] to adopt it; upstream's
 * own conditions (the app owns its runtime, system animations are not off) still apply then.
 */
internal object LaunchIntroPolicy {
    const val BRAND_ANIMATION_AVAILABLE: Boolean = false

    fun shouldPlayIntro(
        ownsAppRuntime: Boolean,
        animationScale: Float?,
        brandAnimationAvailable: Boolean = BRAND_ANIMATION_AVAILABLE,
    ): Boolean = brandAnimationAvailable && ownsAppRuntime && animationScale != 0f
}

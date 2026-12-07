package com.nuvio.app.features.trailer

/**
 * When the trailer player takes the main player's side swipes: brightness on the left, volume on
 * the right. Only fullscreen — inline, the trailer sits in a bottom sheet that is dragged down to
 * close, so a vertical swipe there belongs to the sheet. The player's "touch gestures" setting
 * turns them off here too, and nothing reacts while the trailer is loading or has failed.
 */
internal object TrailerGesturePolicy {
    fun sideGesturesEnabled(fullscreen: Boolean, touchGesturesSetting: Boolean, canControlPlayback: Boolean): Boolean =
        fullscreen && touchGesturesSetting && canControlPlayback
}

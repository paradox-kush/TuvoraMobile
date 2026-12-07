package com.nuvio.app.features.trailer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.player.GestureFeedbackState
import com.nuvio.app.features.player.PlayerAudioLevel
import com.nuvio.app.features.player.PlayerGestureController
import com.nuvio.app.features.player.PlayerGestureOverlay
import com.nuvio.app.features.player.PlayerSideGestureSystemEdgeExclusion
import com.nuvio.app.features.player.brightnessGestureFeedback
import com.nuvio.app.features.player.playerHorizontalSafePadding
import com.nuvio.app.features.player.playerSurfaceDragGestures
import com.nuvio.app.features.player.rememberPlatformPlayerGestureController
import com.nuvio.app.features.player.volumeGestureFeedback
import kotlinx.coroutines.delay

/** The volume/brightness level shown while a trailer side swipe is in progress, then briefly after. */
@Stable
internal class TrailerSideGestureFeedback {
    var current by mutableStateOf<GestureFeedbackState?>(null)
        private set
    var rendered by mutableStateOf<GestureFeedbackState?>(null)
        private set
    var shownCount by mutableIntStateOf(0)
        private set

    fun show(feedback: GestureFeedbackState) {
        current = feedback
        rendered = feedback
        shownCount += 1
    }

    fun hide() {
        current = null
    }
}

/**
 * The main player's side swipes on the trailer surface: brightness on the left, volume on the right
 * ([TrailerGesturePolicy] says when). The same drag handling and platform controller as the main
 * player; no swipe-to-seek. Brightness here is restored when the trailer closes and is not saved
 * as the player's brightness.
 */
@Composable
internal fun Modifier.trailerSideGestures(enabled: Boolean, feedback: TrailerSideGestureFeedback): Modifier {
    val platformController = rememberPlatformPlayerGestureController()
    val controller = remember(platformController) { platformController?.let(::TrailerGestureController) }
    var layoutSize by remember { mutableStateOf(IntSize.Zero) }
    val edgeExclusionPx = with(LocalDensity.current) { PlayerSideGestureSystemEdgeExclusion.toPx() }
    val off = rememberUpdatedState(false)
    val on = rememberUpdatedState(true)
    val noAction = rememberUpdatedState {}
    val noSeekPreview = rememberUpdatedState { _: Long, _: Long -> }
    val noSeekCommit = rememberUpdatedState { _: Long -> }
    val zero = rememberUpdatedState(0L)
    val showBrightness = rememberUpdatedState { level: Float -> feedback.show(brightnessGestureFeedback(level)) }
    val showVolume = rememberUpdatedState { level: PlayerAudioLevel -> feedback.show(volumeGestureFeedback(level)) }
    if (!enabled || controller == null) return this
    return onSizeChanged { layoutSize = it }
        .playerSurfaceDragGestures(
            gestureController = controller,
            layoutSize = layoutSize,
            playbackGesturesEnabled = true,
            sideGestureSystemEdgeExclusionPx = edgeExclusionPx,
            horizontalSeekEnabled = false,
            playerControlsLockedState = off,
            touchGesturesEnabledState = on,
            isHoldToSpeedGestureActiveState = off,
            currentPositionMsState = zero,
            currentDurationMsState = zero,
            deactivateHoldToSpeedState = noAction,
            showHorizontalSeekPreviewState = noSeekPreview,
            showBrightnessFeedbackState = showBrightness,
            showVolumeFeedbackState = showVolume,
            clearLiveGestureFeedbackState = noAction,
            revealLockedOverlayState = noAction,
            commitHorizontalSeekState = noSeekCommit,
        )
}

/** The level bar for [feedback], drawn like the main player's; it fades a moment after the last change. */
@Composable
internal fun TrailerSideGestureLevel(feedback: TrailerSideGestureFeedback, useLegacyLayout: Boolean) {
    LaunchedEffect(feedback.shownCount) {
        if (feedback.shownCount == 0) return@LaunchedEffect
        delay(FEEDBACK_VISIBLE_MS)
        feedback.hide()
    }
    PlayerGestureOverlay(
        currentFeedback = feedback.current,
        renderedFeedback = feedback.rendered,
        useLegacyLayout = useLegacyLayout,
        horizontalSafePadding = playerHorizontalSafePadding(),
        horizontalPadding = 16.dp,
    )
}

/** Same clamp as the main player's controller, without saving the trailer's brightness as the player's. */
private class TrailerGestureController(
    private val platform: PlayerGestureController,
) : PlayerGestureController by platform {
    override fun setBrightness(level: Float): Float? =
        if (level.isFinite()) platform.setBrightness(level.coerceIn(0f, 1f)) else null
}

// Matches the main player's gesture feedback (PlayerScreenRuntime.showGestureFeedback).
private const val FEEDBACK_VISIBLE_MS = 900L

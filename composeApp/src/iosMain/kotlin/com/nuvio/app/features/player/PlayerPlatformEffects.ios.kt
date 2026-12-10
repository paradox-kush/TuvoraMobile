package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.outputVolume
import platform.Foundation.NSNotificationCenter
import platform.MediaPlayer.MPVolumeView
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIControlEventValueChanged
import platform.UIKit.UIScreen
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIWindowScene
import platform.UIKit.UISlider

private const val playerPictureInPictureDidStartNotification = "NuvioPlayerPictureInPictureDidStart"
private const val playerPictureInPictureDidStopNotification = "NuvioPlayerPictureInPictureDidStop"

private const val lockPlayerToLandscapeNotification = "NuvioPlayerLockLandscape"
private const val unlockPlayerOrientationNotification = "NuvioPlayerUnlockOrientation"
private var playerLandscapeLockCount = 0

@Composable
actual fun LockPlayerToLandscape() {
    DisposableEffect(Unit) {
        playerLandscapeLockCount += 1
        if (playerLandscapeLockCount == 1) {
            NSNotificationCenter.defaultCenter.postNotificationName(
                lockPlayerToLandscapeNotification,
                null,
            )
        }

        onDispose {
            playerLandscapeLockCount -= 1
            if (playerLandscapeLockCount == 0) {
                NSNotificationCenter.defaultCenter.postNotificationName(
                    unlockPlayerOrientationNotification,
                    null,
                )
            }
        }
    }
}

@Composable
actual fun FullscreenPlayerDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            usePlatformInsets = false,
            useSoftwareKeyboardInset = false,
        ),
        content = content,
    )
}

@Composable
actual fun HidePlayerSystemBars() = Unit

@Composable
actual fun EnterImmersivePlayerMode(keepScreenAwake: Boolean) {
    SideEffect {
        UIApplication.sharedApplication.setIdleTimerDisabled(keepScreenAwake)
    }

    DisposableEffect(Unit) {
        onDispose {
            UIApplication.sharedApplication.setIdleTimerDisabled(false)
        }
    }
}

@Composable
actual fun ManagePlayerPictureInPicture(
    enabled: Boolean,
    isPlaying: Boolean,
    videoSize: IntSize,
) {
    // iOS PiP runs entirely in the Swift bridge: AVPictureInPictureController is bound to an
    // AVSampleBufferDisplayLayer that receives frames blitted out of mpv's Metal drawable, so all
    // this side has to do is tell the bridge whether the user wants it. The OS drives the rest via
    // canStartPictureInPictureAutomaticallyFromInline when the app is backgrounded.
    //
    // Deliberately keyed on `enabled` only: isPlaying/videoSize are Android's concern (they feed
    // PictureInPictureParams there) and re-sending them here would thrash the capture install.
    DisposableEffect(enabled) {
        IosPictureInPictureBridgeHolder.setEnabled(enabled)
        onDispose {
            if (enabled) IosPictureInPictureBridgeHolder.setEnabled(false)
        }
    }
}

// PiP exists on iOS 14+ for iPhone and iPadOS; the device-level answer comes from
// AVPictureInPictureController.isPictureInPictureSupported() inside the bridge, which needs a live
// player. Report true here so the settings row is offered, and let the bridge no-op if the device
// or the moment says otherwise — the same shape as Android, where the row shows and the OS may
// still refuse.
actual fun platformSupportsPictureInPicture(): Boolean = true

// iOS has no equivalent of Android's per-app PiP app-op: the capability is not user-revocable.
actual fun isPictureInPictureBlockedBySystem(): Boolean = false

actual fun openPictureInPictureSystemSettings() = Unit

@Composable
actual fun rememberIsInPictureInPicture(): Boolean {
    var inPip by remember { mutableStateOf(false) }
    // AVKit gives the app delegate callbacks, not an observable the Kotlin side can subscribe to,
    // so this polls. 250ms matches the existing player snapshot cadence and is only used to hide
    // chrome, which never needs to be frame-accurate.
    LaunchedEffect(Unit) {
        while (true) {
            inPip = IosPictureInPictureBridgeHolder.isActive()
            delay(250)
        }
    }
    return inPip
}

// The iOS player has no audio delay control yet.
@Composable
internal actual fun rememberAudioOutputKey(enabled: Boolean): String? = null

@Composable
internal actual fun rememberPlatformPlayerGestureController(): PlayerGestureController? {
    val controller = remember { IOSPlayerGestureController() }

    DisposableEffect(controller) {
        // La luminosità è globale: va restituita appena l'app perde il foreground
        // (Apple QA1751), altrimenti resta alzata su Home e PiP, dove il player non
        // viene distrutto e nessuno la ripristinerebbe.
        val resignObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationWillResignActiveNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.restoreBrightness()
        }
        val activeObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationDidBecomeActiveNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.reapplyBrightness()
        }
        // Su iPad il PiP può partire con l'app ancora attiva: nessun resign, quindi il
        // delegate del PiP è l'unico punto in cui restituire la luminosità.
        val pipStartObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = playerPictureInPictureDidStartNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            controller.restoreBrightness()
        }
        val pipStopObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = playerPictureInPictureDidStopNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            // Sulla Home il PiP si chiude con l'app in background: riaccendere lo schermo
            // lì sarebbe di nuovo il problema iniziale.
            if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) {
                controller.reapplyBrightness()
            }
        }

        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(resignObserver)
            NSNotificationCenter.defaultCenter.removeObserver(activeObserver)
            NSNotificationCenter.defaultCenter.removeObserver(pipStartObserver)
            NSNotificationCenter.defaultCenter.removeObserver(pipStopObserver)
            controller.restoreBrightness()
        }
    }

    return controller
}

private class IOSPlayerGestureController : PlayerGestureController {
    private val volumeView = MPVolumeView().apply {
        hidden = true
        alpha = 0.01
    }
    private var originalBrightness: Pair<UIScreen, Double>? = null
    private var lastBrightness: Double? = null

    override fun currentBrightness(): Float =
        playerScreen().brightness.toFloat().coerceIn(0f, 1f)

    override fun setBrightness(level: Float): Float {
        val target = level.coerceIn(0f, 1f)
        val screen = playerScreen()
        if (originalBrightness == null) {
            originalBrightness = screen to screen.brightness
        }
        lastBrightness = target.toDouble()
        screen.brightness = target.toDouble()
        return target
    }

    override fun currentVolume(): PlayerAudioLevel {
        val current = AVAudioSession.sharedInstance().outputVolume.coerceIn(0f, 1f)
        return PlayerAudioLevel(
            fraction = current,
            isMuted = current <= 0.001f,
        )
    }

    override fun setVolume(level: Float): PlayerAudioLevel {
        val target = level.coerceIn(0f, 1f)
        val slider = volumeView.subviews.filterIsInstance<UISlider>().firstOrNull()
            ?: return currentVolume()
        slider.value = target
        slider.sendActionsForControlEvents(UIControlEventValueChanged)
        return PlayerAudioLevel(
            fraction = target,
            isMuted = target <= 0.001f,
        )
    }

    fun restoreBrightness() {
        val (screen, original) = originalBrightness ?: return
        originalBrightness = null
        screen.brightness = original
    }

    fun reapplyBrightness() {
        val value = lastBrightness ?: return
        val screen = playerScreen()
        if (originalBrightness == null) {
            originalBrightness = screen to screen.brightness
        }
        screen.brightness = value
    }
}

private fun playerScreen(): UIScreen {
    val scenes = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive && it.keyWindow != null }
        ?: scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
    return scene?.screen ?: UIScreen.mainScreen
}

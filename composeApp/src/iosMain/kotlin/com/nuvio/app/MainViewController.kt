package com.nuvio.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.LocalVerticalBarWidth
import com.nuvio.app.core.ui.NativeProfileSwitcherController
import com.nuvio.app.core.contracts.MemoryPortAccess
import com.nuvio.app.core.contracts.MemoryTierPolicy
import com.nuvio.app.features.common.lifecycle.FeatureRegistry
import com.nuvio.app.features.autosync.AutoSyncPreferencesIos
import com.nuvio.app.navigation.AppRoute
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook
import platform.Foundation.NSProcessInfo
import com.nuvio.app.navigation.LibraryToolbarItem
import com.nuvio.app.navigation.LocalLibraryToolbarItem
import platform.UIKit.UIColor
import platform.UIKit.UIViewController

private val nuvioBackgroundColor = UIColor(red = 0.051, green = 0.051, blue = 0.051, alpha = 1.0)

@Suppress("unused")
fun MainViewController(): UIViewController = nuvioComposeViewController {
    App()
}

@Suppress("unused")
fun MainViewController(
    initialTabName: String,
    useNativeTabBar: Boolean,
    useTabletFloatingTabBar: Boolean,
    onNavigate: (AppRoute, Boolean) -> Unit,
    onGoBack: () -> Unit,
    onReplace: (AppRoute) -> Unit,
    onActivate: (String) -> Unit,
    onAppReady: (Boolean) -> Unit,
    onTabTitles: (String, String, String, String, String, String, String, String) -> Unit,
    nativeProfileSwitcherController: NativeProfileSwitcherController,
    verticalBar: VerticalBar,
): UIViewController {
    val initialTab = AppScreenTab.fromName(initialTabName)
    return nuvioComposeViewController(verticalBar) {
        App(
            initialTab = initialTab,
            useNativeNavigation = true,
            useNativeTabBar = useNativeTabBar,
            useTabletFloatingTabBar = useTabletFloatingTabBar,
            ownsAppRuntime = initialTab == AppScreenTab.Home,
            bypassAppGate = initialTab != AppScreenTab.Home,
            onNavigate = onNavigate,
            onGoBack = onGoBack,
            onReplace = onReplace,
            onActivate = { tab -> onActivate(tab.name) },
            onAppReady = onAppReady,
            onTabTitles = onTabTitles,
            nativeProfileSwitcherController = nativeProfileSwitcherController,
        )
    }
}

@Suppress("unused")
fun ScreenViewController(
    route: AppRoute,
    onNavigate: (AppRoute, Boolean) -> Unit,
    onGoBack: () -> Unit,
    onReplace: (AppRoute) -> Unit,
    onActivate: (String) -> Unit,
    verticalBar: VerticalBar,
    hinge: Hinge,
    libraryToolbarItem: LibraryToolbarItem,
): UIViewController = nuvioComposeViewController(verticalBar, hinge) {
    CompositionLocalProvider(LocalLibraryToolbarItem provides libraryToolbarItem) {
        App(
            initialRoute = route,
            useNativeNavigation = true,
            ownsAppRuntime = false,
            bypassAppGate = true,
            onNavigate = onNavigate,
            onGoBack = onGoBack,
            onReplace = onReplace,
            onActivate = { tab -> onActivate(tab.name) },
        )
    }
}

private fun nuvioComposeViewController(
    verticalBar: VerticalBar = VerticalBar(),
    hinge: Hinge = Hinge(),
    content: @androidx.compose.runtime.Composable () -> Unit,
): UIViewController {
    ensureIosRuntimeBootstrapped()
    AutoSyncPreferencesIos.initialize()
    return ComposeUIViewController(
        configure = { onFocusBehavior = OnFocusBehavior.DoNothing },
        content = {
            CompositionLocalProvider(
                LocalVerticalBarPadding provides verticalBar.padding,
                LocalVerticalBarWidth provides verticalBar.width,
                LocalFold provides hinge.fold,
                content = content,
            )
        },
    ).apply {
        view.backgroundColor = nuvioBackgroundColor
    }
}

/**
 * iOS process bootstrap — the Kotlin analog of NuvioApplication.onCreate. Swift's iOSApp.init
 * wires only analytics and the memory-pressure source, so registerFeatureContributions() was
 * never called on iOS and every feature port sat unregistered (IptvCatalog.current would throw).
 * Runs at the single ComposeUIViewController chokepoint, before any composition reads a port.
 */
private fun ensureIosRuntimeBootstrapped() {
    if (!FeatureRegistry.isInitialized) {
        // Idempotent: Swift already called it in init(); this covers a host that did not (the crash hook installs first).
        com.nuvio.app.core.telemetry.internal.IosTelemetry.start()
        installUnhandledExceptionReporter()
        registerIosFeatureContributions()
    }
    // Static half of the iOS memory probe (ProcessInfo.physicalMemory); the dynamic pressure
    // half is DispatchSource in iOSApp.swift feeding AppMemory.onPressure/onRelax.
    MemoryPortAccess.current().setBaseTier(
        MemoryTierPolicy.iosTier(NSProcessInfo.processInfo.physicalMemory.toLong()),
    )
    // iOS has no headless worker entry (no WorkManager), so every process start is a UI launch: take
    // the decision AND open the UI-launch attempt together (markUiLaunchStarted decides first).
    // markInteractiveReached() fires from the first screen breadcrumb. Idempotent per process.
    com.nuvio.app.core.journal.StartupJournal.markUiLaunchStarted()
}

/**
 * Route escaped Kotlin exceptions on iOS to the Telemetry v2 crash record instead of a silent abort(). The record
 * itself is written by the hook `IosTelemetry.start()` installs (first, before this one); this hook only decides
 * whether the exception is the benign scene race (swallowed) or a real crash (handed on to that hook). Without this hook,
 * an unhandled Kotlin exception on the main thread goes straight to the Kotlin/Native terminate
 * handler → abort(), and never reaches PostHog (its Swift-level autocapture doesn't see K/N throws).
 *
 * The known-benign Compose-Multiplatform iOS overlay race (JetBrains/compose-multiplatform#4916 —
 * "ComposeScene is closed": a Popup/menu/sheet scene is disposed while a trailing setContent /
 * pointer event is still routed to it) is SWALLOWED — the scene is being torn down anyway, so
 * continuing is safe and avoids a crash the app can't otherwise prevent on CMP 1.11.1. Every other
 * exception is reported and then re-raised through the previous hook, preserving crash semantics.
 */
@OptIn(ExperimentalNativeApi::class)
private fun installUnhandledExceptionReporter() {
    var previous: ((Throwable) -> Unit)? = null
    previous = setUnhandledExceptionHook { throwable ->
        val benignSceneRace = throwable is IllegalStateException &&
            throwable.message?.contains("ComposeScene is closed") == true
        if (!benignSceneRace) {
            previous?.invoke(throwable)
        }
    }
}

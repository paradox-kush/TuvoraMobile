package com.nuvio.app

import nuvio.composeapp.generated.resources.sidebar_sports
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.LocalNuvioBottomNavigationOverlayPadding
import com.nuvio.app.core.ui.LocalNuvioCornerProfileOverlayPadding
import com.nuvio.app.core.ui.LocalNuvioNavBarScrollState
import com.nuvio.app.core.ui.LocalNuvioTopNavigationOverlayPadding
import com.nuvio.app.core.ui.NuvioNavBarScrollState
import com.nuvio.app.core.ui.NuvioClassicNavigationBar
import com.nuvio.app.core.ui.NavItem as BarItem
import com.nuvio.app.core.ui.NavSurface
import com.nuvio.app.core.contracts.AskEntry
import com.nuvio.app.core.ui.PhoneNavPolicy
import com.nuvio.app.core.ui.FloatingNavigationBar
import com.nuvio.app.core.ui.FloatingNavigationItem
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.rememberNuvioNavBarScrollState
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileSwitcherTab
import com.nuvio.app.features.settings.NavBarStyle
import com.nuvio.app.features.settings.ThemeSettingsRepository
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_nav_home
import nuvio.composeapp.generated.resources.compose_nav_library
import nuvio.composeapp.generated.resources.compose_nav_profile
import nuvio.composeapp.generated.resources.compose_nav_search
import nuvio.composeapp.generated.resources.sidebar_library
import nuvio.composeapp.generated.resources.sidebar_search
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MainTabsDestination(
    selectedTab: AppScreenTab,
    initialHomeReady: Boolean,
    rootRouteActive: Boolean,
    useTabletFloatingTabBar: Boolean,
    useNativeNavigation: Boolean,
    useNativeTabBar: Boolean,
    liquidGlassNativeTabBarSupported: Boolean,
    liquidGlassNativeTabBarEnabled: Boolean,
    requests: AppTabRequests,
    state: AppTabState,
    actions: (isTabletLayout: Boolean) -> AppTabActions,
    onBack: () -> Unit,
    onTabSelected: (AppScreenTab) -> Unit,
    onProfileSelected: (NuvioProfile) -> Unit,
    onAddProfileRequested: () -> Unit,
) {
    PlatformBackHandler(enabled = rootRouteActive, onBack = onBack)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isTabletLayout = useTabletFloatingTabBar || maxWidth >= 768.dp
        val tabActions = remember(actions, isTabletLayout) { actions(isTabletLayout) }
        val useNativeBottomTabs = if (useNativeNavigation) {
            useNativeTabBar
        } else {
            liquidGlassNativeTabBarSupported && liquidGlassNativeTabBarEnabled && initialHomeReady
        }
        val tabsRouteActive = rootRouteActive
        val navBarScrollState = rememberNuvioNavBarScrollState()
        val navBarHazeState = rememberHazeState()
        val navBarStyleSetting by remember { ThemeSettingsRepository.navBarStyle }.collectAsStateWithLifecycle()
        val navBarGlowEnabled by ThemeSettingsRepository.navBarGlowEnabled.collectAsStateWithLifecycle()
        // Measured height of the tablet top pill, exposed to tab content so it can clear it.
        var tabletTopNavHeightPx by remember { mutableIntStateOf(0) }
        val tabletTopNavHeight = with(LocalDensity.current) { tabletTopNavHeightPx.toDp() }
        // Fork: Ask (the assistant) is an action, not a tab: it opens its sheet over the current tab. Shown only where
        // a surface is registered and it is in navigation (not on a kids profile, a self-hosted backend, or with the
        // device's Assistant switch off). DR-56: PhoneNavPolicy decides the bar; Ask is an item of the tablet pill only,
        // on a phone it is the row in Search.
        val askSurface = remember { com.nuvio.app.core.contracts.AskSurfaceAccess.current() }
        val askInNavigationFlow = remember(askSurface) { askSurface?.inNavigation ?: kotlinx.coroutines.flow.MutableStateFlow(false) }
        val askInNavigation by askInNavigationFlow.collectAsStateWithLifecycle()
        val askAvailable = askInNavigation && askSurface != null
        val navBar = PhoneNavPolicy.bar(askAvailable, if (isTabletLayout) NavSurface.TabletPill else NavSurface.PhoneComposeBar)
        // Fork (DR-56 E1): the one-time tip over the Compose phone bar, pointing at Search. Ask decides when it is live;
        // this only says where the person is: Home's root, nothing scrolled (the adaptive bar collapses on scroll).
        // The iPhone system bar's tip is published by MainAppContent (Swift draws it).
        val composePhoneBar = !isTabletLayout && !useNativeBottomTabs
        androidx.compose.runtime.LaunchedEffect(askSurface, composePhoneBar, selectedTab, rootRouteActive) {
            val host = askSurface ?: return@LaunchedEffect
            if (!composePhoneBar) return@LaunchedEffect
            androidx.compose.runtime.snapshotFlow {
                selectedTab == AppScreenTab.Home && rootRouteActive &&
                    (navBarStyleSetting != NavBarStyle.ADAPTIVE || navBarScrollState.labelVisibility >= 1f)
            }.collect { onHomeRoot -> host.barTipContext(NavSurface.PhoneComposeBar, onHomeRoot) }
        }
        val floatingNavigationItems = listOfNotNull(
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Home,
                onClick = { onTabSelected(AppScreenTab.Home) },
                icon = Icons.Filled.Home,
                label = stringResource(Res.string.compose_nav_home),
            ),
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Search,
                onClick = { onTabSelected(AppScreenTab.Search) },
                drawable = Res.drawable.sidebar_search,
                label = stringResource(Res.string.compose_nav_search),
            ),
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Library,
                onClick = { onTabSelected(AppScreenTab.Library) },
                drawable = Res.drawable.sidebar_library,
                label = stringResource(Res.string.compose_nav_library),
            ),
            // Fork (DR-56): Ask after Library, on the tablet pill only (PhoneNavPolicy).
            if (BarItem.Ask in navBar && askSurface != null) {
                FloatingNavigationItem(
                    selected = false,
                    onClick = { askSurface.open(entry = AskEntry.Nav) },
                    icon = Icons.Filled.AutoAwesome,
                    label = "Ask",
                )
            } else {
                null
            },
            // Fork: IPTV + Sports root tabs.
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Iptv,
                onClick = { onTabSelected(AppScreenTab.Iptv) },
                icon = Icons.Filled.LiveTv,
                label = "IPTV",
            ),
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Sports,
                onClick = { onTabSelected(AppScreenTab.Sports) },
                drawable = Res.drawable.sidebar_sports,
                label = "Sports",
            ),
            FloatingNavigationItem(
                selected = selectedTab == AppScreenTab.Settings,
                onClick = { onTabSelected(AppScreenTab.Settings) },
                label = stringResource(Res.string.compose_nav_profile),
                content = { onClick ->
                    ProfileSwitcherTab(
                        selected = selectedTab == AppScreenTab.Settings,
                        onClick = onClick,
                        onProfileSelected = onProfileSelected,
                        onAddProfileRequested = onAddProfileRequested,
                        hazeState = navBarHazeState,
                        popupBelowAnchor = isTabletLayout,
                    )
                },
            ),
        )

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (initialHomeReady) 1f else 0f),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (!isTabletLayout && !useNativeBottomTabs && navBarStyleSetting == NavBarStyle.CLASSIC) {
                    NuvioClassicNavigationBar {
                        NavItem(
                            selected = selectedTab == AppScreenTab.Home,
                            onClick = { onTabSelected(AppScreenTab.Home) },
                            icon = Icons.Filled.Home,
                            contentDescription = stringResource(Res.string.compose_nav_home),
                        )
                        NavItem(
                            selected = selectedTab == AppScreenTab.Search,
                            onClick = { onTabSelected(AppScreenTab.Search) },
                            icon = Res.drawable.sidebar_search,
                            contentDescription = stringResource(Res.string.compose_nav_search),
                        )
                        NavItem(
                            selected = selectedTab == AppScreenTab.Library,
                            onClick = { onTabSelected(AppScreenTab.Library) },
                            icon = Res.drawable.sidebar_library,
                            contentDescription = stringResource(Res.string.compose_nav_library),
                        )
                        // Fork (DR-56): never true for the phone's classic bar (PhoneNavPolicy); kept so one rule draws every bar.
                        if (BarItem.Ask in navBar && askSurface != null) {
                            NavItem(
                                selected = false,
                                onClick = { askSurface.open(entry = AskEntry.Nav) },
                                icon = Icons.Filled.AutoAwesome,
                                contentDescription = "Ask",
                            )
                        }
                        NavItem(
                            selected = selectedTab == AppScreenTab.Iptv,
                            onClick = { onTabSelected(AppScreenTab.Iptv) },
                            icon = Icons.Filled.LiveTv,
                            contentDescription = "IPTV",
                        )
                        NavItem(
                            selected = selectedTab == AppScreenTab.Sports,
                            onClick = { onTabSelected(AppScreenTab.Sports) },
                            icon = Res.drawable.sidebar_sports,
                            contentDescription = "Sports",
                        )
                        NavItem(
                            selected = selectedTab == AppScreenTab.Settings,
                            onClick = { onTabSelected(AppScreenTab.Settings) },
                        ) {
                            ProfileSwitcherTab(
                                selected = selectedTab == AppScreenTab.Settings,
                                onClick = { onTabSelected(AppScreenTab.Settings) },
                                onProfileSelected = onProfileSelected,
                                onAddProfileRequested = onAddProfileRequested,
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalNuvioBottomNavigationOverlayPadding provides if (useNativeBottomTabs) 49.dp else if (!isTabletLayout && navBarStyleSetting != NavBarStyle.CLASSIC) 72.dp else 0.dp,
                    // Native iPhone chrome places a 30pt avatar 4pt below the safe top.
                    LocalNuvioCornerProfileOverlayPadding provides
                        if (useNativeNavigation && useNativeBottomTabs && !isTabletLayout) 34.dp else 0.dp,
                    LocalNuvioNavBarScrollState provides navBarScrollState,
                    LocalNuvioTopNavigationOverlayPadding provides
                        if (isTabletLayout && !useNativeBottomTabs) tabletTopNavHeight else 0.dp,
                ) {
                    AppTabHost(
                        selectedTab = selectedTab,
                        requests = requests,
                        state = state,
                        actions = tabActions,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (isTabletLayout || navBarStyleSetting != NavBarStyle.CLASSIC) Modifier.hazeSource(state = navBarHazeState) else Modifier)
                            .then(if (navBarStyleSetting == NavBarStyle.ADAPTIVE) Modifier.nestedScroll(navBarScrollState.nestedScrollConnection) else Modifier)
                            .padding(innerPadding),
                    )
                }

                if (isTabletLayout && !useNativeBottomTabs) {
                    val tabletNavBarScrollState = remember { NuvioNavBarScrollState().apply { collapse() } }
                    FloatingNavigationBar(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .widthIn(max = 600.dp)
                            .onSizeChanged { tabletTopNavHeightPx = it.height },
                        scrollState = tabletNavBarScrollState,
                        hazeState = navBarHazeState,
                        contentPadding = PaddingValues(
                            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 10.dp,
                            bottom = 8.dp,
                        ),
                        compactSize = true,
                        items = floatingNavigationItems,
                        glowEnabled = navBarGlowEnabled,
                    )
                }

                if (!isTabletLayout && !useNativeBottomTabs && navBarStyleSetting != NavBarStyle.CLASSIC) {
                    when (navBarStyleSetting) {
                        NavBarStyle.EXPANDED -> navBarScrollState.expand()
                        NavBarStyle.COMPACT -> navBarScrollState.collapse()
                        else -> {}
                    }
                    FloatingNavigationBar(
                        modifier = Modifier.align(Alignment.BottomCenter),
                        scrollState = navBarScrollState,
                        hazeState = navBarHazeState,
                        items = floatingNavigationItems,
                        glowEnabled = navBarGlowEnabled,
                    )
                }

                // Fork (DR-56 E1): draws nothing unless the tip is live. A tap on it opens the Search tab.
                if (composePhoneBar && askSurface != null) {
                    askSurface.BarTip(
                        onOpenSearch = { onTabSelected(AppScreenTab.Search) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 84.dp),
                    )
                }
            }
        }
    }
}

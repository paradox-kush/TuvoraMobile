package com.nuvio.app

import com.nuvio.app.features.auth.AccountSessionPrompts
import com.nuvio.app.features.profiles.ProfileSwitchController
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.LocalVerticalBarPadding
import com.nuvio.app.core.ui.NativeProfileSwitcherController
import com.nuvio.app.core.ui.NativeTabBridge
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.auth.GuestSignInPolicy
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.auth.AuthScreen
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.profiles.AvatarRepository
import com.nuvio.app.features.profiles.RememberedStartup
import com.nuvio.app.features.profiles.rememberedStartup
import com.nuvio.app.features.profiles.startupUnlockProfileIndex as startupUnlockIndexFor
import com.nuvio.app.features.profiles.NuvioProfile
import com.nuvio.app.features.profiles.ProfileEditGate
import com.nuvio.app.features.profiles.ProfileEditGatePolicy
import com.nuvio.app.features.profiles.ProfileEditGateState
import com.nuvio.app.features.profiles.ProfileEditScreen
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileSelectionScreen
import com.nuvio.app.features.profiles.profileAvatarImageUrl
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.settings.rememberPreloadedWordmark
import com.nuvio.app.navigation.AppRoute

private enum class AppGateScreen {
    Loading,
    Auth,
    ProfileSelection,
    ProfileSwitching,
    ProfileEdit,
    Main,
}

@Composable
internal fun AppGate(
    initialTab: AppScreenTab,
    initialRoute: AppRoute,
    useNativeNavigation: Boolean,
    useNativeTabBar: Boolean,
    useTabletFloatingTabBar: Boolean,
    ownsAppRuntime: Boolean,
    bypassAppGate: Boolean,
    renderMainContent: Boolean,
    onNavigate: ((AppRoute, launchSingleTop: Boolean) -> Unit)?,
    onGoBack: (() -> Unit)?,
    onReplace: ((AppRoute) -> Unit)?,
    onActivate: ((AppScreenTab) -> Unit)?,
    onAppReady: ((Boolean) -> Unit)?,
    onMainContentMountChanged: ((Boolean) -> Unit)?,
    onMainContentVisibleChanged: ((Boolean) -> Unit)?,
    onTabTitles: ((home: String, search: String, library: String, iptv: String, sports: String, profile: String, switchProfile: String, addProfile: String) -> Unit)?,
    nativeProfileSwitcherController: NativeProfileSwitcherController?,
    appGateController: AppGateController?,
) {
    rememberPreloadedWordmark(launchWordmarkIcon)
    if (bypassAppGate) {
        MainAppContent(
            initialTab = initialTab,
            initialRoute = initialRoute,
            useNativeNavigation = useNativeNavigation,
            useNativeTabBar = useNativeTabBar,
            useTabletFloatingTabBar = useTabletFloatingTabBar,
            ownsAppRuntime = ownsAppRuntime,
            onNavigate = onNavigate,
            onGoBack = onGoBack,
            onReplace = onReplace,
            onActivate = onActivate,
            onTabTitles = onTabTitles,
            appGateController = appGateController,
            onRootContentReady = appGateController?.let { controller ->
                controller::reportMainContentReady
            },
            // Fork (d6a4b9c3d): a bypassing host (iOS Settings cover, detail screens) cannot show the
            // picker itself: route to the gate-owning host, or hide the row rather than leave a dead tap.
            onSwitchProfile = when (
                ProfileGateRouting.switchRequestRoute(
                    hasGateController = appGateController != null,
                    hasNativeSwitcher = nativeProfileSwitcherController != null,
                )
            ) {
                ProfileGateRouting.SwitchRequestRoute.GateController -> appGateController!!::requestProfileSelection
                ProfileGateRouting.SwitchRequestRoute.NativeSwitcher -> nativeProfileSwitcherController!!::requestManageProfiles
                ProfileGateRouting.SwitchRequestRoute.None -> null
            },
        )
        return
    }

    LaunchedEffect(Unit) {
        if (!ownsAppRuntime) return@LaunchedEffect
        AuthRepository.initialize()
    }

    LaunchedEffect(Unit) {
        if (!ownsAppRuntime) return@LaunchedEffect
        NetworkStatusRepository.ensureStarted()
        MemberAccessRepository.ensureStarted()
        ProfileRepository.loadCachedProfiles()
        AvatarRepository.fetchAvatars()
    }

    val authState by AuthRepository.state.collectAsStateWithLifecycle()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val profileAvatars by AvatarRepository.avatars.collectAsStateWithLifecycle()
    val networkStatusUiState by remember {
        NetworkStatusRepository.uiState
    }.collectAsStateWithLifecycle()

    // Fork: upstream's DeviceSessionRegistration (register_current_device) is omitted on purpose. The
    // fork's SyncDeviceReporter (report_device) is the single device writer; our backend's
    // register_current_device only forwards to report_device, so calling both would write the row twice.

    LaunchedEffect(
        profileState.activeProfile?.profileIndex,
        profileState.activeProfile?.name,
        profileState.activeProfile?.avatarColorHex,
        profileState.activeProfile?.avatarId,
        profileState.activeProfile?.avatarUrl,
        profileAvatars,
    ) {
        val activeProfile = profileState.activeProfile
        val avatarItem = activeProfile?.avatarId?.let { avatarId ->
            profileAvatars.find { it.id == avatarId }
        }
        NativeTabBridge.publishProfileTabIcon(
            name = activeProfile?.name,
            avatarColorHex = activeProfile?.avatarColorHex,
            avatarImageUrl = activeProfile?.let { profileAvatarImageUrl(it, avatarItem) },
            avatarBackgroundColorHex = avatarItem?.bgColor,
        )
    }

    var gateScreen by rememberSaveable { mutableStateOf(AppGateScreen.Loading.name) }
    var editingProfile by remember { mutableStateOf<NuvioProfile?>(null) }
    // Profile-management PIN gate. Lives here (not in the picker) so an unlock survives the trip
    // picker -> editor -> picker, and is dropped when the user leaves management for the app.
    val profileEditGateScope = rememberCoroutineScope()
    val profileEditGate = remember(profileEditGateScope) {
        ProfileEditGate(
            scope = profileEditGateScope,
            check = { profileIndex, pin -> ProfileRepository.checkPinForProfileManagement(profileIndex, pin) },
            canCheckPins = { ProfileRepository.canCheckPinsOnServer() },
            onVerified = { profileIndex, pin -> ProfileRepository.rememberVerifiedPin(profileIndex, pin) },
        )
    }
    val profileEditGateState by profileEditGate.state.collectAsStateWithLifecycle()
    var startupUnlockProfileIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    // The viewer closed the startup PIN prompt: a later profile refresh must not reopen it (startupUnlockProfileIndex()).
    var startupUnlockDismissed by rememberSaveable { mutableStateOf(false) }
    var autoSkipProfileSelection by rememberSaveable { mutableStateOf(false) }
    // The profile whose session is open while the picker shows: none at launch, the active one
    // when the picker was opened from inside the app (switch / manage profiles).
    val pickerSessionProfile = if (autoSkipProfileSelection) null else profileState.activeProfile
    var pendingProfileSwitch by remember { mutableStateOf<PendingProfileSwitch?>(null) }

    var profileSelectionLoading by rememberSaveable { mutableStateOf(false) }
    var skipProfileSelectionEnterAnimation by remember { mutableStateOf(false) }
    var mainContentStarted by rememberSaveable { mutableStateOf(false) }
    var renderedContentReady by rememberSaveable { mutableStateOf(false) }
    // Fork (DR-63): the Tuvora splash intro plays on a cold launch; content ends it (see below).
    val introScope = rememberCoroutineScope()
    var introPending by rememberSaveable {
        mutableStateOf(
            LaunchIntroPolicy.shouldPlayIntro(
                ownsAppRuntime = ownsAppRuntime,
                animationScale = introScope.coroutineContext[MotionDurationScale]?.scaleFactor,
            ),
        )
    }
    val externalMainContentReady = if (!renderMainContent && appGateController != null) {
        val ready by appGateController.mainContentReady.collectAsStateWithLifecycle()
        ready
    } else {
        false
    }

    fun reportAppReady(ready: Boolean) {
        appGateController?.reportAppReady(ready)
        onAppReady?.invoke(ready)
    }

    // Fork: Settings "Sign In" button (signed-out users stay in the app via cached profiles, so
    // nothing else ever routes back to the auth screen).
    // F-5 (sim pass 12-09): collected, not read as state. On iPhone this gate lives in the Home tab's
    // Compose host, which does not recompose while the Settings cover hides it, so a keyed effect never
    // re-ran and Sign In did nothing. The collector runs without a frame and tells the host the app is
    // no longer ready, which closes the cover; the Home host then recomposes onto the auth screen.
    val currentAuthState by rememberUpdatedState(authState)
    LaunchedEffect(Unit) {
        var handled = AuthRepository.signInRequests.value
        AuthRepository.signInRequests.collect { requests ->
            if (requests > handled && GuestSignInPolicy.requestOpensSignIn(currentAuthState)) {
                gateScreen = AppGateScreen.Auth.name
                reportAppReady(false)
            }
            handled = requests
        }
    }
    LaunchedEffect(gateScreen, onAppReady) {
        if (gateScreen != AppGateScreen.Main.name) {
            reportAppReady(false)
        }
    }

    LaunchedEffect(gateScreen, renderMainContent, onMainContentMountChanged) {
        if (renderMainContent) return@LaunchedEffect
        when (gateScreen) {
            AppGateScreen.Main.name -> {
                mainContentStarted = true
                onMainContentMountChanged?.invoke(true)
            }
            AppGateScreen.Loading.name,
            AppGateScreen.Auth.name,
            -> {
                mainContentStarted = false
                appGateController?.reportMainContentReady(false)
                onMainContentMountChanged?.invoke(false)
            }
            else -> onMainContentMountChanged?.invoke(mainContentStarted)
        }
    }

    fun showProfileSelection() {
        autoSkipProfileSelection = false
        profileSelectionLoading = false
        skipProfileSelectionEnterAnimation = true
        gateScreen = AppGateScreen.ProfileSelection.name
    }

    LaunchedEffect(appGateController, renderMainContent) {
        if (renderMainContent) return@LaunchedEffect
        appGateController?.profileSelectionRequests?.collect { showProfileSelection() }
    }

    // Fork (d6a4b9c3d): this host owns the gate whenever it is not a bypassing one. On iOS the Home
    // host renders its own Main content with no AppGateController, so the native switcher (avatar
    // popover, Settings cover's Switch profile) must be heard here — gating on a controller left every
    // request unheard.
    val listensForNativeSwitcher = ProfileGateRouting.listensForNativeSwitcher(
        bypassAppGate = bypassAppGate,
        hasNativeSwitcher = nativeProfileSwitcherController != null,
    )
    LaunchedEffect(nativeProfileSwitcherController, listensForNativeSwitcher) {
        if (!listensForNativeSwitcher) return@LaunchedEffect
        nativeProfileSwitcherController?.requestedManageProfiles?.collect { showProfileSelection() }
    }

    LaunchedEffect(gateScreen) {
        if (gateScreen != AppGateScreen.ProfileSelection.name && gateScreen != AppGateScreen.ProfileEdit.name) {
            profileEditGate.lock()
        }
    }

    LaunchedEffect(externalMainContentReady, renderMainContent) {
        if (!renderMainContent && externalMainContentReady) {
            profileSelectionLoading = false
        }
    }

    LaunchedEffect(
        renderMainContent,
        gateScreen,
        externalMainContentReady,
        introPending,
        onMainContentVisibleChanged,
    ) {
        if (!renderMainContent) {
            onMainContentVisibleChanged?.invoke(
                gateScreen == AppGateScreen.Main.name && externalMainContentReady && !introPending,
            )
        }
    }

    // Fork (769f08dcb, e0a356be2): every "pick a profile, then show Main" goes through the
    // single-flight ProfileSwitchController instead of upstream's selectProfile/completeProfileSelection.
    // The controller runs upstream's preload, then the switch OFF the main thread under a mutex, warms
    // the profile-bound repos, then pulls; Main is revealed only after that awaited sequence, which
    // also keeps AddonRepository.onProfileChanged from racing (and wiping) a fast pull. Upstream's
    // shared LaunchScreen covers the whole sequence (ProfileSwitching shows its loading content).
    fun requestProfileSwitch(profile: NuvioProfile, sync: Boolean) {
        if (!ProfileGateRouting.admitsSwitchRequest(
                hasPendingRequest = pendingProfileSwitch != null,
                controllerSwitchingTo = ProfileSwitchController.switchingTo.value,
            )
        ) {
            return
        }
        if (!renderMainContent) {
            appGateController?.beginContentReload()
        }
        autoSkipProfileSelection = false
        // Upstream 36b768c9a: the picked profile's theme shows from the tap (the switching screen included).
        ThemeSettingsRepository.applyProfileTheme(profile.profileIndex)
        pendingProfileSwitch = PendingProfileSwitch(profile, sync)
        gateScreen = AppGateScreen.ProfileSwitching.name
    }

    LaunchedEffect(nativeProfileSwitcherController, listensForNativeSwitcher) {
        if (!listensForNativeSwitcher) return@LaunchedEffect
        nativeProfileSwitcherController?.selectedProfileIndices?.collect { profileIndex ->
            if (profileIndex == ProfileRepository.state.value.activeProfile?.profileIndex) return@collect
            val profile = ProfileRepository.state.value.profiles
                .firstOrNull { it.profileIndex == profileIndex }
                ?: return@collect
            skipProfileSelectionEnterAnimation = true
            requestProfileSwitch(profile, sync = true)
        }
    }

    LaunchedEffect(gateScreen, pendingProfileSwitch) {
        // A switch request cleared while still parked on ProfileSwitching falls back to the loader.
        if (gateScreen == AppGateScreen.ProfileSwitching.name && pendingProfileSwitch == null) {
            gateScreen = AppGateScreen.Loading.name
        }
    }

    LaunchedEffect(pendingProfileSwitch) {
        val request = pendingProfileSwitch ?: return@LaunchedEffect
        runCatching {
            check(ProfileSwitchController.switch(request.profile.profileIndex, request.syncOnEnter)) {
                "A profile switch is already running"
            }
        }.onSuccess {
            pendingProfileSwitch = null
            autoSkipProfileSelection = false
            gateScreen = AppGateScreen.Main.name
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            pendingProfileSwitch = null
            // The switch did not happen: back to the still-active profile's theme.
            ThemeSettingsRepository.onProfileChanged()
            profileSelectionLoading = false
            gateScreen = AppGateScreen.ProfileSelection.name
        }
    }

    fun handleRememberedStartup(profiles: List<NuvioProfile>, sync: Boolean): Boolean {
        val state = ProfileRepository.state.value
        when (val startup = rememberedStartup(
            profiles, state.rememberLastProfileEnabled, state.hasEverSelectedProfile, ProfileRepository.activeProfileId,
        )) {
            RememberedStartup.None -> {
                startupUnlockProfileIndex = null
                return false
            }
            is RememberedStartup.Enter -> {
                startupUnlockProfileIndex = null
                // Fork: the remembered profile enters through ProfileSwitchController like every pick.
                requestProfileSwitch(startup.profile, sync)
            }
            is RememberedStartup.Unlock -> {
                startupUnlockProfileIndex = startupUnlockIndexFor(startup, startupUnlockDismissed)
                autoSkipProfileSelection = true
                gateScreen = AppGateScreen.ProfileSelection.name
            }
        }
        return true
    }

    fun enterProfileGate(profiles: List<NuvioProfile>, syncOnEnter: Boolean) {
        profileSelectionLoading = false
        startupUnlockDismissed = false
        if (profiles.isEmpty()) {
            autoSkipProfileSelection = true
            gateScreen = AppGateScreen.ProfileSelection.name
            return
        }

        if (handleRememberedStartup(profiles, syncOnEnter)) return

        autoSkipProfileSelection = true
        if (profiles.size == 1) {
            val onlyProfile = profiles.first()
            if (onlyProfile.pinEnabled) {
                gateScreen = AppGateScreen.ProfileSelection.name
                return
            }
            requestProfileSwitch(onlyProfile, sync = syncOnEnter)
        } else {
            gateScreen = AppGateScreen.ProfileSelection.name
        }
    }

    LaunchedEffect(authState, networkStatusUiState.condition, profileState.profiles) {
        // Fork: never re-route the gate while ProfileSwitchController owns the switch.
        if (gateScreen == AppGateScreen.ProfileSwitching.name) return@LaunchedEffect
        val cachedProfiles = profileState.profiles
        val hasCachedProfileAccess =
            cachedProfiles.isNotEmpty() &&
                authState !is AuthState.Authenticated
        val allowCachedProfileAccess =
            hasCachedProfileAccess &&
                (
                    networkStatusUiState.condition != NetworkCondition.Online ||
                        gateScreen != AppGateScreen.Auth.name
                )

        when (authState) {
            is AuthState.Loading -> {
                if (hasCachedProfileAccess) {
                    enterProfileGate(cachedProfiles, syncOnEnter = false)
                } else {
                    gateScreen = AppGateScreen.Loading.name
                }
            }
            is AuthState.Unauthenticated -> {
                if (allowCachedProfileAccess) {
                    enterProfileGate(cachedProfiles, syncOnEnter = false)
                } else {
                    ProfileRepository.clearInMemory()
                    profileSelectionLoading = false
                    gateScreen = AppGateScreen.Auth.name
                }
            }
            is AuthState.Authenticated -> {
                val authenticatedState = authState as AuthState.Authenticated
                ProfileRepository.ensureLoaded(authenticatedState.userId)
                // Fork: a fresh anonymous ("Continue Without Account") session has no profile; seed
                // one default local profile BEFORE the profile gate so it auto-skips into the app
                // instead of an empty "Who's watching?" grid. No-op for a signed-in account.
                ProfileRepository.ensureDefaultLocalProfile()
                if (gateScreen == AppGateScreen.Loading.name || gateScreen == AppGateScreen.Auth.name) {
                    enterProfileGate(ProfileRepository.state.value.profiles, syncOnEnter = true)
                }
            }
        }
    }

    LaunchedEffect((authState as? AuthState.Authenticated)?.userId) {
        val authenticatedState = authState as? AuthState.Authenticated ?: return@LaunchedEffect
        ProfileRepository.ensureLoaded(authenticatedState.userId)
        ProfileRepository.pullProfiles()
    }

    LaunchedEffect(
        gateScreen,
        autoSkipProfileSelection,
        profileState.profiles,
        profileState.hasEverSelectedProfile,
        profileState.rememberLastProfileEnabled,
        profileState.activeProfile?.profileIndex,
        profileState.activeProfile?.pinEnabled,
    ) {
        if (
            autoSkipProfileSelection &&
            gateScreen == AppGateScreen.ProfileSelection.name
        ) {
            if (handleRememberedStartup(profileState.profiles, sync = authState is AuthState.Authenticated)) return@LaunchedEffect

            if (profileState.profiles.size != 1) return@LaunchedEffect

            val onlyProfile = profileState.profiles.first()
            if (onlyProfile.pinEnabled) return@LaunchedEffect

            requestProfileSwitch(onlyProfile, sync = authState is AuthState.Authenticated)
        }
    }

    val mainContentReady = if (renderMainContent) renderedContentReady else externalMainContentReady
    // Fork (DR-63, owner decision): the intro never delays content. The moment Home, the profile
    // picker or sign-in can be shown, release every introPending hold (launch screen, picker,
    // sign-in, onMainContentVisibleChanged) together, on whatever frame the splash is on.
    val launchContentReady = gateScreen == AppGateScreen.Auth.name || when (gateScreen) {
        AppGateScreen.Main.name -> mainContentReady && !profileSelectionLoading
        AppGateScreen.ProfileSelection.name -> !profileSelectionLoading
        else -> false
    }
    if (introPending &&
        LaunchIntroPolicy.phase(0, launchContentReady, reduceMotion = false) == LaunchPhase.Dismiss
    ) {
        SideEffect { introPending = false }
    }
    val launchScreenVisible = introPending || when (gateScreen) {
        // Fork: ProfileSwitching (ProfileSwitchController running) shows the same loading launch screen.
        AppGateScreen.Loading.name, AppGateScreen.ProfileSelection.name, AppGateScreen.ProfileSwitching.name -> true
        AppGateScreen.Main.name -> profileSelectionLoading || !mainContentReady
        else -> false
    }
    val launchScreenState = remember {
        MutableTransitionState(launchScreenVisible)
    }
    launchScreenState.targetState = launchScreenVisible
    var launchScreenShowsProfiles by remember { mutableStateOf(false) }
    if (launchScreenVisible) {
        launchScreenShowsProfiles =
            !introPending && gateScreen == AppGateScreen.ProfileSelection.name && !profileSelectionLoading
    }

    LaunchedEffect(
        renderMainContent,
        gateScreen,
        externalMainContentReady,
        profileSelectionLoading,
        launchScreenState.currentState,
        launchScreenState.isIdle,
        onAppReady,
    ) {
        if (renderMainContent) return@LaunchedEffect
        val launchScreenHidden = launchScreenState.isIdle && !launchScreenState.currentState
        reportAppReady(
            gateScreen == AppGateScreen.Main.name &&
                externalMainContentReady &&
                !profileSelectionLoading &&
                launchScreenHidden,
        )
    }

    val showAuth = gateScreen == AppGateScreen.Auth.name
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = if (introPending && showAuth) AppGateScreen.Loading.name else gateScreen,
            label = "app_gate",
            transitionSpec = {
                val enter = if (targetState == AppGateScreen.Main.name) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(400)) + scaleIn(tween(400), initialScale = 0.94f)
                }
                enter.togetherWith(fadeOut(tween(250)))
            },
        ) { currentGate ->
            when (currentGate) {
                AppGateScreen.Loading.name,
                AppGateScreen.ProfileSwitching.name,
                AppGateScreen.ProfileSelection.name,
                -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.nuvio.colors.background),
                    )
                }
                AppGateScreen.Auth.name -> {
                    // F-4: a guest who came here to sign in goes back to the SAME guest (no new guest id).
                    val resumeGuest: (() -> Unit)? = if (GuestSignInPolicy.canResumeGuest(authState)) {
                        { enterProfileGate(ProfileRepository.state.value.profiles, syncOnEnter = false) }
                    } else {
                        null
                    }
                    PlatformBackHandler(enabled = resumeGuest != null) { resumeGuest?.invoke() }
                    AuthScreen(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.nuvio.colors.background)
                            .padding(LocalVerticalBarPadding.current),
                        onContinueAsGuest = resumeGuest,
                    )
                }
                AppGateScreen.ProfileEdit.name -> {
                    PlatformBackHandler(enabled = gateScreen == AppGateScreen.ProfileEdit.name) {
                        gateScreen = AppGateScreen.ProfileSelection.name
                    }
                    ProfileEditScreen(
                        profile = editingProfile,
                        // Reached from the picker. At launch (autoSkipProfileSelection) nobody is
                        // inside a profile; from "switch / manage profiles" in the app the active
                        // profile's session is still open, so the kids lock applies to it, unless a
                        // guardian unlocked management with their PIN.
                        editorActiveProfile = ProfileEditGatePolicy.editorActiveProfile(
                            sessionProfile = pickerSessionProfile,
                            gateUnlocked = profileEditGateState == ProfileEditGateState.Unlocked,
                        ),
                        onBack = { gateScreen = AppGateScreen.ProfileSelection.name },
                        onSaved = { gateScreen = AppGateScreen.ProfileSelection.name },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                AppGateScreen.Main.name -> {
                    if (renderMainContent) {
                        DisposableEffect(Unit) {
                            onDispose { renderedContentReady = false }
                        }
                        MainAppContent(
                            initialTab = initialTab,
                            initialRoute = initialRoute,
                            useNativeNavigation = useNativeNavigation,
                            useNativeTabBar = useNativeTabBar,
                            useTabletFloatingTabBar = useTabletFloatingTabBar,
                            ownsAppRuntime = ownsAppRuntime,
                            onNavigate = onNavigate,
                            onGoBack = onGoBack,
                            onReplace = onReplace,
                            onActivate = onActivate,
                            onTabTitles = onTabTitles,
                            appGateController = appGateController,
                            onRootContentReady = { ready ->
                                renderedContentReady = ready
                                if (ready) {
                                    profileSelectionLoading = false
                                }
                                onAppReady?.invoke(
                                    ready && gateScreen == AppGateScreen.Main.name,
                                )
                            },
                            onSwitchProfile = {
                                autoSkipProfileSelection = false
                                profileSelectionLoading = false
                                skipProfileSelectionEnterAnimation = false
                                gateScreen = AppGateScreen.ProfileSelection.name
                            },
                        )
                    }
                }
            }
        }

        androidx.compose.animation.AnimatedVisibility(
            visibleState = launchScreenState,
            enter = if (skipProfileSelectionEnterAnimation) {
                EnterTransition.None
            } else {
                fadeIn(tween(400))
            },
            exit = fadeOut(
                tween(if (showAuth) NuvioTokens.Motion.fastMillis else NuvioTokens.Motion.slowMillis),
            ),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(NuvioTokens.Z.dialog),
        ) {
            LaunchScreen(
                profile = pendingProfileSwitch?.profile
                    ?: profileState.activeProfile
                    ?: profileState.profiles.firstOrNull(),
                backdropVisible = !introPending && !showAuth && gateScreen != AppGateScreen.Loading.name,
                showProfiles = launchScreenShowsProfiles,
                // Fork: the switch already runs through ProfileSwitchController (requestProfileSwitch),
                // which does upstream's preload as its first step, so there is nothing to finish here.
                onLoadingShown = {},
                playIntro = introPending,
                onIntroFinished = { introPending = false },
                modifier = Modifier.fillMaxSize(),
            ) {
                val onBack: (() -> Unit)? = if (!autoSkipProfileSelection) {
                    {
                        skipProfileSelectionEnterAnimation = false
                        gateScreen = AppGateScreen.Main.name
                    }
                } else {
                    null
                }
                PlatformBackHandler(
                    enabled = gateScreen == AppGateScreen.ProfileSelection.name && !profileSelectionLoading,
                ) {
                    onBack?.invoke()
                }
                ProfileSelectionScreen(
                    editGate = profileEditGate,
                    sessionProfile = pickerSessionProfile,
                    onProfileSelected = { profile ->
                        if (
                            !profileSelectionLoading &&
                            (autoSkipProfileSelection || profile.profileIndex != ProfileRepository.state.value.activeProfile?.profileIndex)
                        ) {
                            profileSelectionLoading = true
                            skipProfileSelectionEnterAnimation = false
                            startupUnlockProfileIndex = null
                            requestProfileSwitch(
                                profile = profile,
                                sync = authState is AuthState.Authenticated,
                            )
                            if (!renderMainContent) {
                                onActivate?.invoke(AppScreenTab.Home)
                            }
                        }
                    },
                    onEditProfile = { profile ->
                        editingProfile = profile
                        skipProfileSelectionEnterAnimation = false
                        gateScreen = AppGateScreen.ProfileEdit.name
                    },
                    onAddProfile = {
                        editingProfile = null
                        skipProfileSelectionEnterAnimation = false
                        gateScreen = AppGateScreen.ProfileEdit.name
                    },
                    startupUnlockProfileIndex = startupUnlockProfileIndex,
                    onStartupUnlockDismissed = {
                        startupUnlockDismissed = true
                        startupUnlockProfileIndex = null
                    },
                    interactionEnabled = !profileSelectionLoading,
                    onBack = onBack,
                    activeProfileIndex = if (autoSkipProfileSelection) null else profileState.activeProfile?.profileIndex,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // Fork D1: "signed out, data kept — sign in again" and "different account over kept data" prompts.
        if (ownsAppRuntime) AccountSessionPrompts()
    }
}

private data class PendingProfileSwitch(
    val profile: NuvioProfile,
    val syncOnEnter: Boolean,
)

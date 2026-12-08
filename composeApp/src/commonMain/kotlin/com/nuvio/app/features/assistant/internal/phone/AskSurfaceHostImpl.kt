@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.nuvio.app.features.assistant.internal.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.contracts.AskEducationEvent
import com.nuvio.app.core.contracts.AskEducationPolicy
import com.nuvio.app.core.contracts.AskEducationState
import com.nuvio.app.core.contracts.AskEntry
import com.nuvio.app.core.contracts.AskSurfaceHost
import com.nuvio.app.core.contracts.AskTelemetry
import com.nuvio.app.core.contracts.EducationAction
import com.nuvio.app.core.contracts.EducationSurface
import com.nuvio.app.core.contracts.QueryKind
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.core.ui.NavItem
import com.nuvio.app.core.ui.NavSurface
import com.nuvio.app.core.ui.PhoneNavPolicy
import com.nuvio.app.features.assistant.connection.api.ConnectionStatus
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.phone.ui.AskBarTip
import com.nuvio.app.features.assistant.api.PhoneAskDependencies
import com.nuvio.app.features.assistant.internal.TurnContextPolicy
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.chat.PickTargets
import com.nuvio.app.features.assistant.internal.device.DeviceToolRunner
import com.nuvio.app.features.assistant.internal.phone.ui.AskSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The phone and tablet Ask surface: one per process, registered at the composition root. It owns the shared chat
 * controller, the "Connect a TV" signer and the sheet's own navigation ([AskNav]); the composables only read state
 * and call these methods (thin composables, no I/O in the UI).
 */
@OptIn(ExperimentalUuidApi::class)
internal class AskSurfaceHostImpl(private val deps: PhoneAskDependencies) : AskSurfaceHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    /** Built on first use, so a person who never opens Ask costs nothing (not even the stored-session read). */
    val chat: AssistantChatController by lazy {
        chatBuilt.value = true
        AssistantChatController(
            connection = deps.connection,
            tools = deps.tools,
            history = deps.history,
            host = deps.host,
            scope = scope,
            nowMs = nowMs,
            hourOfDay = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour },
            newChatId = { Uuid.random().toString() },
            deviceTools = deps.deviceData?.let { data ->
                DeviceToolRunner(
                    data = data,
                    nowMs = nowMs,
                    zone = { TimeZone.currentSystemDefault() },
                    currentYear = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).year },
                    today = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toString() },
                    region = { TurnContextPolicy.regionFromLocale(deps.host.regionCode()) },
                )
            },
            prefs = deps.prefs,
            onSignInToTuvora = { requestSignIn() },
        )
    }

    /** Null when this device cannot sign for a TV (no relay or authorization wired): no row, never a fake. */
    val signer: TvSignerController? by lazy {
        val relay = deps.pairingRelay ?: return@lazy null
        val auth = deps.signerAuthorization ?: return@lazy null
        TvSignerController(relay, auth, scope, nowMs)
    }

    val canConnectTv: Boolean get() = deps.pairingRelay != null && deps.signerAuthorization != null

    private val _nav = MutableStateFlow(AskNav())
    val nav: StateFlow<AskNav> = _nav.asStateFlow()

    /** F17: this device holds a real Tuvora session. False shows the gate page instead of the chat or the connect page. */
    val signedInToTuvora: StateFlow<Boolean> get() = deps.entry.signedInToTuvora

    private val _signInRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** "Sign in to Tuvora": the sheet is closed first; the shell (Render) opens Settings › Account. */
    fun requestSignIn() {
        close()
        _signInRequests.tryEmit(Unit)
    }

    override val available: StateFlow<Boolean> =
        combine(deps.entry.activeProfileIsKids, deps.entry.onTuvoraBackend) { kids, tuvora -> AskEntryPolicy.available(kids, tuvora) }
            .stateIn(scope, SharingStarted.Eagerly, false)

    /** Settings › Assistant › "Assistant" on this device (PATTERN §7). On until read otherwise from the stored prefs. */
    private val _shownOnDevice = MutableStateFlow(true)
    private var shownSetByUser = false
    val shownOnDevice: StateFlow<Boolean> = _shownOnDevice.asStateFlow()

    override val inNavigation: StateFlow<Boolean> =
        combine(available, _shownOnDevice, AskVisibilityPolicy::inNavigation).stateIn(scope, SharingStarted.Eagerly, false)

    init {
        // A switch to a kids profile (or to a self-hosted backend) closes an open sheet: Ask is not offered there.
        scope.launch { available.collect { if (!it && _nav.value.open) close() } }
        // Hiding Ask does NOT close an open sheet: the person is on its settings page, flipping the switch.
        scope.launch {
            val stored = deps.prefs.askShownOnDevice()
            if (!shownSetByUser) _shownOnDevice.value = stored
        }
    }

    // ------------------------------------------------------------------ search row facts

    /**
     * ChatGPT is connected on this device, for Search's sub-line. Read from the stored session only while someone
     * (Search) is looking, and again whenever the sheet closes (it may have connected), so a person who never reaches
     * Search or Ask costs nothing. Never the network.
     */
    override val connected: StateFlow<Boolean> = _nav.map { it.open }.distinctUntilChanged()
        .map { connectedNow() }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), false)

    private suspend fun connectedNow(): Boolean =
        if (chatBuilt.value) chat.state.value.connection is ConnectionUi.SignedIn
        else deps.connection.status() is ConnectionStatus.SignedIn

    private val chatBuilt = MutableStateFlow(false)

    // ------------------------------------------------------------------ education (DR-56 §4)

    private val _education = MutableStateFlow(AskEducationState())
    override val education: StateFlow<AskEducationState> = _education.asStateFlow()

    /** The stored state has been read for the active profile. Until then nothing is shown: a default would re-teach. */
    private var educationReady = false
    private var lastTipContext: Pair<NavSurface, Boolean>? = null

    private val _barTipLive = MutableStateFlow(false)
    override val barTipLive: StateFlow<Boolean> = _barTipLive.asStateFlow()

    /** Which education surface was on screen in this session before an entry: `none`, `tip` or `examples`. */
    private var sessionEducation = "none"
    private var examplesOnScreen = false
    private val platform: String get() = if (com.nuvio.app.isIos) "ios" else "android"

    private fun applyEducation(event: AskEducationEvent) {
        val next = AskEducationPolicy.reduce(_education.value, event)
        if (next == _education.value) return
        _education.value = next
        scope.launch { runCatching { deps.prefs.setEducationState(next) } }
    }

    private fun loadEducation() {
        educationReady = false
        scope.launch {
            val stored = runCatching { deps.prefs.educationState() }.getOrDefault(AskEducationState())
            _education.value = stored
            educationReady = true
            lastTipContext?.let { (surface, home) -> barTipContext(surface, home) }
        }
    }

    override fun educationEvent(event: AskEducationEvent) {
        applyEducation(event)
        when (event) {
            AskEducationEvent.SearchVisitEnded -> {
                examplesOnScreen = false
                // The third visit ending is the end of the examples (they stop on their own, never on a timer).
                val visits = _education.value.examplesVisits
                if (visits >= AskEducationPolicy.EXAMPLE_VISITS) reportEducation(EducationSurface.SearchExamples, EducationAction.EndedVisits, visits)
            }
            AskEducationEvent.ExamplesDismissed -> {
                examplesOnScreen = false
                reportEducation(EducationSurface.SearchExamples, EducationAction.Dismissed)
            }
            AskEducationEvent.TipShown, AskEducationEvent.AskOpened -> Unit
        }
    }

    override fun reportEducation(surface: EducationSurface, action: EducationAction, visit: Int?) {
        if (surface == EducationSurface.SearchExamples && action == EducationAction.Shown) {
            examplesOnScreen = true
            sessionEducation = "examples"
        }
        runCatching { TelemetryAccess.emit(AskTelemetry.EDUCATION_EVENT, AskTelemetry.education(surface, action, visit, platform)) }
    }

    override fun barTipContext(surface: NavSurface, onHomeRoot: Boolean) {
        lastTipContext = surface to onHomeRoot
        if (!educationReady) return
        if (_barTipLive.value) {
            // The person moved on (another tab, a pushed page, a scroll): the tip leaves, once, for good.
            if (!onHomeRoot) endBarTip(EducationAction.EndedTabChange)
            return
        }
        if (AskEducationPolicy.showTip(_education.value, inNavigation.value, surface, onHomeRoot)) {
            _barTipLive.value = true
            sessionEducation = "tip"
            applyEducation(AskEducationEvent.TipShown)
            reportEducation(EducationSurface.BarTip, EducationAction.Shown)
        }
    }

    override fun dismissBarTip(opened: Boolean) {
        if (_barTipLive.value) endBarTip(if (opened) EducationAction.Opened else EducationAction.Dismissed)
    }

    private fun endBarTip(action: EducationAction) {
        _barTipLive.value = false
        reportEducation(EducationSurface.BarTip, action)
    }

    /** Ask opened by any entry: it ends both education surfaces for this profile, for good. */
    private fun onAskUsed() {
        if (_barTipLive.value) endBarTip(EducationAction.EndedAskUsed)
        if (examplesOnScreen) {
            examplesOnScreen = false
            reportEducation(EducationSurface.SearchExamples, EducationAction.EndedAskUsed)
        }
        applyEducation(AskEducationEvent.AskOpened)
    }

    init {
        // Declared after the education state above, which these read.
        // Ask hidden (switch off, kids profile): the tip has nothing left to point at.
        scope.launch { inNavigation.collect { if (!it) _barTipLive.value = false } }
        // Education is per profile: read it again when the profile changes (the prefs read the active profile's id).
        scope.launch { deps.host.activeProfile.map { it?.id }.distinctUntilChanged().collect { _barTipLive.value = false; loadEducation() } }
    }

    fun setShownOnDevice(on: Boolean) {
        shownSetByUser = true
        _shownOnDevice.value = on
        scope.launch { deps.prefs.setAskShownOnDevice(on) }
    }

    override fun open(draft: String?, entry: AskEntry, queryKind: QueryKind) {
        if (!AskVisibilityPolicy.inNavigation(available.value, _shownOnDevice.value)) return
        // Enumerations only: never the draft (DR-56 §5).
        runCatching { TelemetryAccess.emit(AskTelemetry.ENTRY_EVENT, AskTelemetry.entry(entry, queryKind, sessionEducation, platform)) }
        _nav.value = _nav.value.openAt(AskPage.Chat)
        chat.open()
        // Into the box, never sent. It rides through the gate and the connect page as the chat's own draft.
        if (!draft.isNullOrBlank()) chat.seedDraft(draft)
        onAskUsed()
    }

    override fun openSettings() {
        if (!AskVisibilityPolicy.settingsReachable(available.value)) return
        _nav.value = _nav.value.openAt(AskPage.Settings)
        chat.open()
        chat.showSettings()
    }

    override fun openConnectTv(pairingLink: String?) {
        if (!available.value) return
        val signer = signer ?: return openSettings()
        _nav.value = _nav.value.openAt(AskPage.ConnectTv)
        chat.open()
        if (pairingLink != null) signer.openLink(pairingLink) else signer.start()
    }

    fun showPage(page: AskPage) {
        when (page) {
            AskPage.Chat -> chat.backToChat()
            AskPage.RecentChats -> chat.showRecentChats()
            AskPage.Settings -> chat.showSettings()
            AskPage.ConnectTv -> signer?.start() ?: return
        }
        _nav.update { it.show(page) }
    }

    fun ask(dialog: AskDialog) = _nav.update { it.ask(dialog) }

    fun dismissDialog() = _nav.update { it.dismissDialog() }

    fun confirmDeleteChats() {
        chat.confirmDeleteChats()
        _nav.update { it.dismissDialog() }
    }

    fun confirmDisconnect() {
        chat.confirmDisconnect()
        _nav.update { it.dismissDialog() }
    }

    /** System Back / the edge swipe (PATTERN §2.3): one step at a time. */
    fun back() {
        val next = _nav.value.back()
        if (!next.open) return close()
        if (next.page == AskPage.Chat && _nav.value.page != AskPage.Chat) chat.backToChat()
        _nav.value = next
    }

    /** Close button or drag down: the chat and its draft are kept; a working turn runs on inside its deadlines. */
    fun close() {
        _nav.value = _nav.value.close()
        chat.close()
    }

    /**
     * A poster in an answer: the title's details page when [PickTargets] knows where it opens, else nothing (a tap
     * must never land on a wrong page). The sheet or panel covers the screen, so it closes first; the shell navigates.
     */
    fun openPick(id: String, onOpenTitle: (type: String, id: String, name: String) -> Unit) {
        val target = PickTargets.of(id, chat.state.value.titles[id]) ?: return
        close()
        onOpenTitle(target.type, target.id, target.name)
    }

    @Composable
    override fun Render(onOpenTitle: (type: String, id: String, name: String) -> Unit, onOpenSignIn: () -> Unit, modifier: Modifier) {
        val openSignIn by rememberUpdatedState(onOpenSignIn)
        LaunchedEffect(Unit) { _signInRequests.collect { openSignIn() } }
        AskSurface(this, onOpenTitle, modifier)
    }

    @Composable
    override fun BarTip(onOpenSearch: () -> Unit, modifier: Modifier) {
        val live by barTipLive.collectAsStateWithLifecycle()
        if (!live) return
        // Where Search sits across the Compose phone bar, from the same policy that draws the bar.
        val bar = PhoneNavPolicy.bar(true, NavSurface.PhoneComposeBar)
        val anchor = (bar.indexOf(NavItem.Search) + 0.5f) / bar.size
        AskBarTip(
            anchorFraction = anchor,
            onClose = { dismissBarTip(opened = false) },
            onTap = { dismissBarTip(opened = true); onOpenSearch() },
            modifier = modifier,
        )
    }
}

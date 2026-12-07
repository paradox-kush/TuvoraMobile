@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.nuvio.app.features.assistant.internal.phone

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nuvio.app.core.contracts.AskSurfaceHost
import com.nuvio.app.features.assistant.api.PhoneAskDependencies
import com.nuvio.app.features.assistant.internal.TurnContextPolicy
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.chat.PickTargets
import com.nuvio.app.features.assistant.internal.device.DeviceToolRunner
import com.nuvio.app.features.assistant.internal.phone.ui.AskSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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

    fun setShownOnDevice(on: Boolean) {
        shownSetByUser = true
        _shownOnDevice.value = on
        scope.launch { deps.prefs.setAskShownOnDevice(on) }
    }

    override fun open() {
        if (!AskVisibilityPolicy.inNavigation(available.value, _shownOnDevice.value)) return
        _nav.value = _nav.value.openAt(AskPage.Chat)
        chat.open()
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
    override fun Render(onOpenTitle: (type: String, id: String, name: String) -> Unit, modifier: Modifier) {
        AskSurface(this, onOpenTitle, modifier)
    }
}

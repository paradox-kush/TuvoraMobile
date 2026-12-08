package com.tuvora.tvos.assistant

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.hostedAccessTokenOrNull
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.network.SyncBackendDefaults
import com.nuvio.app.core.network.SyncBackendRepository
import com.nuvio.app.core.network.hasSameConnectionIdentity
import com.nuvio.app.core.sync.SyncManager
import com.nuvio.app.core.telemetry.api.TelemetryAccess
import com.nuvio.app.features.assistant.api.ApplePairingCryptoBridge
import com.nuvio.app.features.assistant.api.AssistantHostPort
import com.nuvio.app.features.assistant.api.AssistantProfile
import com.nuvio.app.features.assistant.api.FailureAction
import com.nuvio.app.features.assistant.api.TuvoraSessionPort
import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import com.nuvio.app.features.assistant.internal.chat.AssistantChatController
import com.nuvio.app.features.assistant.internal.endpoint.KtorAssistantTools
import com.nuvio.app.features.iptv.AccountKind
import com.nuvio.app.features.iptv.ProviderSetupConfig
import com.nuvio.app.features.iptv.accountKindOf
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.auth.auth
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import platform.Foundation.NSLocale
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Ask on Apple TV, for the SwiftUI views (tvosApp `Sources/Ask/`). The shared `AssistantChatController` runs the
 * chat exactly as on Desktop and the phones; this object adapts it to a TV:
 *  - [ui] is the controller's state projected by [TvAskProjection] (tested), re-projected when an Undo runs out
 *    ([tick] at `nextChangeAtMs`) — one wait, no ticking clock;
 *  - [pair] is the Connect screen's pairing session, run from the view's `.task` (so it lives only while the screen
 *    is up); its ending completes the controller's connect;
 *  - links open as QR hand-offs: [qrLink] is what the panel shows in `QrHandOffDialog`.
 * Views do no I/O and make no decisions: they draw [ui] and call [perform].
 */
object TvAsk {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val monotonic = TimeSource.Monotonic.markNow()
    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    // ---------------------------------------------------------------- wiring

    private val host = object : AssistantHostPort {
        override val activeProfile: StateFlow<AssistantProfile?> = ProfileRepository.state
            .map { s -> s.activeProfile?.let { AssistantProfile(it.profileIndex.toString(), it.name) } }
            .stateIn(scope, SharingStarted.Eagerly, null)

        /** After an apply: pull the changed surface once, for the active profile (never a poll). */
        override fun refreshSurface(surface: String) {
            val profileId = ProfileRepository.state.value.activeProfile?.profileIndex ?: return
            SyncManager.requestRealtimeSurfacePull(profileId, surface)
        }

        /** A TV opens no browser: the link becomes a QR the person scans with their phone. */
        override fun openInBrowser(url: String) {
            if (url.startsWith("https://")) _qrLink.value = url
        }

        override fun regionCode(): String? = NSLocale.currentLocale.countryCode
    }

    private val session = object : TuvoraSessionPort {
        override suspend fun accessToken(): String? = hostedAccessTokenOrNull()
        override suspend fun refresh(): Boolean = runCatching {
            SupabaseProvider.client.auth.refreshCurrentSession()
            true
        }.getOrDefault(false)
        override fun webBaseUrl(): String = ProviderSetupConfig.webBaseUrl
    }

    private val connection: ChatGptConnection by lazy { TvAskPlatform.connection() }
    private val signIn: TvPairingSignIn get() = connection as TvPairingSignIn

    @OptIn(ExperimentalUuidApi::class)
    private val controller: AssistantChatController by lazy {
        AssistantChatController(
            connection = connection,
            tools = KtorAssistantTools(
                HttpClient(Darwin) {
                    install(HttpTimeout) {
                        connectTimeoutMillis = 30_000
                        socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    }
                    expectSuccess = false
                },
                session,
            ),
            history = TvAskPlatform.history(),
            host = host,
            scope = scope,
            nowMs = ::nowMs,
            hourOfDay = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour },
            newChatId = { Uuid.random().toString() },
            // Named gap: no device tools on Apple TV yet (title database, watch progress, guide) — as Android TV.
            deviceTools = null,
            prefs = TvAskPlatform.prefs { host.activeProfile.value?.id },
            onSignInToTuvora = { requestSignIn() },
        ).also { c ->
            scope.launch {
                c.state.collect { s ->
                    latch.observe(s.toast)
                    _notice.value = latch.notice
                }
            }
        }
    }

    // ---------------------------------------------------------------- what Swift reads

    /** DR-47 entry 1 (the sidebar "Ask"): adult profile, Tuvora's own backend, a real Tuvora account. */
    val visible: StateFlow<Boolean> = combine(AuthRepository.state, ProfileRepository.state) { _, profiles ->
        TvAskEntryPolicy.visible(
            kidsProfile = profiles.activeProfile?.isKids == true,
            hostedBackend = SyncBackendDefaults.hosted().hasSameConnectionIdentity(SyncBackendRepository.selectedBackend),
        )
    }.stateIn(scope, SharingStarted.Eagerly, false)

    /** F17: this TV holds a real Tuvora account. False opens the panel on the account gate (no request is made). */
    val signedInToTuvora: StateFlow<Boolean> = AuthRepository.state
        .map { accountKindOf(it) == AccountKind.REAL }
        .stateIn(scope, SharingStarted.Eagerly, accountKindOf(AuthRepository.state.value) == AccountKind.REAL)

    private val _signInRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** "Sign in to Tuvora" (the gate, or the mid-chat card): the panel closes and the shell opens Settings. */
    val signInRequests: SharedFlow<Unit> = _signInRequests.asSharedFlow()

    private val latch = TvAskNoticeLatch()
    private val _notice = MutableStateFlow<String?>(null)
    private val clock = MutableStateFlow(nowMs())

    val ui: StateFlow<TvAskUi> by lazy {
        combine(controller.state, clock, _notice, signedInToTuvora) { s, now, notice, signedIn ->
            TvAskProjection.project(s, now, notice, signedIn)
        }.stateIn(scope, SharingStarted.Eagerly, TvAskProjection.project(controller.state.value, nowMs(), null, signedInToTuvora.value))
    }

    private val _qrLink = MutableStateFlow<String?>(null)
    val qrLink: StateFlow<String?> = _qrLink.asStateFlow()

    private var opened = false

    init {
        // A profile switch to Kids, a sign-out or a backend switch closes Ask where it stands (the entry disappears).
        scope.launch { visible.collect { if (!it && opened) controller.close() } }
    }

    // ---------------------------------------------------------------- what Swift calls

    private fun requestSignIn() {
        close()
        _signInRequests.tryEmit(Unit)
    }

    fun open() {
        opened = true
        controller.open()
    }

    fun close() {
        opened = false
        _qrLink.value = null
        controller.close()
    }

    fun perform(action: TvAskAction) {
        clearNotice()
        TvAskDispatch.perform(action, target)
    }

    fun draftChanged(text: String) = controller.draftChanged(text)

    /** The composer's Return / Send (the field is the system keyboard; dictation is inside it). */
    fun sendDraft() {
        clearNotice()
        controller.send()
    }

    fun dismissNotice() = clearNotice()

    fun closeQr() {
        _qrLink.value = null
    }

    /** Re-project now: the view calls it at `ui.nextChangeAtMs` (an Undo running out). */
    fun tick() {
        clock.value = nowMs()
    }

    /**
     * Menu/Back inside the panel. Does the controller's part and returns what the view must do itself (close the
     * QR sheet, leave the pairing screen, dismiss the panel).
     */
    fun back(qrOpen: Boolean): TvAskBack {
        val step = TvAskBackPolicy.onBack(qrOpen, ui.value.screen)
        when (step) {
            TvAskBack.CLOSE_QR -> closeQr()
            TvAskBack.CLOSE_CONFIRM -> if (ui.value.screen == TvAskScreen.CONFIRM_DELETE_CHATS) controller.showRecentChats() else controller.showSettings()
            TvAskBack.BACK_TO_CHAT -> controller.backToChat()
            TvAskBack.LEAVE_PAIRING -> leavePairing()
            TvAskBack.CLOSE_PANEL -> close()
        }
        return step
    }

    /**
     * The Connect screen's pairing, from the view's `.task(id:)`: leaving the screen cancels it (and the relay row).
     * [tvLabel] is this TV's name as tvOS gives it. Telemetry: outcome, surface and seconds — no id, code or token.
     */
    suspend fun pair(tvLabel: String, onUi: (TvPairingUi) -> Unit) {
        val end = TvPairingSession(
            relay = SupabaseTvPairingRelay,
            crypto = TvAskPlatform.pairingCrypto(),
            receiver = TvHandoverReceiver(TvAskPlatform.acceptance()::check, connection),
            tvLabel = tvLabel,
            monoMs = { monotonic.elapsedNow().inWholeMilliseconds },
            wallMs = ::nowMs,
            report = { outcome, seconds ->
                TelemetryAccess.emit("assistant_tv_pairing", mapOf("outcome" to outcome.wire, "surface" to "apple_tv", "seconds" to seconds))
            },
        ).pair(onUi)
        signIn.finish(end)
    }

    /** Back on the pairing screen, or its Close: stop waiting and go back to the intro (nothing was connected). */
    fun leavePairing() {
        controller.cancelConnect()
        controller.backToConnect()
    }

    /** XCTest: the golden vector against the real CryptoKit bridge. Empty = conforms. */
    fun pairingCryptoFailures(bridge: ApplePairingCryptoBridge): List<String> =
        TvPairingCryptoCheck.failures(TvAskPlatform.pairingCrypto(bridge))

    private fun clearNotice() {
        latch.clear()
        _notice.value = null
    }

    private val target = object : TvAskTarget {
        override fun connect() { controller.connect() }
        override fun close() { this@TvAsk.close() }
        override fun signInToTuvora() { requestSignIn() }
        override fun dismissPlanNotice() { controller.dismissPlanNotice() }
        override fun backToConnect() { controller.backToConnect() }
        override fun send(text: String) { controller.send(text) }
        override fun chip(text: String) { controller.chip(text) }
        override fun stop() { controller.stop() }
        override fun tryAgain(turnId: String) { controller.tryAgain(turnId) }
        override fun failureAction(turnId: String, action: FailureAction) { controller.failureAction(turnId, action) }
        override fun askAgain(turnId: String) { controller.askAgain(turnId) }
        override fun apply(turnId: String) { controller.apply(turnId) }
        override fun keep(turnId: String) { controller.keep(turnId) }
        override fun undo(turnId: String) { controller.undo(turnId) }
        override fun openSource(url: String) { controller.openSource(url) }
        override fun newChat() { controller.newChat() }
        override fun showRecentChats() { controller.showRecentChats() }
        override fun openChat(chatId: String) { controller.openChat(chatId) }
        override fun deleteChat(chatId: String) { controller.deleteChat(chatId) }
        override fun retryRecentChats() { controller.retryRecentChats() }
        override fun askDeleteChats() { controller.askDeleteChats() }
        override fun confirmDeleteChats() { controller.confirmDeleteChats() }
        override fun askDisconnect() { controller.askDisconnect() }
        override fun confirmDisconnect() { controller.confirmDisconnect() }
        override fun backToChat() { controller.backToChat() }
        override fun showSettings() { controller.showSettings() }
        override fun setWatchSharing(on: Boolean) { controller.setWatchSharing(on) }
        override fun openManageUsage() { controller.openManageUsage() }
        override fun dismissDataNotice() { controller.dismissDataNotice() }
    }
}

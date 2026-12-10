package com.nuvio.app.features.assistant.internal.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.assistant.api.StoredChat
import com.nuvio.app.features.assistant.internal.chat.AssistantPanelState
import com.nuvio.app.features.assistant.internal.chat.ConnectionUi
import com.nuvio.app.features.assistant.internal.chat.RecentChatsUi
import com.nuvio.app.features.assistant.internal.phone.AskAccountGatePolicy
import com.nuvio.app.features.assistant.internal.phone.AskChatPage
import com.nuvio.app.features.assistant.internal.phone.AskDialog
import com.nuvio.app.features.assistant.internal.phone.AskNav
import com.nuvio.app.features.assistant.internal.phone.AskPage
import com.nuvio.app.features.assistant.internal.phone.AskSurfaceHostImpl
import com.nuvio.app.features.assistant.internal.phone.PhoneAskCopy
import com.nuvio.app.features.assistant.internal.ui.AssistantCopy
import kotlinx.coroutines.launch

/** Phones are under this width; at it and over, Ask is a 480 dp end panel (PATTERN §4.1, K3 "tablet: side panel"). */
private val TABLET_MIN_WIDTH = 768.dp
private val TABLET_PANEL_WIDTH = 480.dp

/**
 * The Ask container (K3 anatomy, E4): `NuvioModalBottomSheet(fullHeight = true)` on a phone, the same content in a
 * 480 dp end panel on a tablet. Draws nothing while closed. Thin: reads state, calls the host.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AskSurface(host: AskSurfaceHostImpl, onOpenTitle: (type: String, id: String, name: String) -> Unit, modifier: Modifier) {
    val nav by host.nav.collectAsStateWithLifecycle()
    if (!nav.open) return
    val state by host.chat.state.collectAsStateWithLifecycle()
    val openTitle by rememberUpdatedState(onOpenTitle)
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (maxWidth >= TABLET_MIN_WIDTH) {
            // Tablet: an end panel; the screen beside it stays usable (E4). Back steps through the sheet's pages.
            PlatformBackHandler(enabled = true) { host.back() }
            Surface(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(TABLET_PANEL_WIDTH),
                color = MaterialTheme.nuvio.colors.surfaceSheet,
                contentColor = MaterialTheme.nuvio.colors.textPrimary,
                border = BorderStroke(MaterialTheme.nuvio.borders.hairline, MaterialTheme.nuvio.colors.borderSubtle),
            ) {
                Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                    // The panel lies over the screen, so a pick closes it before its details page opens.
                    CompositionLocalProvider(LocalAskOpenPick provides { id -> host.openPick(id, openTitle) }) {
                        AskBody(host, nav, state, isTablet = true, onClose = host::close, onSignIn = host::requestSignIn)
                    }
                }
            }
        } else {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val scope = rememberCoroutineScope()
            // The sheet closes itself on Back from the chat; a page or a confirm takes one step back first.
            PlatformBackHandler(enabled = nav.page != AskPage.Chat || nav.dialog != null) { host.back() }
            NuvioModalBottomSheet(
                onDismissRequest = host::close,
                sheetState = sheetState,
                fullHeight = true,
            ) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = true).imePadding()) {
                    // A pick slides the sheet away (as Close does), then its details page opens.
                    val openPick: (String) -> Unit = { id ->
                        scope.launch { dismissNuvioBottomSheet(sheetState) { host.openPick(id, openTitle) } }
                    }
                    CompositionLocalProvider(LocalAskOpenPick provides openPick) {
                        AskBody(
                            host = host,
                            nav = nav,
                            state = state,
                            isTablet = false,
                            onClose = { scope.launch { dismissNuvioBottomSheet(sheetState) { host.close() } } },
                            // F17: the sheet slides away, then the shell opens Settings › Account.
                            onSignIn = { scope.launch { dismissNuvioBottomSheet(sheetState) { host.requestSignIn() } } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.AskBody(
    host: AskSurfaceHostImpl,
    nav: AskNav,
    state: AssistantPanelState,
    isTablet: Boolean,
    onClose: () -> Unit,
    onSignIn: () -> Unit,
) {
    // F17: with no Tuvora session the chat page is the sign-in gate, before the connect page and before any request.
    val signedInToTuvora by host.signedInToTuvora.collectAsStateWithLifecycle()
    val chatPage = AskAccountGatePolicy.page(signedInToTuvora, state.connection)
    val connected = chatPage == AskChatPage.Chat
    val shownOnDevice by host.shownOnDevice.collectAsStateWithLifecycle()
    AskHeader(
        title = when (nav.page) {
            AskPage.Chat -> AssistantCopy.PANEL_TITLE
            AskPage.RecentChats -> AssistantCopy.RECENT_CHATS
            AskPage.Settings -> PhoneAskCopy.SETTINGS_TITLE
            AskPage.ConnectTv -> AssistantCopy.CONNECT_A_TV
        },
        onBack = if (nav.page == AskPage.Chat) null else host::back,
        showChatActions = nav.page == AskPage.Chat && connected,
        onNewChat = host.chat::newChat,
        onRecentChats = { host.showPage(AskPage.RecentChats) },
        onSettings = { host.showPage(AskPage.Settings) },
        onClose = onClose,
    )
    Box(Modifier.fillMaxWidth().weight(1f)) {
        when (nav.page) {
            AskPage.Chat -> when (chatPage) {
                AskChatPage.Gate -> AskAccountGate(
                    chatGptConnected = state.connection is ConnectionUi.SignedIn,
                    onSignIn = onSignIn,
                    // The draft is kept for the next open in this session (S7).
                    onNotNow = onClose,
                )
                AskChatPage.Chat -> AskChat(host.chat, state)
                // Declining to connect keeps nothing a Search row handed in (S6).
                AskChatPage.Connect -> AskConnect(host.chat, state.connection, onNotNow = { host.chat.dropSeededDraft(); onClose() })
            }
            AskPage.RecentChats -> AskRecentChats(
                recent = state.recent,
                onOpen = { id -> host.chat.openChat(id); host.showPage(AskPage.Chat) },
                onDelete = host.chat::deleteChat,
                onRetry = { host.chat.retryRecentChats() },
                onDeleteAll = { host.ask(AskDialog.DeleteChats) },
            )
            AskPage.Settings -> AskSettingsPage(
                state = state,
                isTablet = isTablet,
                canConnectTv = host.canConnectTv,
                shownOnDevice = shownOnDevice,
                onShownOnDevice = host::setShownOnDevice,
                onConnect = { host.showPage(AskPage.Chat); host.chat.connect() },
                onManageUsage = host.chat::openManageUsage,
                onConnectTv = { host.showPage(AskPage.ConnectTv) },
                onDisconnect = { host.ask(AskDialog.Disconnect) },
                onRecentChats = { host.showPage(AskPage.RecentChats) },
                onDeleteChats = { host.ask(AskDialog.DeleteChats) },
                onWatchSharing = host.chat::setWatchSharing,
            )
            AskPage.ConnectTv -> host.signer?.let { ConnectTvScreens(it, onDone = host::back) }
        }
    }
    when (nav.dialog) {
        AskDialog.DeleteChats -> AskConfirm(
            title = PhoneAskCopy.DELETE_CHATS_TITLE,
            body = AssistantCopy.deleteChatsBody(chatCount(state.recent), state.profileName),
            confirm = AssistantCopy.DELETE_CHATS,
            onConfirm = host::confirmDeleteChats,
            onDismiss = host::dismissDialog,
        )
        AskDialog.Disconnect -> AskConfirm(
            title = PhoneAskCopy.DISCONNECT_TITLE,
            body = PhoneAskCopy.DISCONNECT_BODY,
            confirm = AssistantCopy.DISCONNECT_CONFIRM,
            onConfirm = host::confirmDisconnect,
            onDismiss = host::dismissDialog,
        )
        null -> Unit
    }
}

/** K3 header (D6, B4): the title, New chat, Recent chats, settings (the "gear" the tools' message names), Close. */
@Composable
private fun AskHeader(
    title: String,
    onBack: (() -> Unit)?,
    showChatActions: Boolean,
    onNewChat: () -> Unit,
    onRecentChats: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = tokens.spacing.sheetPadding, vertical = tokens.spacing.controlGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.controlGap),
    ) {
        if (onBack != null) {
            NuvioIconActionButton(icon = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = AssistantCopy.BACK_TO_CHAT, onClick = onBack)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, color = tokens.colors.textPrimary, modifier = Modifier.weight(1f))
        if (showChatActions) {
            NuvioIconActionButton(icon = Icons.Filled.Add, contentDescription = AssistantCopy.NEW_CHAT, onClick = onNewChat)
            NuvioIconActionButton(icon = Icons.Filled.History, contentDescription = AssistantCopy.RECENT_CHATS, onClick = onRecentChats)
            NuvioIconActionButton(icon = Icons.Filled.Settings, contentDescription = PhoneAskCopy.SETTINGS_OPEN, onClick = onSettings)
        }
        NuvioIconActionButton(icon = Icons.Filled.Close, contentDescription = AssistantCopy.CLOSE, onClick = onClose)
    }
}

/** E2: upstream's `DialogSurface`; the safe choice first ("Cancel"), then the destructive button (B5). No typed word (DR-48). */
@Composable
internal fun AskConfirm(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    DialogSurface(onDismissRequest = onDismiss, title = title, message = body) {
        DialogButtons {
            DialogButton(text = PhoneAskCopy.CANCEL, onClick = onDismiss, style = DialogButtonStyle.Secondary)
            DialogButton(text = confirm, onClick = onConfirm, style = DialogButtonStyle.Destructive)
        }
    }
}

private fun chatCount(recent: RecentChatsUi): Int = (recent as? RecentChatsUi.Loaded)?.chats?.size ?: 0

internal fun StoredChat.titleLine(): String = title.ifBlank { AssistantCopy.NEW_CHAT }

package com.nuvio.app.core.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.nuvio
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.isLocalOnly
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerRepository
import kotlinx.coroutines.IO
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

@Composable
fun DeviceSourcesHost(ownsAppRuntime: Boolean) {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
    if (auth == com.nuvio.app.core.auth.AuthState.Loading) return
    DeviceSources.activate()
    val engine = remember(auth) { DeviceSources.engine() }
    val view by engine.state.collectAsStateWithLifecycle()
    val requested by DeviceSources.showSettings.collectAsStateWithLifecycle()
    var visible by remember(engine) { mutableStateOf(false) }
    val profile = profiles.activeProfile?.profileIndex ?: 1
    val owner = LocalLifecycleOwner.current
    val iptvCatalog = com.nuvio.app.core.contracts.IptvCatalogAccess.catalogOrNull
    val iptv by (iptvCatalog?.devicePreferenceSources ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<DeviceSourceDescriptor>()) }).collectAsStateWithLifecycle()
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val servers by ServerRepository.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(engine,profile,owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            engine.refresh(profile)
            awaitCancellation()
        }
    }
    LaunchedEffect(engine, ownsAppRuntime) {
        // Native destinations each embed a host. Only the app runtime invalidates shared
        // caches: a new player host must not clear the retained source screen on first emission.
        if (!ownsAppRuntime) return@LaunchedEffect
        engine.state.map { it.availabilityEpoch }.distinctUntilChanged().collect {
            com.nuvio.app.features.details.MetaDetailsRepository.clear()
            com.nuvio.app.features.search.SearchRepository.clear()
            com.nuvio.app.features.streams.StreamsRepository.clear()
            com.nuvio.app.features.home.HomeRepository.clear()
            // Invalidate before publishing a revision: observers may start reloading immediately.
            AddonRepository.onDeviceSourcesChanged()
            ServerRepository.onDeviceSourcesChanged()
            iptvCatalog?.devicePreferencesChanged()
        }
    }
    LaunchedEffect(view.mode) {
        // "select" is no longer a question to put to the viewer: a new device sets itself up, and a failed
        // first attempt retries on the next resume. Only states that need a decision open the dialog.
        if (view.mode in listOf("replaced","storage_error")) visible = true
    }
    LaunchedEffect(requested) { if (requested) { visible = true; engine.refresh(profile) } }
    LaunchedEffect(engine,profile,addons.addons,servers.connections,iptv) {
        if (engine.state.value.mode == "local") {
            val old = engine.state.value.disk.sources.values.flatten()
            fun source(kind: String, ref: String, name: String, on: Boolean) = DeviceSourceDescriptor(
                old.firstOrNull { it.kind == kind && it.sourceRef == ref }?.sourceId ?: Uuid.random().toString(),
                kind,ref,name,on,profile)
            val sources = addons.addons.map { source("addon",it.manifestUrl,it.displayTitle,it.enabled) } +
                servers.connections.map { source("media_server","${it.providerId}|${it.remoteServerId}|${it.remoteUserId}",it.name,it.enabled) } + iptv.map { source("iptv",it.sourceRef,it.name,it.accountEnabled) }
            // The commit seals through the OS secret store (Keychain, Keystore, DPAPI via PowerShell): blocking, so never
            // on Main (as TV). A failed save is reported in the engine's state, never thrown (Sentry DESKTOP-5/6/7).
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { engine.localSources(profile,sources) }
        }
    }
    if (visible) DeviceSourceSettings(engine,profile, onSetupComplete = { com.nuvio.app.core.sync.SyncManager.syncNow(profile) }) { visible = false; DeviceSources.showSettings.value = false }
}

@Composable
fun DeviceSourceSettings(engine: DeviceSourceEngine, profile: Int, onSetupComplete: () -> Unit = {}, onClose: () -> Unit) {
    val view by engine.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(com.nuvio.app.core.sync.syncDeviceName().take(120).ifBlank { "My device" }) }
    var error by remember { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var managing by remember(engine) { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<DeviceSetupSummary?>(null) }
    var savedSetupsExpanded by remember { mutableStateOf(false) }
    var editingName by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val continueFocus = remember { FocusRequester() }
    val choosing = view.mode != "unavailable" && view.mode != "local" && !AuthRepository.state.value.isLocalOnly && (!view.ready || managing)
    LaunchedEffect(choosing,view.busy) {
        if (choosing && !view.busy) continueFocus.requestFocus()
    }

    fun action(block: suspend () -> Unit) {
        if (actionBusy) return
        actionBusy = true
        scope.launch { try { error = null; block() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { error = "Could not save your choice. Please retry." }
            finally { actionBusy = false } }
    }
    val tokens = MaterialTheme.nuvio
    DialogSurface(
        onDismissRequest = onClose,
        title = if (choosing && !view.ready) "Set up this device" else "Sources on this device",
    ) {
        Column(
            Modifier.weight(1f, fill = false).widthIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap),
        ) {
                if (view.ready) Text("${view.disk.binding?.label ?: "Local setup"} · Profile $profile", style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
                val status = error ?: view.message ?: when {
                    view.busy -> "Syncing…"
                    view.disk.pending.isNotEmpty() -> "Saved on this device · waiting to sync"
                    else -> null
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary) }
                if (view.mode != "unavailable") {
                    if (view.ready) {
                        for (kind in listOf("addon","media_server","iptv")) {
                            NuvioSectionLabel(when(kind) { "addon" -> "Addons"; "iptv" -> "IPTV playlists"; else -> "Media servers" })
                            view.disk.sources[profile].orEmpty().filter { it.kind == kind }.forEach { source ->
                                val on = source.accountEnabled && engine.choice(profile,source.sourceId)
                                DialogOption(
                                    text = source.name,
                                    selected = on,
                                    description = if (!source.accountEnabled) "Disabled for all devices" else null,
                                    enabled = source.accountEnabled,
                                    role = Role.Switch,
                                    modifier = Modifier.semantics { contentDescription = source.name + " on this device" },
                                    onClick = { action {
                                        engine.setChoice(profile,source.sourceId,!on)
                                        engine.refresh(profile,refreshSources = false,forceDelta = false)
                                    } },
                                )
                                val pending = view.disk.pending.firstOrNull { it.profile == profile && it.source == source.sourceId && it.conflict }
                                if (pending != null) {
                                    Text("Changed elsewhere. Choose which setting to keep.", style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                                    DialogButtons {
                                        DialogButton("Use saved choice", onClick = { action { engine.resolve(profile,source.sourceId,false) } })
                                        DialogButton("Apply my choice", onClick = { action { engine.resolve(profile,source.sourceId,true); engine.refresh(profile,false,false) } })
                                    }
                                }
                            }
                        }
                    }
                    if (view.mode == "storage_error" && view.disk.binding == null) {
                        Text("Saved choices could not be read. Starting again uses account defaults.", style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
                        DialogButton(
                            "Start local setup again",
                            style = DialogButtonStyle.Primary,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { action { engine.startLocal() } },
                            enabled = com.nuvio.app.core.auth.AuthRepository.state.value.let { it !is com.nuvio.app.core.auth.AuthState.Authenticated || it.isAnonymous },
                        )
                    }
                    if (view.ready && view.mode != "local") NuvioActionLabel("Manage saved setups", onClick = { managing = !managing })
                    if (choosing) {
                        Text("Use your account’s addons, servers and IPTV.", style = MaterialTheme.typography.bodyMedium, color = tokens.colors.textSecondary)
                        if (!editingName) Text(name, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary)
                        if (editingName) OutlinedTextField(value = name,onValueChange = { name = it.take(120) },
                            label = { Text("Device name") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); continueFocus.requestFocus() }))
                        DialogButton(
                            if (view.disk.binding?.registration != null) "Retry" else "Continue",
                            style = DialogButtonStyle.Primary,
                            modifier = Modifier.fillMaxWidth().focusRequester(continueFocus),
                            enabled = !view.busy && !actionBusy && name.isNotBlank(),
                            onClick = {
                                keyboard?.hide()
                                action { if (view.disk.binding?.registration != null) engine.refresh(profile) else engine.select(name,profile = profile); if (engine.state.value.ready) { onSetupComplete(); onClose() } }
                            },
                        )
                        NuvioActionLabel(if (editingName) "Keep this name" else "Change device name", onClick = { editingName = !editingName })
                        if (view.setups.isNotEmpty()) {
                            NuvioActionLabel(
                                if (savedSetupsExpanded) "Hide saved settings" else "Use saved device settings",
                                onClick = { savedSetupsExpanded = !savedSetupsExpanded },
                            )
                            if (savedSetupsExpanded) view.setups.forEach { setup ->
                                Column(verticalArrangement = Arrangement.spacedBy(tokens.spacing.listGap)) {
                                    Text(setup.label, style = MaterialTheme.typography.bodyLarge, color = tokens.colors.textPrimary)
                                    DialogButtons {
                                        DialogButton("Restore", enabled = !view.busy && !actionBusy, onClick = { keyboard?.hide(); replacing = setup })
                                        DialogButton("Copy to this device", enabled = !view.busy && !actionBusy && name.isNotBlank(), onClick = { action {
                                            engine.select(name,setup,true,profile); if (engine.state.value.ready) { onSetupComplete(); onClose() }
                                        } })
                                    }
                                }
                            }
                        }
                    }
                }
        }
        val showRefresh = view.ready || error != null || view.message != null || view.busy || view.disk.pending.isNotEmpty()
        val showDone = view.ready || view.mode == "unavailable"
        if (showRefresh || showDone) DialogButtons {
            if (showRefresh) DialogButton("Refresh", enabled = !view.busy && !actionBusy, onClick = { action { engine.refresh(profile) } })
            if (showDone) DialogButton("Done", style = DialogButtonStyle.Primary, onClick = onClose)
        }
    }
    replacing?.let { setup ->
        DialogSurface(
            onDismissRequest = { replacing = null },
            title = "Replace previous installation?",
            message = "Restore ${setup.label}. Its previous installation will stop saving changes to this setup. Source sign-ins are not copied.",
        ) {
            DialogButtons {
                DialogButton("Cancel", onClick = { replacing = null })
                DialogButton("Restore setup", style = DialogButtonStyle.Primary, onClick = { replacing = null; action { engine.select(setup.label,setup,false,profile); if (engine.state.value.ready) { onSetupComplete(); onClose() } } })
            }
        }
    }
}

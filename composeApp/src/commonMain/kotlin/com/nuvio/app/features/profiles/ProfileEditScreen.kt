package com.nuvio.app.features.profiles

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.features.membership.CosmeticEntitlement
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.membership.ProfileBackgroundRepository
import com.nuvio.app.features.profilecopy.api.ProfileCopyCandidate
import com.nuvio.app.features.profilecopy.api.ProfileCopyChoices
import com.nuvio.app.features.profilecopy.api.ProfileCopyController
import com.nuvio.app.features.profilecopy.api.ProfileSettingsCopyAccess
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** What the upload row is currently telling the user. Kept next to the screen that renders it. */
private enum class UploadMessage(val resource: StringResource) {
    Uploaded(Res.string.profile_photo_uploaded),
    RequiresAccount(Res.string.profile_upload_requires_account),
    Unreadable(Res.string.profile_upload_unreadable),
    TooLarge(Res.string.profile_upload_too_large),
    Failed(Res.string.profile_upload_failed),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileEditScreen(
    profile: NuvioProfile? = null,
    /**
     * The profile whose session this editor was opened from, or null when opened from the "Who's
     * watching?" picker (nobody is inside a profile there). Drives the kids-flag lock and is passed
     * unchanged to the save, so the UI and the repository gate agree. Never the last-active profile.
     */
    editorActiveProfile: NuvioProfile?,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isNew = profile == null
    val scope = rememberCoroutineScope()
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    val currentProfile = remember(profile?.profileIndex, profileState.profiles, profile) {
        profile?.let { snapshot ->
            profileState.profiles.find { it.profileIndex == snapshot.profileIndex } ?: snapshot
        }
    }
    val fallbackColorHex = currentProfile?.avatarColorHex ?: PROFILE_COLORS.first()

    var name by rememberSaveable { mutableStateOf(currentProfile?.name ?: "") }
    var selectedAvatarId by rememberSaveable { mutableStateOf(currentProfile?.avatarId) }
    var avatarUrl by rememberSaveable { mutableStateOf(currentProfile?.avatarUrl.orEmpty()) }
    var selectedBackgroundId by rememberSaveable { mutableStateOf(currentProfile?.profileBackgroundId) }
    var selectedBackgroundUrl by rememberSaveable { mutableStateOf(currentProfile?.profileBackgroundUrl) }
    var usesPrimaryAddons by rememberSaveable { mutableStateOf(currentProfile?.usesPrimaryAddons ?: false) }
    var isKids by rememberSaveable { mutableStateOf(currentProfile?.isKids ?: false) }
    val canChangeKids = KidsProfilePolicy.canChangeKidsFlag(editorActiveProfile)
    // Judge the hint on the account as it would be saved, so it shows while a first kids profile is
    // being set up, not only after.
    val showNoPinHint = remember(profileState.profiles, currentProfile?.profileIndex, isKids) {
        val asSaved = profileState.profiles.map {
            if (it.profileIndex == currentProfile?.profileIndex) it.copy(isKids = isKids) else it
        } + listOfNotNull(NuvioProfile(isKids = true).takeIf { currentProfile == null && isKids })
        ProfileEditGatePolicy.noPinHint(asSaved)
    }
    var isSaving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var isUploading by remember { mutableStateOf(false) }
    var uploadMessage by remember { mutableStateOf<UploadMessage?>(null) }
    var customAvatarPreviewFailed by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<StringResource?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showPromoteConfirm by remember { mutableStateOf(false) }
    var promoteFailed by remember { mutableStateOf(false) }
    var showPinSetup by remember { mutableStateOf(false) }
    var showPinClear by remember { mutableStateOf(false) }
    // Copy Settings (NuvioTV Profile Options): the controller owns the copy; this screen only renders it.
    val copier = remember { ProfileSettingsCopyAccess.current() }
    val copyController = remember(copier) { copier?.let { ProfileCopyController(scope, it) } }
    val copyState = copyController?.state?.collectAsStateWithLifecycle()?.value
    val copyCandidates = remember(profileState.profiles) {
        profileState.profiles.map { ProfileCopyCandidate(it.profileIndex, it.name, it.profileIndex == PRIMARY_PROFILE_INDEX) }
    }
    var copySuccess by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(copyState?.copied) {
        copyState?.copied?.let {
            copySuccess = it
            copyController?.consumeSuccess()
        }
    }
    val memberAccess by remember {
        MemberAccessRepository.ensureStarted()
        MemberAccessRepository.access
    }.collectAsStateWithLifecycle()
    val backgroundCatalog by ProfileBackgroundRepository.catalog.collectAsStateWithLifecycle()
    val canChooseBackground = !isNew && memberAccess.entitlements.includes(CosmeticEntitlement.PROFILE_BACKGROUNDS)

    val avatars by AvatarRepository.avatars.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        AvatarRepository.refreshAvatars()
    }
    LaunchedEffect(canChooseBackground) {
        if (canChooseBackground) ProfileBackgroundRepository.preloadLandscapeImages()
    }
    LaunchedEffect(isNew, avatars, selectedAvatarId, avatarUrl) {
        if (isNew && avatarUrl.isBlank() && selectedAvatarId == null && avatars.isNotEmpty()) {
            selectedAvatarId = avatars.first().id
        }
    }

    val customAvatarUrl = remember(avatarUrl) { normalizedAvatarUrl(avatarUrl) }
    val avatarUrlIsInvalid = avatarUrl.isNotBlank() && customAvatarUrl == null
    val isUploadedAvatar = remember(avatarUrl) {
        AvatarUploadRepository.uploadedObjectPath(avatarUrl) != null
    }
    // Each new URL gets a fresh verdict; without this the last failure would stick to the next link.
    LaunchedEffect(customAvatarUrl) { customAvatarPreviewFailed = false }
    val selectedAvatarItem = remember(selectedAvatarId, avatars) {
        selectedAvatarId?.let { id -> avatars.find { it.id == id } }
    }
    val visibleAvatarItem = if (customAvatarUrl == null) selectedAvatarItem else null
    val previewAccent = remember(visibleAvatarItem, fallbackColorHex) {
        parseHexColor(visibleAvatarItem?.bgColor ?: fallbackColorHex)
    }

    NuvioScreen(modifier = modifier) {
        stickyHeader {
            NuvioScreenHeader(
                title = if (isNew) {
                    stringResource(Res.string.profile_edit_add_title)
                } else {
                    stringResource(Res.string.profile_edit_edit_title)
                },
                onBack = onBack,
            )
        }

        item {
            ProfileIdentityCard(
                name = name,
                isNew = isNew,
                profileIndex = currentProfile?.profileIndex,
                usesPrimaryAddons = usesPrimaryAddons,
                onNameChange = { name = it },
                onUsesPrimaryAddonsChange = { usesPrimaryAddons = it },
                isKids = isKids,
                canChangeKids = canChangeKids,
                showNoPinHint = showNoPinHint,
                onKidsChange = { isKids = it },
                selectedAvatar = visibleAvatarItem,
                customAvatarUrl = customAvatarUrl,
                accentColor = previewAccent,
                hasAvatarChoices = avatars.isNotEmpty(),
                onCustomAvatarFailed = { customAvatarPreviewFailed = true },
            )
        }

        item {
            NuvioSurfaceCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(Res.string.profile_upload_photo),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.profile_upload_photo_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NuvioPrimaryButton(
                        text = when {
                            isUploading -> stringResource(Res.string.profile_uploading_photo)
                            isUploadedAvatar -> stringResource(Res.string.profile_change_photo)
                            else -> stringResource(Res.string.profile_upload_photo)
                        },
                        enabled = !isUploading && !isSaving,
                        onClick = {
                            uploadMessage = null
                            pickAvatarImage { picked ->
                                if (picked == null) return@pickAvatarImage
                                isUploading = true
                                scope.launch {
                                    val previousUrl = avatarUrl
                                    when (
                                        val result = AvatarUploadRepository.uploadAvatar(
                                            profileIndex = currentProfile?.profileIndex
                                                ?: ProfileRepository.nextFreeProfileIndex(),
                                            picked = picked,
                                        )
                                    ) {
                                        is AvatarUploadResult.Success -> {
                                            avatarUrl = result.publicUrl
                                            selectedAvatarId = null
                                            uploadMessage = UploadMessage.Uploaded
                                            // The replaced object is ours and now unreferenced.
                                            AvatarUploadRepository.deleteUploadedAvatar(previousUrl)
                                        }
                                        AvatarUploadResult.RequiresAccount ->
                                            uploadMessage = UploadMessage.RequiresAccount
                                        AvatarUploadResult.Unreadable ->
                                            uploadMessage = UploadMessage.Unreadable
                                        AvatarUploadResult.TooLarge ->
                                            uploadMessage = UploadMessage.TooLarge
                                        AvatarUploadResult.Failed ->
                                            uploadMessage = UploadMessage.Failed
                                    }
                                    isUploading = false
                                }
                            }
                        },
                    )
                    uploadMessage?.let { message ->
                        Text(
                            text = stringResource(message.resource),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (message == UploadMessage.Uploaded) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
            }
        }

        item {
            NuvioSurfaceCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(Res.string.profile_custom_avatar_url),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.profile_custom_avatar_url_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NuvioInputField(
                        value = avatarUrl,
                        onValueChange = { value ->
                            avatarUrl = value
                            uploadMessage = null
                            if (value.isNotBlank()) {
                                selectedAvatarId = null
                            }
                        },
                        placeholder = stringResource(Res.string.profile_custom_avatar_url_placeholder),
                    )
                    if (avatarUrlIsInvalid) {
                        Text(
                            text = stringResource(Res.string.profile_avatar_url_invalid),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (customAvatarPreviewFailed) {
                        // A link that saves fine but never renders used to be indistinguishable from
                        // having set no avatar at all. Say so while the user can still fix it.
                        Text(
                            text = stringResource(Res.string.profile_avatar_url_unreachable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        if (canChooseBackground) {
            item {
                NuvioSurfaceCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = stringResource(Res.string.profile_choose_background),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(Res.string.profile_background_member_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ProfileBackgroundPicker(
                            backgrounds = backgroundCatalog,
                            selectedBackgroundId = selectedBackgroundId,
                            selectedBackgroundUrl = selectedBackgroundUrl,
                            customBackgroundUrl = currentProfile?.profileBackgroundUrl,
                            standardBackgroundColor = previewAccent,
                            onSelectionChange = { id, url ->
                                selectedBackgroundId = id
                                selectedBackgroundUrl = url
                            },
                        )
                    }
                }
            }
        }

        item {
            NuvioSurfaceCard {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = stringResource(Res.string.profile_choose_avatar),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = selectedAvatarItem?.displayName
                            ?: if (avatars.isEmpty()) {
                                stringResource(Res.string.profile_loading_avatars)
                            } else {
                                stringResource(Res.string.profile_select_avatar)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    AvatarPicker(
                        avatars = avatars,
                        selectedAvatarId = selectedAvatarId.takeIf { customAvatarUrl == null },
                        onAvatarSelected = { avatar ->
                            avatarUrl = ""
                            selectedAvatarId = avatar.id
                        },
                    )
                }
            }
        }

        if (!isNew) {
            item {
                NuvioSurfaceCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = stringResource(Res.string.profile_security),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (currentProfile?.pinEnabled == true) {
                                stringResource(Res.string.profile_security_pin_enabled)
                            } else {
                                stringResource(Res.string.profile_security_pin_disabled)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (currentProfile?.pinEnabled == true) {
                            NuvioPrimaryButton(
                                text = stringResource(Res.string.profile_remove_pin_lock),
                                onClick = { showPinClear = true },
                            )
                        } else {
                            NuvioPrimaryButton(
                                text = stringResource(Res.string.profile_set_pin_lock),
                                onClick = { showPinSetup = true },
                            )
                        }
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(8.dp))
            createError?.let { error ->
                Text(
                    text = stringResource(error),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
            NuvioPrimaryButton(
                text = if (isSaving) {
                    stringResource(Res.string.profile_saving)
                } else if (isNew) {
                    stringResource(Res.string.profile_create_profile)
                } else {
                    stringResource(Res.string.collections_editor_save_changes)
                },
                enabled = name.isNotBlank() && !avatarUrlIsInvalid && !isSaving,
                onClick = {
                    isSaving = true
                    saveFailed = false
                    createError = null
                    scope.launch {
                        val result = try {
                            val avatarColorHex = visibleAvatarItem?.bgColor ?: fallbackColorHex
                            if (isNew) {
                                ProfileRepository.createProfile(
                                    name = name,
                                    avatarColorHex = avatarColorHex,
                                    avatarId = if (customAvatarUrl == null) selectedAvatarId else null,
                                    avatarUrl = customAvatarUrl,
                                    usesPrimaryAddons = usesPrimaryAddons,
                                    isKids = isKids,
                                    editorActiveProfile = editorActiveProfile,
                                )
                            } else {
                                val updated = ProfileRepository.updateProfile(
                                    profileIndex = currentProfile!!.profileIndex,
                                    name = name,
                                    avatarColorHex = avatarColorHex,
                                    avatarId = if (customAvatarUrl == null) selectedAvatarId else null,
                                    avatarUrl = customAvatarUrl,
                                    profileBackgroundId = selectedBackgroundId,
                                    profileBackgroundUrl = selectedBackgroundUrl,
                                    usesPrimaryAddons = usesPrimaryAddons,
                                    isKids = isKids,
                                    editorActiveProfile = editorActiveProfile,
                                )
                                if (updated) ProfileCreationResult.Created else ProfileCreationResult.Failed
                            }
                        } finally {
                            isSaving = false
                        }
                        // Only leave on success. Closing regardless is what made a failed save look
                        // identical to a successful one and hid the edits being dropped.
                        when (result) {
                            ProfileCreationResult.Created -> onSaved()
                            ProfileCreationResult.Failed -> if (isNew) {
                                createError = Res.string.profile_create_failed
                            } else {
                                saveFailed = true
                            }
                            ProfileCreationResult.LimitReached -> createError = Res.string.profile_create_limit_reached
                            ProfileCreationResult.SignInRequired -> createError = Res.string.profile_create_sign_in_required
                        }
                    }
                },
            )
            if (saveFailed) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(Res.string.profile_save_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (!isNew && copyController != null && currentProfile != null &&
            ProfileCopyChoices.canOffer(currentProfile.profileIndex, copyCandidates)
        ) {
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        copySuccess = null
                        copyController.open(
                            ProfileCopyCandidate(currentProfile.profileIndex, currentProfile.name, currentProfile.profileIndex == PRIMARY_PROFILE_INDEX),
                            copyCandidates,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(Res.string.profile_copy_settings_label))
                }
                copySuccess?.let { (from, to) ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(Res.string.profile_copy_settings_success, from, to),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Index 1 is the anchor other profiles inherit from, so "primary" is a position rather than
        // a flag. Promoting swaps this profile with it; both keep their own data.
        if (!isNew && (currentProfile?.profileIndex ?: 0) > PRIMARY_PROFILE_INDEX) {
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { showPromoteConfirm = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(stringResource(Res.string.profile_make_primary))
                }
                if (promoteFailed) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(Res.string.profile_make_primary_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (!isNew && (currentProfile?.profileIndex ?: 0) > 1) {
            item {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(
                        text = stringResource(Res.string.profile_delete_title),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    NuvioStatusModal(
        title = stringResource(Res.string.profile_make_primary_title),
        message = stringResource(
            Res.string.profile_make_primary_confirm_message,
            currentProfile?.name.orEmpty(),
        ),
        isVisible = showPromoteConfirm,
        confirmText = stringResource(Res.string.action_switch),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            showPromoteConfirm = false
            val target = currentProfile?.profileIndex
            scope.launch {
                promoteFailed = target == null || !ProfileRepository.promoteToPrimary(target)
                if (!promoteFailed) onBack()
            }
        },
        onDismiss = { showPromoteConfirm = false },
    )

    NuvioStatusModal(
        title = stringResource(Res.string.profile_delete_title),
        message = stringResource(
            Res.string.profile_delete_confirm_message,
            currentProfile?.name.orEmpty(),
        ),
        isVisible = showDeleteConfirm,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            showDeleteConfirm = false
            scope.launch {
                currentProfile?.let { ProfileRepository.deleteProfile(it.profileIndex) }
                onBack()
            }
        },
        onDismiss = { showDeleteConfirm = false },
    )

    if (copyController != null && copyState?.isOpen == true) {
        ProfileCopySettingsSheet(
            state = copyState,
            onSelectSource = copyController::selectSource,
            onToggleApiKeys = copyController::toggleApiKeys,
            onConfirm = copyController::confirm,
            onDismiss = copyController::dismiss,
        )
    }

    if (showPinSetup && currentProfile != null) {
        PinSetupDialog(
            profileIndex = currentProfile.profileIndex,
            hasExistingPin = currentProfile.pinEnabled,
            onDone = {
                showPinSetup = false
            },
            onDismiss = { showPinSetup = false },
        )
    }

    if (showPinClear && currentProfile != null) {
        PinEntryDialog(
            profileName = stringResource(Res.string.profile_remove_pin_for, currentProfile.name),
            onVerify = { pin -> ProfileRepository.clearPin(currentProfile.profileIndex, pin) },
            onVerified = {
                showPinClear = false
            },
            onDismiss = {
                showPinClear = false
            },
        )
    }
}

@Composable
private fun ProfileIdentityCard(
    name: String,
    isNew: Boolean,
    profileIndex: Int?,
    usesPrimaryAddons: Boolean,
    onNameChange: (String) -> Unit,
    onUsesPrimaryAddonsChange: (Boolean) -> Unit,
    isKids: Boolean,
    canChangeKids: Boolean,
    showNoPinHint: Boolean,
    onKidsChange: (Boolean) -> Unit,
    selectedAvatar: AvatarCatalogItem?,
    customAvatarUrl: String?,
    accentColor: Color,
    hasAvatarChoices: Boolean,
    onCustomAvatarFailed: () -> Unit = {},
) {
    NuvioSurfaceCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(
                            if (selectedAvatar != null || customAvatarUrl != null) {
                                accentColor
                            } else {
                                accentColor.copy(alpha = 0.18f)
                            },
                        )
                        .border(
                            width = 2.dp,
                            color = if (selectedAvatar == null && customAvatarUrl == null) {
                                accentColor.copy(alpha = 0.35f)
                            } else {
                                Color.Transparent
                            },
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (customAvatarUrl != null) {
                        AsyncImage(
                            model = customAvatarUrl,
                            contentDescription = name,
                            modifier = Modifier.size(88.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop,
                            onState = { state ->
                                if (state is AsyncImagePainter.State.Error) onCustomAvatarFailed()
                            },
                        )
                    } else if (selectedAvatar != null) {
                        AsyncImage(
                            model = avatarImageUrl(selectedAvatar),
                            contentDescription = selectedAvatar.displayName,
                            modifier = Modifier.size(88.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    } else if (name.isNotBlank()) {
                        Text(
                            text = name.take(1).uppercase(),
                            style = MaterialTheme.typography.displayLarge,
                            color = accentColor,
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = name.ifBlank {
                            if (isNew) stringResource(Res.string.profile_new)
                            else stringResource(Res.string.profile_unnamed)
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = listOf(
                            if (isNew) {
                                stringResource(Res.string.profile_new)
                            } else {
                                profileIndex?.let { stringResource(Res.string.profile_label_number, it) }
                                    ?: stringResource(Res.string.profile_unnamed)
                            },
                            if (usesPrimaryAddons) {
                                stringResource(Res.string.profile_primary_addons_on)
                            } else {
                                stringResource(Res.string.profile_primary_addons_off)
                            },
                        ).joinToString("  |  "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = when {
                            customAvatarUrl != null -> stringResource(Res.string.profile_custom_avatar_selected)
                            selectedAvatar != null -> stringResource(
                                Res.string.profile_avatar_selected,
                                selectedAvatar.displayName,
                            )
                            hasAvatarChoices -> stringResource(Res.string.profile_choose_avatar_below)
                            else -> stringResource(Res.string.profile_avatar_options_pending)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            NuvioInputField(
                value = name,
                onValueChange = onNameChange,
                placeholder = stringResource(Res.string.profile_name_placeholder),
            )

            ProfileOptionRow(
                title = stringResource(Res.string.profile_use_primary_addons),
                description = stringResource(Res.string.profile_use_primary_addons_description),
                checked = usesPrimaryAddons,
                onCheckedChange = onUsesPrimaryAddonsChange,
            )

            ProfileOptionRow(
                title = stringResource(Res.string.profile_kids),
                description = stringResource(Res.string.profile_kids_description),
                checked = isKids,
                onCheckedChange = onKidsChange,
                enabled = canChangeKids,
                note = listOfNotNull(
                    if (canChangeKids) null else stringResource(Res.string.profile_kids_locked),
                    if (showNoPinHint) stringResource(Res.string.profile_kids_no_pin_hint) else null,
                ).joinToString("\n").ifEmpty { null },
            )
        }
    }
}


@Composable
private fun ProfileOptionRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    note: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
            ),
        )
    }
}

@Composable
fun PinSetupDialog(
    profileIndex: Int,
    hasExistingPin: Boolean,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    var step by remember { mutableStateOf(if (hasExistingPin) "current" else "new") }
    var currentPin by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    when (step) {
        "current" -> PinEntryDialog(
            profileName = stringResource(Res.string.profile_enter_current_pin),
            onVerify = { pin -> ProfileRepository.verifyPin(profileIndex, pin) },
            onVerified = { pin ->
                currentPin = pin
                step = "new"
            },
            onDismiss = onDismiss,
        )

        "new" -> PinEntryDialog(
            profileName = stringResource(Res.string.profile_enter_new_pin),
            onVerify = { pin ->
                ProfileRepository.setPin(
                    profileIndex = profileIndex,
                    pin = pin,
                    currentPin = currentPin.ifEmpty { null },
                ).also { result ->
                    // hasExistingPin came from the local pinEnabled flag, which is stale whenever
                    // sync_pull_profile_locks last failed. The server is the authority: if it says a
                    // PIN exists, go collect it rather than leaving the user to retry a call that
                    // can only be refused.
                    if (result.currentPinRequired) step = "current"
                }
            },
            onVerified = {
                onDone()
            },
            onDismiss = onDismiss,
        )
    }
}

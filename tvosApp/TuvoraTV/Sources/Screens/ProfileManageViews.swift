import SwiftUI
import TuvoraCore

// NuvioTV profile management (ui/screens/profile/ProfileSelectionScreen.kt): AddProfileCard, the
// Profile Options dialog, CreateProfileOverlay / EditProfileOverlay with the avatar picker
// (components/AvatarPickerGrid.kt), and the delete confirmation. Saves go through the shared
// ProfileRepository exactly as the phone's ProfileEditScreen does (createProfile / updateProfile, which
// apply locally for a signed-out or anonymous session instead of dropping the edit), and a failed save
// keeps the editor open with the phone's message rather than closing as if it had worked.
//
// "Copy Settings" (NuvioTV ProfileSettingsCopyDialogs.kt) is ProfileCopyDialog below: it copies through the
// shared ProfileSettingsCopier port (`sync_copy_profile_setup` in nuvio-backend, Apple TV's 'tvos' blob since
// 20261203120000); decisions, copy and the deadline live in tvosCore TvProfileCopy.
// Not ported: the member-only profile background tab (the inert membership subsystem).
// Colour: like NuvioTV and the phone, a profile's colour comes from the
// chosen avatar's background colour; neither offers a separate colour picker.

/// AddProfileCard (ProfileSelectionScreen.kt:1253-1381): a ringed disc with a drawn plus, "Add Profile".
struct AddProfileCard: View {
    let compact: Bool
    let focused: Bool
    let action: () -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        let ring = compact ? (focused ? dp(104) : dp(98)) : (focused ? dp(122) : dp(114))
        let plus = compact ? dp(22) : dp(26)
        Button(action: action) {
            VStack(spacing: 0) {
                ZStack {
                    Circle().fill(Color.white.opacity(focused ? 0.12 : 0.06))
                    Circle().stroke(colors.border.opacity(0.5), lineWidth: dp(1))
                    Circle().stroke(colors.focusRing.opacity(focused ? 1 : 0), lineWidth: focused ? dp(3) : dp(1))
                    Capsule().fill(focused ? Color.white : colors.textTertiary).frame(width: plus, height: dp(3))
                    Capsule().fill(focused ? Color.white : colors.textTertiary).frame(width: dp(3), height: plus)
                }
                .frame(width: ring, height: ring)
                .frame(width: compact ? PickerMetrics.compactAvatarContainer : PickerMetrics.avatarContainer,
                       height: compact ? PickerMetrics.compactAvatarContainer : PickerMetrics.avatarContainer)
                Spacer().frame(height: compact ? PickerMetrics.compactAvatarToName : PickerMetrics.avatarToName)
                Text("Add Profile")
                    .font(NuvioType.inter(compact ? 15 : 17, focused ? .semibold : .medium))
                    .foregroundStyle(focused ? colors.textPrimary : colors.textTertiary)
                    .lineLimit(1)
                Spacer().frame(height: PickerMetrics.nameToMeta + PickerMetrics.metaSlot * 1.6)
            }
            .padding(.horizontal, PickerMetrics.cardPadH)
            .padding(.vertical, PickerMetrics.cardPadV)
            .frame(width: compact ? PickerMetrics.compactCardWidth : PickerMetrics.cardWidth)
            .scaleEffect(focused ? 1.04 : 1)
            .animation(.timingCurve(0.2, 0, 0, 1, duration: 0.21), value: focused)
        }
        .buttonStyle(PlainNoChromeButtonStyle())
        .reportsFocus(focused)
    }
}

/// The dimmed layer every management overlay sits on (NuvioTV: black 85%).
private struct OverlayScrim<Content: View>: View {
    var opacity = 0.85
    let onDismiss: () -> Void
    @ViewBuilder var content: Content

    var body: some View {
        ZStack {
            Color.black.opacity(opacity).ignoresSafeArea()
            content
        }
        .onExitCommand(perform: onDismiss)
    }
}

/// "Profile Options" (NuvioDialog 360dp): Edit, Set / Change PIN, Remove PIN, Delete.
struct ProfileOptionsDialog: View {
    let profile: NuvioProfile
    let profileCount: Int
    let onChoose: (TvProfileOption) -> Void
    let onDismiss: () -> Void

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: onDismiss) {
            NuvioDialog(title: "Profile Options", subtitle: profile.name, width: dp(360)) {
                ForEach(TvProfileManagePolicy.shared.options(profileIndex: profile.profileIndex, pinEnabled: profile.pinEnabled,
                                                             profileCount: Int32(profileCount), canCopy: TvProfileCopy.shared.isAvailable()), id: \.self) { option in
                    SettingsDialogButton(title: TvProfileManagePolicy.shared.optionTitle(option: option),
                                         destructive: option == .delete, fullWidth: true) { onChoose(option) }
                }
            }
            .focusSection()
        }
    }
}

/// Profile-management PIN gate (shared ProfileEditGate via tvosCore TvProfileEditGate): pick which adult
/// unlocks management when several have a PIN. Menu / Back cancels without unlocking.
struct ProfileGuardianChooserDialog: View {
    let guardians: [NuvioProfile]
    let onChoose: (NuvioProfile) -> Void
    let onCancel: () -> Void

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: onCancel) {
            NuvioDialog(title: TvProfileEditGateHost.companion.CHOOSE_TITLE,
                        subtitle: TvProfileEditGateHost.companion.CHOOSE_MESSAGE, width: dp(420)) {
                ForEach(Array(guardians.enumerated()), id: \.element.profileIndex) { offset, guardian in
                    SettingsDialogButton(title: guardian.name, fullWidth: true, initialFocus: offset == 0) { onChoose(guardian) }
                }
                SettingsDialogButton(title: TvProfileEditGateHost.companion.CANCEL, fullWidth: true, action: onCancel)
            }
            .focusSection()
        }
    }
}

/// Signed out while a guardian PIN exists: the PIN can't be checked, so management stays locked. OK only —
/// Retry cannot help until the viewer signs in. Menu / Back closes it too.
struct ProfileGateSignInDialog: View {
    let onOK: () -> Void

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: onOK) {
            NuvioDialog(title: TvProfileEditGateHost.companion.SIGN_IN_TITLE,
                        subtitle: TvProfileEditGateHost.companion.SIGN_IN_MESSAGE, width: dp(420)) {
                SettingsDialogButton(title: TvProfileEditGateHost.companion.OK, primary: true, fullWidth: true,
                                     initialFocus: true, action: onOK)
            }
            .focusSection()
        }
    }
}

/// The gate's check errored or passed its 15 s deadline: management stays locked. Retry re-runs the same
/// check; Cancel (or Menu / Back) closes it. Never unlocks on its own.
struct ProfileGateFailedDialog: View {
    let retrying: Bool
    let onRetry: () -> Void
    let onCancel: () -> Void

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: onCancel) {
            NuvioDialog(title: TvProfileEditGateHost.companion.FAILED_TITLE,
                        subtitle: TvProfileEditGateHost.companion.FAILED_MESSAGE, width: dp(420)) {
                SettingsDialogButton(title: retrying ? "Checking…" : TvProfileEditGateHost.companion.RETRY,
                                     primary: true, fullWidth: true, initialFocus: true) { if !retrying { onRetry() } }
                SettingsDialogButton(title: TvProfileEditGateHost.companion.CANCEL, fullWidth: true, action: onCancel)
            }
            .focusSection()
        }
    }
}

/// Delete confirmation (NuvioDialog 420dp) with NuvioTV's copy.
struct ProfileDeleteDialog: View {
    let profile: NuvioProfile
    let onDismiss: () -> Void
    let onDelete: () -> Void

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: onDismiss) {
            NuvioDialog(title: "Delete Profile?",
                        subtitle: StoreCopy.deleteProfileSubtitle,
                        width: dp(420)) {
                SettingsDialogButton(title: "Delete Profile", destructive: true, fullWidth: true, action: onDelete)
                // tvOS never rests focus on an irreversible action: Cancel is the default.
                SettingsDialogButton(title: "Cancel", fullWidth: true, initialFocus: true, action: onDismiss)
            }
            .focusSection()
        }
    }
}

/// "Copy Settings to <profile>" (NuvioTV ProfileSettingsCopyDialogs.kt, NuvioDialog 560dp): pick the source
/// (primary preselected), choose whether missing API keys come along, read what stays unchanged, confirm.
/// A failure stays here with its message and the button becomes Retry; Cancel and Back are ignored while copying.
struct ProfileCopyDialog: View {
    let target: NuvioProfile
    let profiles: [NuvioProfile]
    let onDismiss: () -> Void
    let onCopied: (String) -> Void
    @Environment(\.nuvio) private var colors
    @State private var selected: Int32?
    @State private var copyApiKeys = false
    @State private var copying = false
    @State private var error: String?

    private var sources: [ProfileCopyCandidate] { TvProfileCopy.shared.sources(targetIndex: target.profileIndex, profiles: profiles) }

    var body: some View {
        OverlayScrim(opacity: 0.6, onDismiss: { if !copying { onDismiss() } }) {
            NuvioDialog(title: TvProfileCopy.shared.title(targetName: target.name),
                        subtitle: TvProfileCopy.shared.SUBTITLE,
                        width: dp(560)) {
                Text(ui: TvProfileCopy.shared.FROM).font(NuvioType.labelLarge).foregroundStyle(colors.textSecondary)
                ForEach(sources, id: \.profileId) { source in
                    SettingsDialogButton(title: TvProfileCopy.shared.sourceLabel(name: source.name, isPrimary: source.isPrimary),
                                         primary: source.profileId == selected, fullWidth: true,
                                         initialFocus: source.profileId == defaultSource) {
                        if !copying { selected = source.profileId; error = nil }
                    }
                }
                SettingsDialogButton(title: TvProfileCopy.shared.credentialsLabel(copyApiKeys: copyApiKeys),
                                     primary: copyApiKeys, fullWidth: true) {
                    if !copying { copyApiKeys.toggle() }
                }
                Text(ui: TvProfileCopy.shared.DETAILS).font(NuvioType.bodySmall).foregroundStyle(colors.textTertiary)
                if let error {
                    Text(ui: error).font(NuvioType.bodySmall).foregroundStyle(colors.error)
                }
                HStack(spacing: dp(12)) {
                    SettingsDialogButton(title: TvProfileCopy.shared.CANCEL, fullWidth: true) { if !copying { onDismiss() } }
                    SettingsDialogButton(title: copying ? TvProfileCopy.shared.COPYING
                                            : (error == nil ? TvProfileCopy.shared.ACTION : TvProfileCopy.shared.RETRY),
                                         primary: true, fullWidth: true, action: copy)
                }
            }
            .focusSection()
        }
        .onAppear { if selected == nil { selected = defaultSource } }
    }

    private var defaultSource: Int32? {
        TvProfileCopy.shared.defaultSourceIndex(targetIndex: target.profileIndex, profiles: profiles)?.int32Value
    }

    private func copy() {
        guard !copying, let source = selected else { return }
        let sourceName = sources.first { $0.profileId == source }?.name ?? ""
        copying = true
        error = nil
        smokeLog("SMOKE profile copy %d->%d", source, target.profileIndex)
        Task { @MainActor in
            // nil = the copy landed; a String = why not (shown beside Retry); a throw reads as "could not copy".
            let message: String?
            do {
                message = try await TvProfileCopy.shared.runProfileCopy(
                    sourceIndex: source, targetIndex: target.profileIndex, copyApiKeys: copyApiKeys,
                    deadlineMs: TvProfileCopy.shared.DEADLINE_MS)
            } catch {
                message = TvProfileCopy.shared.message(failure: .unavailable)
            }
            copying = false
            if let message {
                error = message
            } else {
                onCopied(TvProfileCopy.shared.success(sourceName: sourceName, targetName: target.name))
            }
        }
    }
}

/// CreateProfileOverlay / EditProfileOverlay: panel (BackgroundElevated, radius 20, ≤980dp) with the
/// title and Create / Save on top, the preview + name field on the left, and the avatar picker right.
struct ProfileEditorOverlay: View {
    /// nil creates a new profile.
    let profile: NuvioProfile?
    /// The profile whose session the editor was opened from; nil from the "Who's watching?" picker (the
    /// only place Apple TV opens it). Drives the kids lock and is passed unchanged to the save.
    let editorActiveProfile: NuvioProfile?
    let avatars: [AvatarCatalogItem]
    let onDismiss: () -> Void
    let onSaved: () -> Void
    @Environment(\.nuvio) private var colors
    @State private var name: String
    @State private var colorHex: String
    @State private var avatarId: String?
    @State private var isKids: Bool
    @State private var saving = false
    @State private var failure: String?
    /// The failure was a network or server error, so the primary button becomes Retry (DR-46).
    @State private var retryable = false
    @State private var focusedAvatarName: String?
    @State private var category = "all"
    @FocusState private var nameFocused: Bool

    private var policy: TvProfileManagePolicy { TvProfileManagePolicy.shared }

    init(profile: NuvioProfile?, editorActiveProfile: NuvioProfile?, avatars: [AvatarCatalogItem],
         onDismiss: @escaping () -> Void, onSaved: @escaping () -> Void) {
        self.profile = profile
        self.editorActiveProfile = editorActiveProfile
        self.avatars = avatars
        self.onDismiss = onDismiss
        self.onSaved = onSaved
        _name = State(initialValue: profile?.name ?? "")
        _colorHex = State(initialValue: profile?.avatarColorHex ?? TvProfileManagePolicy.shared.DEFAULT_COLOR_HEX)
        _avatarId = State(initialValue: profile?.avatarId)
        _isKids = State(initialValue: profile?.isKids ?? false)
    }

    private var isNew: Bool { profile == nil }
    private var avatarChanged: Bool { avatarId != profile?.avatarId }
    /// Shared KidsProfilePolicy (D52): from inside a kids profile's session nobody changes the marker.
    private var canChangeKids: Bool {
        KidsProfilePolicy.shared.canChangeKidsFlag(active: editorActiveProfile)
    }
    /// Shared ProfileEditGatePolicy.noPinHint, judged on the account as this save would leave it.
    private var showNoPinHint: Bool {
        TvProfileEditGateHost.companion.noPinHintAsSaved(
            profiles: ProfileRepository.shared.state.value.profiles,
            editingIndex: profile.map { KotlinInt(value: $0.profileIndex) }, isKids: isKids)
    }

    /// NuvioTV previewAvatarImageUrl: the picked avatar, else (unchanged) the profile's own image.
    private var previewURL: String? {
        if let avatarId, let item = avatars.first(where: { $0.id == avatarId }) { return ProfileModelsKt.avatarImageUrl(avatar: item) }
        if !avatarChanged, let profile { return ProfileModelsKt.profileAvatarImageUrl(profile: profile, avatar: nil) }
        return nil
    }

    var body: some View {
        OverlayScrim(onDismiss: onDismiss) {
            VStack(spacing: dp(20)) {
                header
                HStack(alignment: .top, spacing: dp(18)) {
                    preview.frame(width: dp(280))
                    Rectangle().fill(colors.border).frame(width: dp(1), height: dp(300))
                    avatarPane.frame(maxWidth: .infinity)
                }
            }
            .padding(dp(28))
            .frame(maxWidth: dp(980))
            .background(RoundedRectangle(cornerRadius: dp(20), style: .continuous).fill(colors.backgroundElevated))
            .overlay(RoundedRectangle(cornerRadius: dp(20), style: .continuous).stroke(colors.border, lineWidth: dp(1)))
            .padding(.horizontal, dp(40))
        }
        .onAppear { if isNew { DispatchQueue.main.async { nameFocused = true } } }
    }

    private var header: some View {
        HStack(alignment: .center) {
            if isNew {
                Text("Create Profile").font(NuvioType.inter(26, .bold)).foregroundStyle(.white)
            } else {
                VStack(alignment: .leading, spacing: dp(2)) {
                    Text("Edit Profile").font(NuvioType.inter(16, .semibold)).foregroundStyle(colors.textSecondary)
                    Text(profile?.name ?? "").font(NuvioType.inter(30, .black)).foregroundStyle(.white).lineLimit(1)
                }
            }
            Spacer()
            if let failure {
                Text(failure).font(NuvioType.bodySmall).foregroundStyle(Color(argb: 0xFFFF8E8E))
                    .multilineTextAlignment(.trailing).frame(maxWidth: dp(300), alignment: .trailing)
            }
            HStack(spacing: dp(12)) {
                OverlayButton(title: "Cancel", primary: false, enabled: !saving, action: onDismiss)
                OverlayButton(title: saving ? (isNew ? "Creating…" : "Saving…") : (retryable ? "Retry" : (isNew ? "Create" : "Save")),
                              primary: true, enabled: policy.canSave(name: name, isSaving: saving), action: save)
            }
        }
        .padding(.leading, dp(24))
        .focusSection()
    }

    private var preview: some View {
        VStack(spacing: dp(16)) {
            ProfileAvatarCircle(name: name.isEmpty ? "?" : name, colorHex: colorHex, imageURL: previewURL, size: dp(112))
            Text(name.isEmpty ? "Profile name" : name)
                .font(NuvioType.inter(22, .bold))
                .foregroundStyle(name.isEmpty ? colors.textSecondary : colors.textPrimary)
                .multilineTextAlignment(.center).lineLimit(2)
            // Native tvOS text entry (DESIGN-PARITY §2): the system keyboard, NuvioTV's placeholder.
            TextField("Profile name", text: $name)
                .font(NuvioType.bodyLarge)
                .autocorrectionDisabled()
                .focused($nameFocused)
                .reportsFocus(nameFocused)
                .onChange(of: name) { _, new in
                    let clamped = policy.clampName(name: new)
                    if clamped != new { name = clamped }
                }
            // Kids profile marker: the phone's switch row, as this editor's own toggle button.
            VStack(spacing: dp(6)) {
                OverlayButton(title: isKids ? "Kids profile: On" : "Kids profile: Off", primary: isKids,
                              enabled: canChangeKids && !saving) { isKids.toggle() }
                Text("No assistant on this profile. It doesn't filter what can be watched.")
                    .font(NuvioType.inter(12, .medium)).foregroundStyle(colors.textTertiary)
                    .multilineTextAlignment(.center)
                if !canChangeKids {
                    Text("Switch to an adult profile to change this.")
                        .font(NuvioType.inter(12, .medium)).foregroundStyle(colors.textTertiary)
                        .multilineTextAlignment(.center)
                }
                if showNoPinHint {
                    Text("Set a PIN on an adult profile so kids can't change this.")
                        .font(NuvioType.inter(12, .medium)).foregroundStyle(colors.textTertiary)
                        .multilineTextAlignment(.center)
                }
            }
        }
        .padding(.top, dp(12))
        .focusSection()
    }

    private var avatarPane: some View {
        VStack(spacing: dp(10)) {
            Text("Choose Avatar").font(NuvioType.inter(13, .medium)).foregroundStyle(colors.textSecondary)
            Text("Custom avatar URLs can be configured from the Tuvora web panel.")
                .font(NuvioType.inter(12, .medium)).foregroundStyle(colors.textTertiary)
            if avatars.isEmpty {
                Text("Choose Avatar").font(NuvioType.inter(15, .regular)).foregroundStyle(colors.textTertiary)
                    .frame(maxWidth: .infinity).frame(height: dp(160))
                    .background(RoundedRectangle(cornerRadius: dp(18)).fill(colors.backgroundCard))
                    .overlay(RoundedRectangle(cornerRadius: dp(18)).stroke(colors.border, lineWidth: dp(1)))
            } else {
                categoryTabs
                ScrollView(.vertical, showsIndicators: false) {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: dp(88)), spacing: dp(12))], spacing: dp(12)) {
                        ForEach(avatars.filter { policy.inCategory(avatarCategory: $0.category, selected: category) }, id: \.id) { item in
                            AvatarGridItem(item: item, selected: item.id == avatarId,
                                           onFocus: { focusedAvatarName = item.displayName }) { pick(item) }
                        }
                    }
                    // Room inside the clip for the 1.1× focus scale and the selection ring.
                    .padding(.horizontal, dp(8)).padding(.vertical, dp(8))
                }
                .frame(height: dp(200))
                .focusSection()
                Text(focusedAvatarName ?? "Focus an avatar to view its name")
                    .font(NuvioType.inter(18, .bold))
                    .foregroundStyle(focusedAvatarName != nil ? colors.textPrimary : colors.textTertiary)
                    .lineLimit(1)
            }
        }
    }

    private var categoryTabs: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: dp(8)) {
                ForEach(policy.avatarCategories(avatarCategories: avatars.map(\.category)), id: \.self) { key in
                    CategoryTab(label: policy.categoryLabel(category: key), selected: key == category) { category = key }
                }
            }
            .padding(.horizontal, dp(8)).padding(.vertical, dp(4))
        }
        .focusSection()
    }

    private func pick(_ item: AvatarCatalogItem) {
        let fallback = profile?.avatarColorHex ?? policy.DEFAULT_COLOR_HEX
        let result = policy.toggleAvatar(selectedId: avatarId, tappedId: item.id, tappedBgColor: item.bgColor,
                                         currentColorHex: colorHex, fallbackColorHex: fallback)
        avatarId = result.first as String?
        colorHex = (result.second as String?) ?? fallback
    }

    private func save() {
        guard policy.canSave(name: name, isSaving: saving) else { return }
        saving = true
        failure = nil
        retryable = false
        Task {
            let saved: Bool
            // A create can say why it was refused (shared ProfileCreationResult, as the phone's ProfileEditScreen).
            var createFailure = "Couldn't create the profile. Check your connection, then select Retry."
            var createRetryable = true
            if let profile {
                saved = (try? await ProfileRepository.shared.updateProfile(
                    profileIndex: profile.profileIndex, name: name, avatarColorHex: colorHex, avatarId: avatarId,
                    // A new catalog pick replaces a custom URL; otherwise the profile keeps its own.
                    avatarUrl: avatarChanged ? nil : profile.avatarUrl,
                    // Carry what this editor doesn't show, so saving never clears it.
                    profileBackgroundId: profile.profileBackgroundId, profileBackgroundUrl: profile.profileBackgroundUrl,
                    usesPrimaryAddons: profile.usesPrimaryAddons, isKids: KotlinBoolean(value: isKids),
                    editorActiveProfile: editorActiveProfile))?.boolValue ?? false
            } else {
                let result = try? await ProfileRepository.shared.createProfile(
                    name: name, avatarColorHex: colorHex, avatarId: avatarId, avatarUrl: nil, usesPrimaryAddons: false, isKids: isKids,
                    editorActiveProfile: editorActiveProfile)
                saved = result == .created
                if result == .limitReached {
                    createFailure = "All profile slots are in use. Remove a profile before creating another."
                    createRetryable = false
                } else if result == .signInRequired {
                    createFailure = "Sign in to create a profile."
                    createRetryable = false
                }
            }
            saving = false
            smokeLog("SMOKE profile save new=%d ok=%d", isNew, saved)
            if saved {
                onSaved()
            } else {
                failure = isNew ? createFailure : "Couldn't save your changes. Check your connection, then select Retry."
                retryable = isNew ? createRetryable : true
            }
        }
    }
}

/// OverlayButton (ProfileSelectionScreen.kt:2547-2634): radius 12, min height 48, 15sp SemiBold;
/// primary = Secondary (focused SecondaryVariant), secondary = white 6% (focused FocusBackground);
/// focused 2dp FocusRing.
private struct OverlayButton: View {
    let title: String
    let primary: Bool
    var enabled = true
    let action: () -> Void
    @Environment(\.nuvio) private var colors
    @FocusState private var focused: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(12), style: .continuous)
        Button(action: action) {
            Text(ui: title).font(NuvioType.inter(15, .semibold)).lineLimit(1)
                .foregroundStyle(textColor)
                .padding(.horizontal, dp(28)).padding(.vertical, dp(12))
                .frame(minHeight: dp(48))
                .background(shape.fill(fill))
                .overlay(shape.stroke(stroke, lineWidth: focused ? dp(2) : dp(1)))
                .animation(.easeInOut(duration: 0.12), value: focused)
        }
        .buttonStyle(PlainNoChromeButtonStyle())
        .focused($focused)
        .disabled(!enabled)
        .reportsFocus(focused)
    }

    private var fill: Color {
        if !enabled { return Color.white.opacity(0.04) }
        if primary { return focused ? colors.secondaryVariant : colors.secondary }
        return focused ? colors.focusBackground : Color.white.opacity(0.06)
    }
    private var stroke: Color {
        if !enabled { return colors.border }
        if focused { return colors.focusRing }
        return primary ? colors.secondary : colors.border
    }
    private var textColor: Color {
        if !enabled { return colors.textSecondary }
        if primary { return colors.onSecondary }
        return colors.textPrimary
    }
}

/// AvatarPickerGrid CategoryTab: radius 20 pill, 13sp; selected Secondary 22% + Secondary hairline.
private struct CategoryTab: View {
    let label: String
    let selected: Bool
    let action: () -> Void
    @Environment(\.nuvio) private var colors
    @FocusState private var focused: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: dp(20), style: .continuous)
        Button(action: action) {
            Text(ui: label).font(NuvioType.inter(13, selected ? .semibold : .medium))
                .foregroundStyle(selected || focused ? Color.white : colors.textSecondary)
                .padding(.horizontal, dp(18)).padding(.vertical, dp(8))
                .background(shape.fill(focused ? colors.focusBackground : selected ? colors.secondary.opacity(0.22) : Color.white.opacity(0.06)))
                .overlay(shape.stroke(focused ? colors.focusRing : selected ? colors.secondary : colors.border, lineWidth: focused ? dp(2) : dp(1)))
        }
        .buttonStyle(PlainNoChromeButtonStyle())
        .focused($focused)
        .reportsFocus(focused)
    }
}

/// AvatarGridItem: an 80dp disc on the avatar's colour, scale 1.1 on focus, 3dp ring when selected.
private struct AvatarGridItem: View {
    let item: AvatarCatalogItem
    let selected: Bool
    let onFocus: () -> Void
    let action: () -> Void
    @Environment(\.nuvio) private var colors
    @FocusState private var focused: Bool

    var body: some View {
        Button(action: action) {
            ProfileAvatarCircle(name: item.displayName, colorHex: item.bgColor ?? TvProfileManagePolicy.shared.DEFAULT_COLOR_HEX,
                                imageURL: ProfileModelsKt.avatarImageUrl(avatar: item), size: dp(80))
                .overlay(Circle().stroke(selected || focused ? colors.focusRing : .clear, lineWidth: selected ? dp(3) : dp(2)))
                .scaleEffect(focused ? 1.1 : 1)
                .animation(.easeInOut(duration: 0.15), value: focused)
                .frame(width: dp(88), height: dp(88))
        }
        .buttonStyle(PlainNoChromeButtonStyle())
        .focused($focused)
        .reportsFocus(focused)
        .onChange(of: focused) { _, f in if f { onFocus() } }
    }
}

/// The action toast (ProfileSelectionScreen.kt:604-633): black 78% pill, white 14% hairline, 15sp.
struct ProfileToast: View {
    let text: String
    var body: some View {
        Text(ui: text).font(NuvioType.inter(15, .medium)).foregroundStyle(.white)
            .padding(.horizontal, dp(24)).padding(.vertical, dp(14))
            .background(Capsule().fill(Color.black.opacity(0.78)))
            .overlay(Capsule().stroke(Color.white.opacity(0.14), lineWidth: dp(1)))
            .padding(.bottom, NuvioSafeArea.bottom(dp(34)))   // inside the system safe area (DR-30)
    }
}

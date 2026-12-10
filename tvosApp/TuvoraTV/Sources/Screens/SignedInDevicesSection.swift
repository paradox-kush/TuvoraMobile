import SwiftUI
import TuvoraCore

/// Settings › Account › Signed-in devices. The list, its deadline, the confirm and the revoke are shared
/// (TvSignedInDevices → features/devices SignedInDevicesController); this file only draws them with existing
/// components: SettingsGroupCard (D2), SettingsActionRow (D3, one action per row: choosing it signs that device out),
/// NuvioDialog with Cancel focused (E2: signing a device out cannot be undone, DR-23), NuvioStateMessage + Retry (F5).
@MainActor
final class SignedInDevicesModel: ObservableObject {
    @Published var view: TvSignedInDevicesView?

    func observe() async {
        for await value in TvSignedInDevices.shared.view { view = value }
    }
}

struct SignedInDevicesGroup: View {
    @StateObject private var model = SignedInDevicesModel()
    @EnvironmentObject private var dialogs: SettingsDialogs
    @Environment(\.nuvio) private var colors

    var body: some View {
        SettingsGroupCard(title: "Signed-in devices") {
            VStack(alignment: .leading, spacing: dp(6)) {
                switch model.view?.phase {
                case TvSignedInDevicesView.companion.LOADED:
                    ForEach(model.view?.rows ?? [], id: \.sessionId) { row in
                        SettingsActionRow(title: row.name, subtitle: row.detail, value: row.actionLabel,
                                          showChevron: false, valueColor: Color(argb: 0xFFF44336)) {
                            choose(row)
                        }
                        .accessibilityIdentifier("settings.signedInDevice.\(row.isCurrent ? "current" : row.sessionId)")
                    }
                case TvSignedInDevicesView.companion.FAILED:
                    // F5: says what failed; Retry is the way forward and takes focus.
                    NuvioStateMessage(title: model.view?.title ?? "", message: model.view?.message ?? "",
                                      retry: { TvSignedInDevices.shared.load() }, retryTakesFocus: true)
                case TvSignedInDevicesView.companion.EMPTY:
                    Text(ui: model.view?.message ?? "")
                        .font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary)
                default:
                    Text("Loading…").font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary)
                }
            }
        }
        // One load per appearance of the Account page; Retry and a sign-out re-ask. No timer.
        .task {
            TvSignedInDevices.shared.load()
            await model.observe()
        }
        // The server said the chosen device is this one: Account's own sign-out takes over.
        .onChange(of: model.view?.signOutRequested ?? false) { _, requested in
            guard requested else { return }
            TvSignedInDevices.shared.signOutHandled()
            dialogs.push(.signOut)
        }
    }

    private func choose(_ row: TvSignedInDeviceRow) {
        if row.isCurrent {
            // This device: exactly Account's Sign out (its own confirm), never a remote revoke.
            dialogs.push(.signOut)
            return
        }
        TvSignedInDevices.shared.select(sessionId: row.sessionId)
        dialogs.push(.custom(AnyView(SignedInDeviceConfirmDialog(model: model, dialogs: dialogs))))
    }
}

/// E2 over Account: "Sign out <name>?", Cancel first and focused, the destructive verb second. A failure keeps the
/// dialog open with its message (E1 failed state); success closes it and the list re-loads.
private struct SignedInDeviceConfirmDialog: View {
    @ObservedObject var model: SignedInDevicesModel
    let dialogs: SettingsDialogs
    @Environment(\.nuvio) private var colors
    @State private var wasOpen = false

    var body: some View {
        let confirm = model.view?.confirm
        NuvioDialog(title: confirm?.title ?? "", subtitle: confirm?.message) {
            if let error = confirm?.error {
                Text(ui: error).font(NuvioType.bodyMedium).foregroundStyle(Color(argb: 0xFFF44336))
            }
            HStack(spacing: dp(8)) {
                Spacer()
                SettingsDialogButton(title: confirm?.cancelLabel ?? "Cancel", initialFocus: true) {
                    guard confirm?.busy != true else { return }
                    TvSignedInDevices.shared.cancel()
                }
                SettingsDialogButton(title: confirm?.busy == true ? "Signing out…" : (confirm?.confirmLabel ?? "Sign out"),
                                     destructive: true) {
                    guard confirm?.busy != true else { return }
                    TvSignedInDevices.shared.confirm()
                }
            }
        }
        .onExitCommand {
            // Menu cancels (never confirms); while the revoke is in flight it waits. Handled here, so the stack's
            // own Menu pop does not also run.
            guard let confirm else { dialogs.pop(); return }
            guard !confirm.busy else { return }
            TvSignedInDevices.shared.cancel()
        }
        .onAppear { wasOpen = confirm != nil }
        // The shared state opens the confirm a moment after the row is chosen; it closes on Cancel or success.
        .onChange(of: confirm == nil) { _, closed in
            if closed { if wasOpen { dialogs.pop() } } else { wasOpen = true }
        }
        .onDisappear {
            // Popped from outside (the stack's own Menu handling): leave nothing pending in the shared state.
            if model.view?.confirm != nil, model.view?.confirm?.busy != true { TvSignedInDevices.shared.cancel() }
        }
    }
}

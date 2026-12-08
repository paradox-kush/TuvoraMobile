import SwiftUI
import TuvoraCore

/// What the Ask views draw: `TvAsk.ui` (the shared controller projected by the tested `TvAskProjection`) and the
/// pending QR link. No decisions here — the views draw the frame and send `TvAskAction`s back.
@MainActor
final class AskModel: ObservableObject {
    @Published private(set) var ui: TvAskUi = TvAsk.shared.ui.value
    @Published private(set) var qrLink: String?

    func observe() async {
        await withTaskGroup(of: Void.self) { group in
            group.addTask { @MainActor in for await next in TvAsk.shared.ui { self.ui = next } }
            group.addTask { @MainActor in for await next in TvAsk.shared.qrLink { self.qrLink = next } }
        }
    }

    func perform(_ action: TvAskAction) { TvAsk.shared.perform(action: action) }
}

/// The Ask panel (kit K3, TV column): over the screen on the right, 40% of the width, or full screen. Header "Ask"
/// with More (no Close: Menu/Back closes, one step a press — `TvAskBackPolicy`). Nothing in it leaves by itself.
struct AskPanel: View {
    let dismiss: () -> Void
    /// A pick in an answer: the shell opens that title's details once the panel has gone.
    var openTitle: (OpenTitle) -> Void = { _ in }
    /// "Sign in to Tuvora" (the account gate, or the mid-chat card): the panel has gone; the shell opens Settings.
    var openSignIn: () -> Void = {}
    @StateObject private var model = AskModel()
    @State private var fullScreen = false
    @State private var moreOpen = false
    @Environment(\.nuvio) private var colors

    var body: some View {
        GeometryReader { geo in
            HStack(spacing: 0) {
                // The screen behind stays visible and dimmed; it is not a focus target.
                if !fullScreen { Color.black.opacity(0.45).frame(maxWidth: .infinity).allowsHitTesting(false) }
                panel
                    .frame(width: fullScreen ? geo.size.width : geo.size.width * 0.4)
                    .background(colors.panel)
            }
        }
        .ignoresSafeArea()
        .overlay { overlays }
        .task { await model.observe() }
        .task {
            for await _ in TvAsk.shared.signInRequests {
                dismiss()
                openSignIn()
            }
        }
        .onAppear { TvAsk.shared.open() }
        .onExitCommand { back() }
        .animation(NuvioTokens.Motion.fast, value: fullScreen)
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            header
            if let plan = model.ui.planLine { planLine(plan) }
            AskScreenView(ui: model.ui, perform: model.perform, openTitle: pick)
                .frame(maxHeight: .infinity, alignment: .top)
        }
        .padding(.horizontal, dp(28)).padding(.vertical, dp(24))
    }

    private var header: some View {
        HStack {
            Text(ui: TvAskCopy.shared.PANEL_TITLE).font(NuvioType.headlineSmall).foregroundStyle(colors.textPrimary)
            Spacer()
            if !model.ui.more.isEmpty {
                SettingsDialogButton(title: TvAskCopy.shared.MORE) { moreOpen = true }
                    .accessibilityIdentifier("ask.more")
            }
        }
    }

    private func planLine(_ text: String) -> some View {
        HStack(spacing: dp(8)) {
            Text(ui: text).font(NuvioType.labelMedium).foregroundStyle(colors.textSecondary)
            if let manage = model.ui.manageUsage { AskButton(button: manage, perform: model.perform) }
        }
    }

    @ViewBuilder
    private var overlays: some View {
        if let link = model.qrLink {
            dimmed { QrHandOffDialog(url: link, instruction: TvAskCopy.shared.QR_LINK_INSTRUCTION) { TvAsk.shared.closeQr() } }
        } else if moreOpen {
            dimmed {
                NuvioDialog(title: TvAskCopy.shared.MORE, width: dp(420)) {
                    ForEach(Array(model.ui.more.enumerated()), id: \.offset) { i, button in
                        SettingsDialogButton(title: button.label, fullWidth: true, initialFocus: i == 0) {
                            moreOpen = false
                            model.perform(button.action)
                        }
                    }
                    SettingsDialogButton(title: fullScreen ? TvAskCopy.shared.NARROW : TvAskCopy.shared.WIDEN, fullWidth: true) {
                        moreOpen = false
                        fullScreen.toggle()
                    }
                }
                .onExitCommand { moreOpen = false }
            }
        }
    }

    private func dimmed<C: View>(@ViewBuilder _ content: () -> C) -> some View {
        ZStack { colors.overlay.ignoresSafeArea(); content() }
    }

    /// A pick closes Ask (it covers the screen), then the shell opens the title's details.
    private func pick(_ target: OpenTitle) {
        TvAsk.shared.close()
        openTitle(target)
    }

    /// Menu/Back: the QR or More first, then the panel's own step (`TvAsk.back`); the last step closes the panel.
    private func back() {
        if moreOpen { moreOpen = false; return }
        let step = TvAsk.shared.back(qrOpen: model.qrLink != nil)
        if step == .closePanel { dismiss() }
    }
}

/// One screen of the panel, by `TvAskUi.screen`.
struct AskScreenView: View {
    let ui: TvAskUi
    let perform: (TvAskAction) -> Void
    var openTitle: (OpenTitle) -> Void = { _ in }

    var body: some View {
        switch ui.screen {
        case .checking:
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        case .pairing:
            AskPairingView()
        case .needsAccount, .intro, .planNotice, .connectFailed, .expired:
            if let sheet = ui.sheet { AskSheetView(sheet: sheet, perform: perform) }
        case .chat:
            AskChatView(ui: ui, perform: perform, openTitle: openTitle)
        case .recentChats:
            if let recent = ui.recent { AskRecentView(recent: recent, perform: perform) }
        case .settings:
            if let settings = ui.settings { AskSettingsView(settings: settings, perform: perform) }
        case .confirmDeleteChats, .confirmDisconnect:
            // DR-48: the plain confirm, the safe choice first and focused.
            if let sheet = ui.sheet { AskSheetView(sheet: sheet, perform: perform) }
        }
    }
}

/// A `TvAskButton` drawn with the house dialog button. Focus lands on `focusFirst` when the group appears.
struct AskButton: View {
    let button: TvAskButton
    let perform: (TvAskAction) -> Void
    var fullWidth = false

    var body: some View {
        SettingsDialogButton(
            title: button.label,
            primary: button.style == .primary,
            destructive: button.style == .destructive,
            fullWidth: fullWidth,
            initialFocus: button.focusFirst
        ) { perform(button.action) }
        .disabled(!button.enabled)
        .opacity(button.enabled ? 1 : 0.4)
    }
}

/// A row of buttons (card actions side by side; three or more, such as chips, stacked for the narrow panel).
/// Not ViewThatFits: it builds both layouts, and a hidden copy's `initialFocus` could take focus.
struct AskButtonRow: View {
    let buttons: [TvAskButton]
    let perform: (TvAskAction) -> Void

    var body: some View {
        if buttons.count <= 2 {
            HStack(spacing: dp(8)) { ForEach(Array(buttons.enumerated()), id: \.offset) { AskButton(button: $1, perform: perform) } }
        } else {
            VStack(alignment: .leading, spacing: dp(8)) { ForEach(Array(buttons.enumerated()), id: \.offset) { AskButton(button: $1, perform: perform) } }
        }
    }
}

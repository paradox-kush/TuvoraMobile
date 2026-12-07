import SwiftUI
import TuvoraCore

/// The chat: greeting or thread, the data-use notice, the latched notice line, then the composer. Messages and cards
/// are read-only rows — only their buttons take focus (K3). New content scrolls the thread to the newest row.
struct AskChatView: View {
    let ui: TvAskUi
    let perform: (TvAskAction) -> Void
    /// A pick in an answer: closes Ask and opens that title's details (the shell navigates).
    var openTitle: (OpenTitle) -> Void = { _ in }
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            ScrollViewReader { reader in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: dp(12)) {
                        if let notice = ui.dataNotice { AskNoticeCard(sheet: notice, perform: perform) }
                        if let greeting = ui.greeting {
                            Text(ui: greeting).font(NuvioType.titleLarge).foregroundStyle(colors.textPrimary)
                            if let sub = ui.greetingSub { Text(ui: sub).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary) }
                        }
                        ForEach(ui.rows, id: \.key) { row in AskRowView(row: row, perform: perform, openTitle: openTitle).id(row.key) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .scrollClipDisabled()
                .onChange(of: ui.rows.last?.key, initial: true) { _, key in
                    guard let key else { return }
                    withAnimation(NuvioTokens.Motion.fast) { reader.scrollTo(key, anchor: .bottom) }
                }
            }
            // DR-12/DR-50: "Deleted." stays until the person acts; OK clears it. Never a fading toast.
            if let notice = ui.notice {
                HStack(spacing: dp(10)) {
                    Text(ui: notice).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary)
                    SettingsDialogButton(title: TvAskCopy.shared.OK) { TvAsk.shared.dismissNotice() }
                }
            }
            AskComposer(draft: ui.draft, enabled: ui.composerEnabled)
        }
        // Re-project once when an Undo runs out (one wait to the deadline, no ticking clock).
        .task(id: ui.nextChangeAtMs?.int64Value) {
            guard let at = ui.nextChangeAtMs?.int64Value else { return }
            let wait = at - Int64(Date().timeIntervalSince1970 * 1000)
            if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000) }
            if !Task.isCancelled { TvAsk.shared.tick() }
        }
    }
}

/// The composer (K3 TV order: mic · field · Use your phone · More). On Apple TV the field comes first and alone:
/// dictation is the system keyboard's own microphone (no Speech framework on tvOS), "Use your phone" has no relay
/// yet, and More lives in the header. Both gaps are named in the hand-over.
struct AskComposer: View {
    let draft: String
    let enabled: Bool
    @State private var text = ""
    @Environment(\.nuvio) private var colors

    var body: some View {
        TextField(L(TvAskCopy.shared.COMPOSER_PLACEHOLDER), text: $text)
            .autocorrectionDisabled()
            .submitLabel(.send)
            .onSubmit {
                TvAsk.shared.draftChanged(text: text)
                TvAsk.shared.sendDraft()
            }
            .disabled(!enabled)
            .accessibilityIdentifier("ask.composer")
            .onChange(of: draft, initial: true) { _, next in if next != text { text = next } }
            .onChange(of: text) { _, next in if next != draft { TvAsk.shared.draftChanged(text: next) } }
    }
}

/// One thread row. Read-only text never takes focus; only `TvAskButton`s, and picks that open a title, do.
struct AskRowView: View {
    let row: TvAskRow
    let perform: (TvAskAction) -> Void
    var openTitle: (OpenTitle) -> Void = { _ in }
    @Environment(\.nuvio) private var colors

    var body: some View {
        switch onEnum(of: row) {
        case .userMessage(let m):
            HStack {
                Spacer(minLength: dp(40))
                Text(ui: m.text).font(NuvioType.bodyMedium).foregroundStyle(colors.textPrimary)
                    .padding(.horizontal, dp(14)).padding(.vertical, dp(10))
                    .background(RoundedRectangle(cornerRadius: dp(12)).fill(colors.backgroundCard))
            }
        case .words(let w):
            VStack(alignment: .leading, spacing: dp(4)) {
                if let title = w.title { Text(ui: title).font(NuvioType.titleSmall).foregroundStyle(colors.textPrimary) }
                Text(ui: w.text).font(w.quiet ? NuvioType.bodySmall : NuvioType.bodyMedium)
                    .foregroundStyle(w.quiet ? colors.textSecondary : colors.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        case .posters(let p):
            VStack(alignment: .leading, spacing: dp(8)) {
                if let title = p.title { Text(ui: title).font(NuvioType.titleSmall).foregroundStyle(colors.textPrimary) }
                ScrollView(.horizontal) {
                    HStack(spacing: dp(8)) {
                        ForEach(Array(p.items.enumerated()), id: \.offset) { _, poster in
                            // A pick with a known page is a button; one without stays a plain picture (`TvAskPoster.opens`).
                            if let target = poster.opens {
                                AskPickButton(poster: poster) { openTitle(target) }
                            } else {
                                AskPosterTile(poster: poster)
                            }
                        }
                    }
                }
                .scrollClipDisabled()
                .focusSection()
            }
        case .lines(let l):
            VStack(alignment: .leading, spacing: dp(6)) {
                if let title = l.title { Text(ui: title).font(NuvioType.titleSmall).foregroundStyle(colors.textPrimary) }
                ForEach(Array(l.lines.enumerated()), id: \.offset) { _, line in
                    HStack(alignment: .firstTextBaseline) {
                        VStack(alignment: .leading, spacing: dp(2)) {
                            Text(ui: line.primary).font(NuvioType.bodyMedium).foregroundStyle(colors.textPrimary)
                            if let s = line.secondary { Text(ui: s).font(NuvioType.labelSmall).foregroundStyle(colors.textSecondary) }
                        }
                        Spacer(minLength: dp(8))
                        if let t = line.trailing { Text(ui: t).font(NuvioType.labelMedium).foregroundStyle(colors.textTertiary) }
                    }
                }
                if let more = l.more { Text(ui: more).font(NuvioType.labelMedium).foregroundStyle(colors.textTertiary) }
                if l.modelWords { Text(ui: TvAskCopy.shared.IN_ASSISTANTS_WORDS).font(NuvioType.labelSmall).foregroundStyle(colors.textTertiary) }
            }
        case .progress(let p):
            HStack(spacing: dp(12)) {
                AskPosterTile(poster: TvAskPoster(name: p.name, posterUrl: p.posterUrl, opens: nil), width: dp(56))
                VStack(alignment: .leading, spacing: dp(4)) {
                    Text(ui: p.name).font(NuvioType.titleSmall).foregroundStyle(colors.textPrimary)
                    if let line = p.line { Text(ui: line).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary) }
                    if let percent = p.percent?.intValue {
                        ProgressView(value: Double(percent), total: 100).tint(colors.focusRing)
                    }
                    if let left = p.left { Text(ui: left).font(NuvioType.labelSmall).foregroundStyle(colors.textTertiary) }
                }
            }
        case .working(let w):
            VStack(alignment: .leading, spacing: dp(6)) {
                HStack(spacing: dp(10)) {
                    ProgressView().scaleEffect(0.6)
                    Text(ui: w.line).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary)
                    Spacer()
                    AskButton(button: w.stop, perform: perform)
                }
                ForEach(Array(w.steps.enumerated()), id: \.offset) { _, step in
                    Text(ui: "✓ \(step)").font(NuvioType.labelSmall).foregroundStyle(colors.textTertiary)
                }
            }
        case .card(let c):
            AskCardView(card: c, perform: perform)
        case .buttons(let b):
            VStack(alignment: .leading, spacing: dp(6)) {
                if let title = b.title { Text(ui: title).font(NuvioType.labelMedium).foregroundStyle(colors.textTertiary) }
                AskButtonRow(buttons: b.buttons, perform: perform)
            }
        }
    }
}

/// A preview, failure, question or settled card (K3 preview card: caption, summary, the real tiles, warnings,
/// footnote, buttons; Saving… / Putting it back… as a spinner line).
struct AskCardView: View {
    let card: TvAskRowCard
    let perform: (TvAskAction) -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(8)) {
            HStack(spacing: dp(8)) {
                if card.warning { Image("md_info").renderingMode(.template).resizable().frame(width: dp(16), height: dp(16)).foregroundStyle(colors.warning) }
                Text(ui: card.title).font(card.quiet ? NuvioType.bodyMedium : NuvioType.titleMedium)
                    .foregroundStyle(card.quiet ? colors.textSecondary : colors.textPrimary)
            }
            if let body = card.body {
                Text(ui: body).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary).fixedSize(horizontal: false, vertical: true)
            }
            if !card.tiles.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: dp(8)) { ForEach(Array(card.tiles.enumerated()), id: \.offset) { AskPosterTile(poster: $1) } }
                }
                .scrollClipDisabled()
            }
            ForEach(Array(card.warnings.enumerated()), id: \.offset) { _, w in
                Text(ui: "⚠︎ \(w)").font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary)
            }
            if let status = card.status {
                Text(ui: status).font(NuvioType.labelLarge).foregroundStyle(card.positive ? colors.success : colors.textSecondary)
            }
            if let busy = card.busy {
                HStack(spacing: dp(8)) {
                    ProgressView().scaleEffect(0.6)
                    Text(ui: busy).font(NuvioType.bodyMedium).foregroundStyle(colors.textPrimary)
                }
            }
            ForEach(Array(card.notes.enumerated()), id: \.offset) { _, note in
                Text(ui: note).font(NuvioType.labelMedium).foregroundStyle(colors.textTertiary).fixedSize(horizontal: false, vertical: true)
            }
            if !card.buttons.isEmpty { AskButtonRow(buttons: card.buttons, perform: perform).padding(.top, dp(4)) }
        }
        .padding(dp(14))
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: dp(14)).fill(card.quiet ? colors.surface : colors.backgroundCard))
    }
}

struct AskPosterTile: View {
    let poster: TvAskPoster
    var width: CGFloat = dp(92)
    /// Drawn inside `AskPickButton`: the house poster focus ring (NuvioPosterCard).
    var focused = false
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(4)) {
            AsyncImage(url: poster.posterUrl.flatMap(URL.init(string:))) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                RoundedRectangle(cornerRadius: dp(8)).fill(colors.surfaceVariant)
            }
            .frame(width: width, height: width * 1.5)
            .clipShape(RoundedRectangle(cornerRadius: dp(8)))
            .overlay(RoundedRectangle(cornerRadius: dp(8)).stroke(focused ? colors.focusRing : .clear, lineWidth: NuvioTokens.Stroke.focus))
            .hoverEffect(.highlight)   // inert unless inside a focused button: lift and parallax under the ring
            if !poster.name.isEmpty {
                Text(ui: poster.name).font(NuvioType.labelSmall).foregroundStyle(colors.textSecondary).lineLimit(2).frame(width: width, alignment: .leading)
            }
        }
    }
}

/// A pick in an answer that opens its title: a focusable poster with NuvioPosterCard's focus treatment. Select
/// closes Ask and opens the details page.
struct AskPickButton: View {
    let poster: TvAskPoster
    let action: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        Button(action: action) {
            AskPosterTile(poster: poster, focused: focused).animation(NuvioTokens.Motion.fast, value: focused)
        }
        .buttonStyle(PlainNoChromeButtonStyle())
        .focused($focused)
        .accessibilityLabel(TvAskCopy.shared.openTitle(name: poster.name))
    }
}

/// The data-use notice banner (§4.6) for a connection made before the connect notice named it.
struct AskNoticeCard: View {
    let sheet: TvAskSheet
    let perform: (TvAskAction) -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(8)) {
            Text(ui: sheet.title).font(NuvioType.titleSmall).foregroundStyle(colors.textPrimary)
            if let body = sheet.body { Text(ui: body).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary).fixedSize(horizontal: false, vertical: true) }
            AskButtonRow(buttons: sheet.buttons, perform: perform)
        }
        .padding(dp(14))
        .background(RoundedRectangle(cornerRadius: dp(14)).fill(colors.backgroundCard))
    }
}

/// Recent chats: a list of chats (each a button), or "Couldn't open your earlier chats." + Retry — never "No chats yet".
struct AskRecentView: View {
    let recent: TvAskRecent
    let perform: (TvAskAction) -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(10)) {
            Text(ui: TvAskCopy.shared.RECENT_CHATS).font(NuvioType.titleMedium).foregroundStyle(colors.textPrimary)
            if recent.loading { ProgressView() }
            if let line = recent.emptyLine { Text(ui: line).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary) }
            ScrollView {
                VStack(alignment: .leading, spacing: dp(8)) {
                    ForEach(Array(recent.chats.enumerated()), id: \.offset) { _, chat in AskButton(button: chat, perform: perform, fullWidth: true) }
                }
            }
            .scrollClipDisabled()
            AskButtonRow(buttons: recent.buttons, perform: perform)
        }
    }
}

/// Assistant settings: Signed in as, the watch-history switch, Manage usage, Disconnect.
struct AskSettingsView: View {
    let settings: TvAskSettings
    let perform: (TvAskAction) -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            Text(ui: TvAskCopy.shared.SETTINGS).font(NuvioType.titleMedium).foregroundStyle(colors.textPrimary)
            if let who = settings.signedInAs { Text(ui: who).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary) }
            SettingsActionRow(
                title: settings.toggle.label,
                subtitle: TvAskCopy.shared.SETTINGS_WATCH_BODY,
                value: settings.watchSharingOn ? TvAskCopy.shared.ON : TvAskCopy.shared.OFF,
                showChevron: false
            ) { perform(settings.toggle.action) }
            AskButtonRow(buttons: settings.buttons, perform: perform)
        }
    }
}

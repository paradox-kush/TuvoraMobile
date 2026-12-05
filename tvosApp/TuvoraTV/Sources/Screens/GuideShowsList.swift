import SwiftUI
import TuvoraCore

// F5 "Shows in the guide" on Apple TV: the guide search's second list (every airing of the matching shows on the
// viewer's channels, grouped by show) and the in-app programme-reminder card. Search, ranking, actions and the
// reminder decision are Kotlin's (GuideProgrammeSearchPolicy, ProgrammeReminderPolicy via TvShowSearchModel /
// TvProgrammeReminders); this file only draws and forwards. Apple TV has no recordings, so no airing offers Record.

/// Owns the guide's show search for as long as the guide is up (one Kotlin model, closed with the guide).
final class GuideShowSearchHolder: ObservableObject {
    let model = TvShowSearchModel()
    @Published var ui = TvShowSearchUi(query: "", status: "idle", groups: [])

    @MainActor func observe() async {
        for await next in model.state { ui = next }
    }

    deinit { model.close() }
}

/// The guide's "Shows" list. Watch / Replay go back to the guide (its preview and replay paths); Remind toggles here.
struct GuideShowsList: View {
    let ui: TvShowSearchUi
    let onWatch: (TvShowAiring) -> Void
    let onReplay: (TvShowAiring) -> Void
    let onRetry: () -> Void
    let onSearch: () -> Void
    let onLeft: () -> Void
    @ObservedObject private var reminders = ProgrammeReminderCenter.shared
    @Environment(\.nuvio) private var colors

    var body: some View {
        if ui.groups.isEmpty {
            switch ui.status {
            case "failed":
                NuvioStateMessage(title: "Couldn't search the guide", message: "The stored guide couldn't be read.", retry: onRetry)
            case "loading":
                NuvioStateMessage(title: "Searching the guide…", message: "Looking for “\(ui.query)” on your channels.")
            case "idle":
                NuvioStateMessage(title: "Search shows", message: "Type a show name to see every time it airs",
                                  actionTitle: "Search", action: onSearch)
            default:
                NuvioStateMessage(title: "Nothing called “\(ui.query)” in the guide this week",
                                  message: "Try fewer words, or a channel name", actionTitle: "Search", action: onSearch)
            }
        } else {
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(alignment: .leading, spacing: dp(4)) {
                    ForEach(ui.groups, id: \.key) { group in
                        HStack {
                            Text(verbatim: group.title).font(NuvioType.titleSmall.weight(.bold))
                                .foregroundStyle(colors.textPrimary).lineLimit(1)
                            Spacer()
                            Text(verbatim: group.airings.count == 1 ? "1 airing" : "\(group.airings.count) airings")
                                .font(NuvioType.labelSmall).foregroundStyle(colors.textSecondary)
                        }
                        .padding(.top, dp(10)).padding(.horizontal, dp(8))
                        ForEach(group.airings, id: \.reminderId) { airing in
                            GuideShowAiringRow(airing: airing,
                                               reminderSet: reminders.ids.contains(airing.reminderId),
                                               onWatch: { onWatch(airing) },
                                               onReplay: { onReplay(airing) },
                                               onRemind: { reminders.toggle(airing) },
                                               onLeft: onLeft)
                        }
                    }
                }
                .padding(.vertical, dp(6))
            }
            .accessibilityIdentifier("guide.shows")
        }
    }
}

private struct GuideShowAiringRow: View {
    let airing: TvShowAiring
    let reminderSet: Bool
    let onWatch: () -> Void
    let onReplay: () -> Void
    let onRemind: () -> Void
    let onLeft: () -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        HStack(spacing: dp(12)) {
            VStack(alignment: .leading, spacing: dp(2)) {
                Text(verbatim: airing.channelName).font(NuvioType.bodyMedium).foregroundStyle(colors.textPrimary).lineLimit(1)
                Text(verbatim: GuideShowClock.when(airing)).font(NuvioType.labelSmall)
                    .foregroundStyle(airing.isNow ? colors.textPrimary : colors.textSecondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if airing.canWatch {
                HubChip(title: "Watch", selected: false, action: onWatch).accessibilityIdentifier("guide.shows.watch")
            }
            if airing.canReplay {
                HubChip(title: "Replay", selected: false, action: onReplay).accessibilityIdentifier("guide.shows.replay")
            }
            if airing.canRemind {
                HubChip(title: reminderSet ? "Reminder set" : "Remind me", selected: reminderSet, action: onRemind)
                    .accessibilityIdentifier("guide.shows.remind")
            }
        }
        .padding(.horizontal, dp(8)).padding(.vertical, dp(4))
        .focusSection()
        .onMoveCommand { if $0 == .left { onLeft() } }
    }
}

enum GuideShowClock {
    static func clock(_ ms: Int64) -> String {
        let f = DateFormatter(); f.dateFormat = DateFormatter.dateFormat(fromTemplate: "jmm", options: 0, locale: .current)
        return f.string(from: date(ms))
    }

    /// "Now · until 21:00", "Today 21:00", "Tomorrow 06:30", "Sat 21:00".
    static func when(_ airing: TvShowAiring) -> String {
        if airing.isNow { return "Now · until \(clock(airing.endMs))" }
        let day = date(airing.startMs)
        let cal = Calendar.current
        let label: String
        if cal.isDateInToday(day) { label = "Today" }
        else if cal.isDateInTomorrow(day) { label = "Tomorrow" }
        else if cal.isDateInYesterday(day) { label = "Yesterday" }
        else { let f = DateFormatter(); f.setLocalizedDateFormatFromTemplate("EEE d"); label = f.string(from: day) }
        return "\(label) \(clock(airing.startMs))"
    }

    private static func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: TimeInterval(ms) / 1000) }
}

// MARK: - Reminder card

/// Programme reminders on Apple TV. tvOS cannot show a notification banner, so a reminder is a card over every
/// screen (the shell and the player) from 5 min before the airing to 2 min after it starts. Not focusable: hold
/// Select while it shows to watch (the same window-level hold as the sports banner). Main only.
@MainActor
final class ProgrammeReminderCenter: ObservableObject {
    static let shared = ProgrammeReminderCenter()

    /// Reminder ids that are set (the guide's "Reminder set" chips).
    @Published private(set) var ids: Set<String> = []
    /// The card on screen, or nil.
    @Published private(set) var card: ProgrammeReminder?
    @Published private(set) var cardLine = ""
    private var dismissed: Set<String> = []
    private var wake: Task<Void, Never>?
    weak var playback: PlaybackCoordinator?

    private init() {}

    /// MainShell's task: mirrors the reminder list and keeps the card current for as long as the shell is up.
    func observe() async {
        TvProgrammeReminders.shared.ensureLoaded()
        for await list in TvProgrammeReminders.shared.reminders {
            ids = Set(list.map(\.id))
            evaluate()
        }
        wake?.cancel()
    }

    func toggle(_ airing: TvShowAiring) {
        Task { _ = try? await TvProgrammeReminders.shared.toggle(airing: airing) }
    }

    /// Whether the card is on screen now: the same rule as the sports banner (the shell with nothing over it, or the player).
    var cardOnScreen: Bool {
        guard card != nil, let top = PlaybackCoordinator.topViewController() else { return false }
        if top is PlayerHostController { return true }
        return SportsAlertCenter.shared.shellMounted && TvAppLifecycle.shared.screen.value == .main && top.presentingViewController == nil
    }

    /// Hold Select on the card: tunes its channel.
    func watch() {
        guard let card else { return }
        dismissed.insert(card.id)
        evaluate()
        Task { [weak self] in
            let session = try? await TvIptvBrowse.shared.playChannel(contentId: card.channelContentId, name: card.channelName, logo: nil)
            guard let playback = self?.playback else { session?.close(); return }
            if let session { playback.play(session) } else { playback.notify("This channel can't play right now") }
        }
    }

    /// Picks the card for now and sleeps until the next change: a card appearing or leaving, or (while one shows)
    /// the next minute, so "Starts in N min" stays true. Nothing pending: no timer, the list changing wakes it.
    private func evaluate() {
        wake?.cancel()
        let now = TvLiveGuide.shared.nowMs()
        let shown = TvProgrammeReminders.shared.due(nowMs: now, dismissedIds: dismissed).first
        if shown?.id != card?.id { card = shown }
        cardLine = shown.map { "\(TvProgrammeReminders.shared.cardLine(reminder: $0, nowMs: now)) · \($0.channelName)" } ?? ""
        var next = TvProgrammeReminders.shared.nextDueAtMs(nowMs: now)?.int64Value
        if shown != nil { next = min(next ?? Int64.max, now + 60_000 - now % 60_000) }
        guard let next else { return }
        let delayNs = UInt64(max(1, next - now)) * 1_000_000
        wake = Task { [weak self] in
            try? await Task.sleep(nanoseconds: delayNs)
            guard !Task.isCancelled else { return }
            self?.evaluate()
        }
    }
}

/// Placed top-right by MainShell and over the player host, like the sports banner. Text only, no hit testing.
struct ProgrammeReminderOverlay: View {
    @ObservedObject private var center = ProgrammeReminderCenter.shared
    @Environment(\.nuvio) private var colors

    var body: some View {
        Group {
            if let card = center.card {
                VStack(alignment: .leading, spacing: dp(6)) {
                    HStack(alignment: .firstTextBaseline, spacing: dp(10)) {
                        Image(systemName: "bell.fill").foregroundStyle(colors.secondary)
                        Text(verbatim: card.title).font(NuvioType.titleMediumSemi).foregroundStyle(colors.textPrimary).lineLimit(2)
                    }
                    Text(verbatim: center.cardLine).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary).lineLimit(1)
                    Text(verbatim: "Hold Select to watch").font(NuvioType.labelMedium).foregroundStyle(colors.secondary).padding(.top, dp(2))
                }
                .padding(.horizontal, dp(18)).padding(.vertical, dp(14))
                .frame(width: dp(460), alignment: .leading)
                .background(RoundedRectangle(cornerRadius: NuvioTokens.Radius.dialog).fill(colors.backgroundElevated.opacity(0.96)))
                .overlay(RoundedRectangle(cornerRadius: NuvioTokens.Radius.dialog).stroke(colors.border, lineWidth: NuvioTokens.Stroke.hairline))
                .shadow(color: .black.opacity(0.4), radius: dp(12), y: dp(4))
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("reminder.card")
                .id(card.id)
                // Measured from the screen edge (ignoresSafeArea below, on both hosts): Apple's safe area, DR-30.
                .padding(.top, NuvioSafeArea.vertical).padding(.trailing, NuvioSafeArea.horizontal)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(NuvioTokens.Motion.medium, value: center.card?.id)
        .allowsHitTesting(false)
        .ignoresSafeArea()
    }
}

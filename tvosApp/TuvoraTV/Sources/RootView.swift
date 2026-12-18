import SwiftUI
import TuvoraCore

/// Follows TvAppLifecycle's gate screen and hosts the real sign-in, profile picker and main shell.
struct RootView: View {
    @State private var screen: TvGateScreen = .loading
    /// DR-63: the animated splash plays on the cold launch only; set false the first time the gate leaves loading.
    @State private var coldLaunch = true
    /// Simulator smoke hook: `-smokePlay <url> [-smokeLive]` opens the player straight away. With
    /// `-smokeAs <type>:<videoId>` (e.g. `series:tt0944947:1:1`) it waits for the signed-in main screen
    /// and plays the URL as that title, so its skip segments and add-on subtitles load;
    /// `-smokeStartMs <ms>` resumes from there.
    @State private var smokeSession: TvPlayerSession? = RootView.smokeSessionFromArguments()
    /// `-smokePlay <url> -smokeZapTo <url>`: opens the live player through PlaybackCoordinator (the real
    /// presented path) with a zapper to the second URL, so a UI test can zap with the remote.
    @StateObject private var smokeZapCoordinator = PlaybackCoordinator()

    var body: some View {
        Group {
            if let session = smokeSession {
                TvPlayerScreen(session: session) { smokeSession = nil }.environmentObject(PlaybackCoordinator())
            } else if AppArguments.list.contains("-smokeSignIn") {
                // Simulator smoke hook: shows the sign-in screen without signing the simulator out.
                SignInView()
            } else {
                gate
            }
        }
        // Simulator verification: `-smokeLocalSignIn <email> <password>` signs a TEST account in on a LOCAL
        // backend (TvLocalSmoke refuses anything but a debug build pointed at 127.0.0.1 / localhost).
        .task {
            #if DEBUG
            let args = AppArguments.list
            if let i = args.firstIndex(of: "-smokeLocalSignIn"), i + 2 < args.count {
                TvLocalSmoke.shared.signIn(email: args[i + 1], password: args[i + 2])
            }
            #endif
        }
        // The Top Shelf follows the gate from launch: empty while signed out, on the picker or switching profiles.
        .task { TopShelfPublisher.watchGate() }
        .task { await startSmokeZap() }
        .task { await startSmokePresent() }
        #if DEBUG
        .overlay(alignment: .topLeading) { EngineLedgerMarker() }
        #endif
        // Top Shelf items open here (tuvora://title?…); MainShell opens them once the gate reaches Main.
        // Watch-party links (tuvora://party/<code>) open Settings › Watch party with the code typed in.
        .onOpenURL { url in
            if let code = TvParty.shared.codeFromLink(url: url.absoluteString) { DeepLinkCenter.shared.partyCode = code }
            else if let link = DeepLink(url: url) { DeepLinkCenter.shared.pending = link }
            else if let live = LiveDeepLink(url: url) { DeepLinkCenter.shared.pendingLive = live }
        }
    }

    private static func smokeSessionFromArguments() -> TvPlayerSession? {
        let args = AppArguments.list
        guard let i = args.firstIndex(of: "-smokePlay"), i + 1 < args.count, !args.contains("-smokeAs"),
              !args.contains("-smokeZapTo"), !args.contains("-smokePresent") else { return nil }
        let launch = TvPlayerLaunches.shared.direct(url: args[i + 1], title: "Smoke test", isLive: args.contains("-smokeLive"), startPositionMs: 0)
        return TvPlayerSession(launch: launch, liveReresolve: nil, vodReresolve: nil)
    }

    private func startSmokeZap() async {
        let args = AppArguments.list
        guard let i = args.firstIndex(of: "-smokePlay"), i + 1 < args.count,
              let z = args.firstIndex(of: "-smokeZapTo"), z + 1 < args.count else { return }
        try? await Task.sleep(nanoseconds: 1_500_000_000)   // the window must be up before presenting
        let first = TvPlayerLaunches.shared.direct(url: args[i + 1], title: "Smoke test", isLive: true, startPositionMs: 0)
        let zapTo = args[z + 1]
        smokeZapCoordinator.play(TvPlayerSession(launch: first, liveReresolve: nil, vodReresolve: nil)) { offset in
            let next = TvPlayerLaunches.shared.direct(url: zapTo, title: "Smoke zap \(offset)", isLive: true, startPositionMs: 0)
            return TvPlayerSession(launch: next, liveReresolve: nil, vodReresolve: nil)
        }
    }

    private static var smokePresented = false

    /// `-smokePlay <url> -smokePresent`: opens the VOD player through PlaybackCoordinator (the real
    /// presented path every screen uses), so a UI test can leave it with the remote (B112).
    private func startSmokePresent() async {
        let args = AppArguments.list
        // Once per launch: `.task` runs again whenever the root reappears (after the player closes).
        guard let i = args.firstIndex(of: "-smokePlay"), i + 1 < args.count, args.contains("-smokePresent"), !Self.smokePresented else { return }
        Self.smokePresented = true
        try? await Task.sleep(nanoseconds: 1_500_000_000)   // the window must be up before presenting
        let launch = TvPlayerLaunches.shared.direct(url: args[i + 1], title: "Smoke test", isLive: args.contains("-smokeLive"), startPositionMs: 0)
        smokeZapCoordinator.play(TvPlayerSession(launch: launch, liveReresolve: nil, vodReresolve: nil))
    }

    /// `-smokeAs`: the smoke session as a catalog title, built once the profile is loaded.
    private static func smokeCatalogSession() -> TvPlayerSession? {
        let args = AppArguments.list
        guard let i = args.firstIndex(of: "-smokePlay"), i + 1 < args.count,
              let j = args.firstIndex(of: "-smokeAs"), j + 1 < args.count else { return nil }
        let spec = args[j + 1]
        guard let colon = spec.firstIndex(of: ":") else { return nil }
        let type = String(spec[..<colon]), videoId = String(spec[spec.index(after: colon)...])
        let start = args.firstIndex(of: "-smokeStartMs").flatMap { k in k + 1 < args.count ? Int64(args[k + 1]) : nil } ?? 0
        let launch = TvPlayerLaunches.shared.directAs(url: args[i + 1], title: "Smoke test", type: type, videoId: videoId, startPositionMs: start)
        return TvPlayerSession(launch: launch, liveReresolve: nil, vodReresolve: nil)
    }

    /// Simulator smoke hook: `-smokeAddM3uLater <seconds> <url> [-smokeAddM3uBackup <url>]` adds an M3U
    /// playlist that long after the main screen opens — a playlist arriving (as a sync pull would)
    /// while a screen such as the IPTV tab is already showing. Local test profiles only.
    private static var smokeAddDone = false
    private static func smokeAddPlaylistLater() {
        let args = AppArguments.list
        guard !smokeAddDone, let i = args.firstIndex(of: "-smokeAddM3uLater"), i + 2 < args.count,
              let delay = Double(args[i + 1]) else { return }
        smokeAddDone = true
        let backup = args.firstIndex(of: "-smokeAddM3uBackup").flatMap { $0 + 1 < args.count ? [args[$0 + 1]] : nil } ?? []
        let form = TvPlaylistForm(
            sourceType: "m3u_url", pasteLink: false, playlistUrl: "", server: "", username: "", password: "",
            name: "Smoke M3U", userAgent: "", m3uUrl: args[i + 2], portalUrl: "", macAddress: "", stalkerUsername: "",
            stalkerPassword: "", serialNumber: "", deviceId: "", sendDeviceId: true, deviceId2: "", signature: "",
            stbModel: "", hwVersion: "", deviceIdMode: "auto", epgUrl: "",
            autoRefreshHours: TvPlaylistFormPolicy.shared.DEFAULT_AUTO_REFRESH_HOURS, backupUrls: backup)
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) {
            #if DEBUG
            smokeLog("SMOKE adding playlist url=%@", args[i + 2])
            #endif
            TvPlaylists.shared.add(form: form) { ok in smokeLog("SMOKE add playlist ok=%d", ok.boolValue ? 1 : 0) }
        }
    }

    /// Simulator smoke hook: `-smokeAddXtream <server> <user> <pass>` and/or `-smokeAddStalker <portal> <mac>` add a
    /// local-guest playlist when the main screen opens (mock portals for device passes), unless one of that name exists.
    private static var smokeSourcesDone = false
    private static func smokeAddSources() {
        let args = AppArguments.list
        guard !smokeSourcesDone, args.contains("-smokeLocalGuest") else { return }
        smokeSourcesDone = true
        func value(_ flag: String, _ n: Int) -> [String]? {
            guard let i = args.firstIndex(of: flag), i + n < args.count else { return nil }
            return Array(args[(i + 1)...(i + n)])
        }
        func form(_ type: String, _ name: String, server: String = "", user: String = "", pass: String = "", portal: String = "", mac: String = "") -> TvPlaylistForm {
            TvPlaylistForm(
                sourceType: type, pasteLink: false, playlistUrl: "", server: server, username: user, password: pass,
                name: name, userAgent: "", m3uUrl: "", portalUrl: portal, macAddress: mac, stalkerUsername: "",
                stalkerPassword: "", serialNumber: "", deviceId: "", sendDeviceId: true, deviceId2: "", signature: "",
                stbModel: "", hwVersion: "", deviceIdMode: "auto", epgUrl: "",
                autoRefreshHours: TvPlaylistFormPolicy.shared.DEFAULT_AUTO_REFRESH_HOURS, backupUrls: [])
        }
        var wanted: [TvPlaylistForm] = []
        if let x = value("-smokeAddXtream", 3) { wanted.append(form("xtream", "Smoke Xtream", server: x[0], user: x[1], pass: x[2])) }
        if let s = value("-smokeAddStalker", 2) { wanted.append(form("stalker", "Smoke Stalker", portal: s[0], mac: s[1])) }
        guard !wanted.isEmpty else { return }
        TvPlaylists.shared.ensureLoaded()
        let existing = Set(TvPlaylists.shared.state.value.accounts.map { $0.name })
        for f in wanted where !existing.contains(f.name) {
            TvPlaylists.shared.add(form: f) { ok in smokeLog("SMOKE add %@ ok=%d", f.name, ok.boolValue ? 1 : 0) }
        }
    }

    /// Simulator smoke hook: `-smokeClearPlaylists` removes every playlist of the (local guest) profile, so a test that
    /// needs an empty IPTV hub gets one whatever earlier tests added. Local guest only: a signed-in account would sync it.
    /// Once per launch: the gate task re-runs (and re-delivers `.main`) whenever the gate view reappears, e.g. after
    /// a full-screen player closes, and a second sweep would delete the playlist the test added.
    private static var smokeClearDone = false
    private static func smokeClearPlaylists() {
        guard !smokeClearDone, AppArguments.list.contains("-smokeClearPlaylists"), AppArguments.list.contains("-smokeLocalGuest") else { return }
        smokeClearDone = true
        TvPlaylists.shared.ensureLoaded()
        Task {
            for account in TvPlaylists.shared.state.value.accounts { TvPlaylists.shared.remove(accountId: account.id) }
            smokeLog("SMOKE cleared playlists")
        }
    }

    /// Simulator smoke hook: `-smokeSeedProfiles <n>` tops a LOCAL profile set up to n profiles (a guest starts with
    /// one, and the sidebar's profile switch only exists with 2+). Local-only: createProfile on a guest never syncs.
    private static var smokeSeedDone = false
    private static func smokeSeedProfiles() {
        let args = AppArguments.list
        guard !smokeSeedDone, let i = args.firstIndex(of: "-smokeSeedProfiles"), i + 1 < args.count, let wanted = Int(args[i + 1]) else { return }
        smokeSeedDone = true
        Task {
            while ProfileRepository.shared.state.value.profiles.count < wanted {
                let number = ProfileRepository.shared.state.value.profiles.count + 1
                let made = (try? await ProfileRepository.shared.createProfile(name: "Profile \(number)", avatarColorHex: "#1E88E5", avatarId: nil, avatarUrl: nil, usesPrimaryAddons: false, isKids: false, editorActiveProfile: nil)) == .created
                smokeLog("SMOKE seed profile %d ok=%d", number, made ? 1 : 0)
                if !made { break }
            }
        }
    }

    private var gate: some View {
        Group {
            switch screen {
            case .loading: SplashView(message: nil, playsIntro: coldLaunch).transition(.opacity)
            case .signIn: SignInView()
            case .profilePicker: ProfilePickerView()
            case .switching: SplashView(message: nil)
            case .main: DeviceSourcesGate { MainShell() }
            }
        }
        .task {
            for await next in TvAppLifecycle.shared.screen {
                smokeLog("SMOKE gate screen=%@", "\(next)")
                if next == .main, smokeSession == nil, let session = Self.smokeCatalogSession() {
                    try? await Task.sleep(nanoseconds: 2_000_000_000)   // let the add-ons load first
                    smokeSession = session
                }
                if next == .main { ProfilePickerLaunch.mainReached = true; Self.smokeAddPlaylistLater(); Self.smokeSeedProfiles(); Self.smokeClearPlaylists(); Self.smokeAddSources() }
                if screen == .loading && next != .loading && coldLaunch {
                    // Content wins (DR-63): leave the splash at once, on whatever frame, with a short fade.
                    withAnimation(.linear(duration: 0.3)) { screen = next }
                    coldLaunch = false
                } else {
                    if next != .loading { coldLaunch = false }
                    screen = next
                }
                TvAppGraph.shared.screenChanged(name: "tv_gate_\(next)")
            }
        }
    }
}



/// NuvioTV's startup splash (startup_splash_enabled): the Tuvora wordmark centred on the app background,
/// used while the session restores and while a profile opens.
struct SplashView: View {
    let message: String?
    /// DR-63: true only on the cold launch. A profile opening (`.switching`) keeps today's splash.
    var playsIntro = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        ZStack {
            NuvioPalette.marigold.background.ignoresSafeArea()
            if TuvoraSplashTimeline.plays(coldLaunch: playsIntro, reduceMotion: reduceMotion) {
                // The loop is the only loading cue on a cold launch: no ProgressView beside it.
                TuvoraSplashAnimation()
            } else {
                VStack(spacing: dp(24)) {
                    Image("app_logo_wordmark").resizable().scaledToFit().frame(height: dp(60))
                        .opacity(pulse || reduceMotion ? 1 : 0.7)
                        .animation(reduceMotion ? nil : .easeInOut(duration: 0.9).repeatForever(autoreverses: true), value: pulse)
                    ProgressView().tint(NuvioPalette.marigold.secondary)
                    if let message { Text(ui: message).font(NuvioType.bodyMedium).foregroundStyle(NuvioPalette.marigold.textSecondary) }
                }
            }
        }
        .onAppear { pulse = !reduceMotion }
    }
}

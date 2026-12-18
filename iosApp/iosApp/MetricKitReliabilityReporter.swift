import ComposeApp
import Foundation
import MetricKit
import PostHog
import UIKit

/// Apple's delayed reliability reports (iPhone and iPad only: MetricKit's manager, payloads and diagnostics are
/// `API_UNAVAILABLE(tvos)`; Apple TV relies on the unclean-exit marker instead).
///
/// Two kinds of event leave here:
///
/// 1. One compact `metrickit_payload` event per payload, built by the shared Kotlin (`MetricKitEvent`) from COUNTS
///    under a closed key set: crash / hang / CPU / disk-write diagnostics, and the app-exit counters split foreground
///    vs background. Unchanged, so existing dashboards keep working.
/// 2. At most `maxStackEventsPerDelivery` `ios_metric_stack` events per delivery (B302): one per watchdog crash
///    (termination reason contains 8badf00d), hang and disk-write-exception diagnostic. Each carries the single
///    hottest call path as CODE ADDRESSES ONLY: for every frame the owning binary (Apple's / our binary name and its
///    build UUID) and the offset into that binary's text segment, so it can be symbolicated offline against our dSYMs.
///    Absolute addresses are dropped (ASLR noise). No file paths (binary names are cut to their last component and
///    restricted to a safe character set), no URLs, no user content, no ids beyond the existing `support_code` that
///    rides on every event. Consent is the PostHog opt-out; `TuvoraTelemetry` scrubs the properties on the way out.
@available(iOS 14.0, *)
final class MetricKitReliabilityReporter: NSObject, MXMetricManagerSubscriber {
    static let maxStackEventsPerDelivery = 5
    static let shared = MetricKitReliabilityReporter()

    private let stateLock = NSLock()
    private var isStarted = false

    private override init() {
        super.init()
    }

    func start() {
        stateLock.lock()
        defer { stateLock.unlock() }

        guard !isStarted else { return }
        isStarted = true
        MXMetricManager.shared.add(self)
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        var stackBudget = Self.maxStackEventsPerDelivery
        for payload in payloads {
            let counts = MetricKitCounts.diagnostics(
                crash: payload.crashDiagnostics?.count ?? 0,
                hang: payload.hangDiagnostics?.count ?? 0,
                cpu: payload.cpuExceptionDiagnostics?.count ?? 0,
                diskWrite: payload.diskWriteExceptionDiagnostics?.count ?? 0
            )
            send(source: "diagnostics", counts: counts, begin: payload.timeStampBegin, end: payload.timeStampEnd)
            sendStacks(payload, budget: &stackBudget)
        }
    }

    func didReceive(_ payloads: [MXMetricPayload]) {
        for payload in payloads {
            guard let exits = payload.applicationExitMetrics else { continue }
            let fg = exits.foregroundExitData
            let bg = exits.backgroundExitData
            let counts = MetricKitCounts.exits(
                fg: .init(
                    normal: fg.cumulativeNormalAppExitCount, memoryLimit: fg.cumulativeMemoryResourceLimitExitCount,
                    badAccess: fg.cumulativeBadAccessExitCount, abnormal: fg.cumulativeAbnormalExitCount,
                    illegal: fg.cumulativeIllegalInstructionExitCount, watchdog: fg.cumulativeAppWatchdogExitCount
                ),
                bg: .init(
                    normal: bg.cumulativeNormalAppExitCount, memoryLimit: bg.cumulativeMemoryResourceLimitExitCount,
                    cpuLimit: bg.cumulativeCPUResourceLimitExitCount, memoryPressure: bg.cumulativeMemoryPressureExitCount,
                    badAccess: bg.cumulativeBadAccessExitCount, abnormal: bg.cumulativeAbnormalExitCount,
                    illegal: bg.cumulativeIllegalInstructionExitCount, watchdog: bg.cumulativeAppWatchdogExitCount,
                    suspendedLocked: bg.cumulativeSuspendedWithLockedFileExitCount,
                    taskTimeout: bg.cumulativeBackgroundTaskAssertionTimeoutExitCount
                )
            )
            send(source: "metrics", counts: counts, begin: payload.timeStampBegin, end: payload.timeStampEnd)
        }
    }

    private func sendStacks(_ payload: MXDiagnosticPayload, budget: inout Int) {
        for crash in payload.crashDiagnostics ?? [] {
            guard budget > 0 else { return }
            let reason = crash.terminationReason ?? ""
            guard reason.lowercased().contains("8badf00d") else { continue }
            var props = baseProperties(type: "crash_watchdog", version: crash.applicationVersion, tree: crash.callStackTree)
            props["termination_reason"] = MetricKitStackFlattener.safeLabel(reason)
            capture(props)
            budget -= 1
        }
        for hang in payload.hangDiagnostics ?? [] {
            guard budget > 0 else { return }
            var props = baseProperties(type: "hang", version: hang.applicationVersion, tree: hang.callStackTree)
            props["hang_duration_ms"] = Int(max(0, min(86_400_000, hang.hangDuration.converted(to: .milliseconds).value)).rounded())
            capture(props)
            budget -= 1
        }
        for disk in payload.diskWriteExceptionDiagnostics ?? [] {
            guard budget > 0 else { return }
            var props = baseProperties(
                type: "disk_write_exception", version: disk.applicationVersion, tree: disk.callStackTree
            )
            props["writes_mb"] = Int(max(0, min(10_000_000, disk.totalWritesCaused.converted(to: .megabytes).value)).rounded())
            capture(props)
            budget -= 1
        }
    }

    private func baseProperties(type: String, version: String, tree: MXCallStackTree) -> [String: Any] {
        let flat = MetricKitStackFlattener.flatten(jsonData: tree.jsonRepresentation())
        var props: [String: Any] = [
            "diagnostic_type": type,
            "diagnostic_app_version": MetricKitStackFlattener.safeLabel(version, limit: 40),
            "diagnostic_source": "metrickit",
            "frames": flat.frames,
            "binaries": flat.binaries,
            "frame_count": flat.frameCount,
        ]
        if flat.parseError { props["parse_error"] = true }
        return props
    }

    private func capture(_ properties: [String: Any]) {
        PostHogSDK.shared.capture("ios_metric_stack", properties: properties)
    }

    private func send(source: String, counts: [String: Int], begin: Date, end: Date) {
        let hours = Int(max(0, min(168, end.timeIntervalSince(begin) / 3_600)).rounded())
        AppleTelemetryBridge.shared.recordMetricKit(
            source: source,
            counts: counts.mapValues { KotlinInt(int: Int32(clamping: $0)) },
            windowHours: Int32(hours)
        )
    }
}

/// The closed key set of the shared Kotlin `MetricKitEvent.COUNT_KEYS`, filled from plain integers (so it tests
/// without MetricKit objects). A key the Kotlin side does not know is dropped there.
enum MetricKitCounts {
    struct Foreground {
        var normal = 0, memoryLimit = 0, badAccess = 0, abnormal = 0, illegal = 0, watchdog = 0
        init(normal: Int = 0, memoryLimit: Int = 0, badAccess: Int = 0, abnormal: Int = 0, illegal: Int = 0, watchdog: Int = 0) {
            self.normal = Int(clamping: normal); self.memoryLimit = Int(clamping: memoryLimit)
            self.badAccess = Int(clamping: badAccess); self.abnormal = Int(clamping: abnormal)
            self.illegal = Int(clamping: illegal); self.watchdog = Int(clamping: watchdog)
        }
    }

    struct Background {
        var normal = 0, memoryLimit = 0, cpuLimit = 0, memoryPressure = 0, badAccess = 0, abnormal = 0
        var illegal = 0, watchdog = 0, suspendedLocked = 0, taskTimeout = 0
        init(
            normal: Int = 0, memoryLimit: Int = 0, cpuLimit: Int = 0, memoryPressure: Int = 0, badAccess: Int = 0,
            abnormal: Int = 0, illegal: Int = 0, watchdog: Int = 0, suspendedLocked: Int = 0, taskTimeout: Int = 0
        ) {
            self.normal = Int(clamping: normal); self.memoryLimit = Int(clamping: memoryLimit)
            self.cpuLimit = Int(clamping: cpuLimit); self.memoryPressure = Int(clamping: memoryPressure)
            self.badAccess = Int(clamping: badAccess); self.abnormal = Int(clamping: abnormal)
            self.illegal = Int(clamping: illegal); self.watchdog = Int(clamping: watchdog)
            self.suspendedLocked = Int(clamping: suspendedLocked); self.taskTimeout = Int(clamping: taskTimeout)
        }
    }

    static func diagnostics(crash: Int, hang: Int, cpu: Int, diskWrite: Int) -> [String: Int] {
        ["crash": crash, "hang": hang, "cpu": cpu, "disk_write": diskWrite]
    }

    static func exits(fg: Foreground, bg: Background) -> [String: Int] {
        [
            "fg_normal": fg.normal, "fg_memory_limit": fg.memoryLimit, "fg_bad_access": fg.badAccess,
            "fg_abnormal": fg.abnormal, "fg_illegal": fg.illegal, "fg_watchdog": fg.watchdog,
            "bg_normal": bg.normal, "bg_memory_limit": bg.memoryLimit, "bg_cpu_limit": bg.cpuLimit,
            "bg_memory_pressure": bg.memoryPressure, "bg_bad_access": bg.badAccess, "bg_abnormal": bg.abnormal,
            "bg_illegal": bg.illegal, "bg_watchdog": bg.watchdog, "bg_suspended_locked": bg.suspendedLocked,
            "bg_task_timeout": bg.taskTimeout,
        ]
    }
}

/// Flattens a MetricKit call-stack tree (the JSON of `MXCallStackTree.jsonRepresentation()`, passed in as a plain
/// dictionary so it tests without MetricKit) into two compact strings, innermost frame first:
///
/// - `binaries`: `0:Tuvora:UUID,1:ComposeApp:UUID,...` (each distinct binary once)
/// - `frames`: `0+12345;1+6789;...` (binary index + offset into that binary's text segment)
///
/// Which path: the stack with `threadAttributed == true`, else the first stack; from its first root frame, repeatedly
/// the sub-frame with the highest `sampleCount` (the hottest path), at most `maxFrames` frames kept from the innermost
/// end. Absolute `address` is never read. Every key may be missing; nothing here can crash.
struct MetricKitStackFlattener {
    static let maxFrames = 40
    static let maxChars = 6_000
    private static let maxWalkDepth = 512

    struct Output: Equatable {
        var binaries: String
        var frames: String
        var frameCount: Int
        var parseError: Bool

        static let failed = Output(binaries: "", frames: "", frameCount: 0, parseError: true)
    }

    static func flatten(jsonData: Data) -> Output {
        guard let object = try? JSONSerialization.jsonObject(with: jsonData, options: []),
              let tree = object as? [String: Any] else { return .failed }
        return flatten(tree: tree)
    }

    static func flatten(tree: [String: Any]) -> Output {
        guard let stacks = tree["callStacks"] as? [[String: Any]] else { return .failed }
        guard !stacks.isEmpty else { return Output(binaries: "", frames: "", frameCount: 0, parseError: false) }
        let chosen = stacks.first(where: { ($0["threadAttributed"] as? Bool) == true }) ?? stacks[0]
        let roots = chosen["callStackRootFrames"] as? [[String: Any]] ?? []

        var path: [[String: Any]] = []
        var current: [String: Any]? = roots.first
        while let frame = current, path.count < maxWalkDepth {
            path.append(frame)
            current = hottest(frame["subFrames"] as? [[String: Any]] ?? [])
        }

        // Outermost-first in the tree; reported innermost-first, so the cap keeps the frames nearest the blocked call.
        var entries = path.reversed().prefix(maxFrames).map { frame -> Entry in
            Entry(
                name: binaryName(frame["binaryName"] as? String),
                uuid: binaryUUID(frame["binaryUUID"] as? String),
                offset: int64(frame["offsetIntoBinaryTextSegment"]).map(String.init) ?? "?"
            )
        }
        var rendered = render(entries)
        while rendered.binaries.count + rendered.frames.count > maxChars, entries.count > 1 {
            entries.removeLast()
            rendered = render(entries)
        }
        return rendered
    }

    /// A short label from an Apple-provided string (termination reason, version): letters, digits and ` ._-:` only.
    static func safeLabel(_ raw: String?, limit: Int = 120) -> String {
        guard let raw else { return "" }
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: " ._-:"))
        let cleaned = String(String.UnicodeScalarView(raw.unicodeScalars.map { allowed.contains($0) ? $0 : "_" }))
        return String(cleaned.prefix(limit))
    }

    /// Last path component only, restricted to alphanumerics and `. _ - +`, at most 40 characters.
    static func binaryName(_ raw: String?) -> String {
        guard let raw, let last = raw.split(separator: "/", omittingEmptySubsequences: true).last else { return "?" }
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "._-+"))
        let cleaned = String(String.UnicodeScalarView(last.unicodeScalars.map { allowed.contains($0) ? $0 : "_" }))
        return cleaned.isEmpty ? "?" : String(cleaned.prefix(40))
    }

    static func binaryUUID(_ raw: String?) -> String {
        guard let raw else { return "" }
        let allowed = CharacterSet(charactersIn: "0123456789abcdefABCDEF-")
        return String(String.UnicodeScalarView(raw.unicodeScalars.filter { allowed.contains($0) }.prefix(36)))
    }

    private struct Entry {
        let name: String
        let uuid: String
        let offset: String
    }

    private static func render(_ entries: [Entry]) -> Output {
        var index: [String: Int] = [:]
        var table: [String] = []
        var frames: [String] = []
        for entry in entries {
            let key = entry.name + ":" + entry.uuid
            let slot: Int
            if let known = index[key] {
                slot = known
            } else {
                slot = table.count
                index[key] = slot
                table.append("\(slot):\(key)")
            }
            frames.append("\(slot)+\(entry.offset)")
        }
        return Output(
            binaries: table.joined(separator: ","), frames: frames.joined(separator: ";"),
            frameCount: entries.count, parseError: false
        )
    }

    private static func hottest(_ frames: [[String: Any]]) -> [String: Any]? {
        var best: [String: Any]?
        var bestCount = Int64.min
        for frame in frames {
            let count = int64(frame["sampleCount"]) ?? 0
            if best == nil || count > bestCount {
                best = frame
                bestCount = count
            }
        }
        return best
    }

    private static func int64(_ value: Any?) -> Int64? {
        if let number = value as? NSNumber { return number.int64Value }
        return nil
    }
}

/// Main-thread stall breadcrumb (B302 complement to MetricKit): a utility-QoS timer pings the main queue once a second;
/// when main has not answered for 3 s a marker is persisted, and the stall is reported as `ios_main_stall`:
/// `recovered=true` when main answers again, `recovered=false` on the NEXT launch when the app was killed while still
/// stalled (the watchdog case; `stall_ms` is then the duration known when the marker was last refreshed).
/// Sends `stall_ms`, `app_version`, `recovered` and nothing else: no screen name (it exists only in Kotlin and there is
/// no Swift hook), no ids beyond the `support_code` PostHog already attaches. At most 10 events per launch. The timer
/// stops on `didEnterBackground` and restarts on `willEnterForeground`, so it never runs while the app is suspended.
@available(iOS 14.0, *)
final class MainThreadStallWatchdog {
    static let shared = MainThreadStallWatchdog()

    static let thresholdMs = 3_000
    static let maxEventsPerLaunch = 10
    static let markerKey = "tuvora.main_stall_marker"

    private let queue = DispatchQueue(label: "co.tuvora.main-stall-watchdog", qos: .utility)
    private let lock = NSLock()
    private var started = false
    private var timer: DispatchSourceTimer?
    private var generation = 0
    private var pingInFlight = false
    private var pingSentNs: UInt64 = 0
    private var markerWritten = false
    private var markerStartedAt: TimeInterval = 0
    private var reported = 0
    private var observers: [NSObjectProtocol] = []

    private let store: MainStallMarkerStore
    private let nowNs: () -> UInt64
    private let sendPing: (@escaping () -> Void) -> Void

    init(
        store: MainStallMarkerStore = UserDefaultsMainStallMarkerStore(),
        nowNs: @escaping () -> UInt64 = { DispatchTime.now().uptimeNanoseconds },
        sendPing: @escaping (@escaping () -> Void) -> Void = { DispatchQueue.main.async(execute: $0) }
    ) {
        self.store = store
        self.nowNs = nowNs
        self.sendPing = sendPing
    }

    /// Tests only: true when no thread holds the watchdog's lock (NSLock is not recursive, so this is false
    /// when called from inside the lock too).
    func lockIsFreeForTesting() -> Bool {
        guard lock.try() else { return false }
        lock.unlock()
        return true
    }

    /// Call once, on the main thread, after PostHog is set up.
    func start() {
        lock.lock()
        if started { lock.unlock(); return }
        started = true
        lock.unlock()

        reportUnrecoveredStall()

        let center = NotificationCenter.default
        observers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.pause()
        })
        observers.append(center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.resume()
        })
        if UIApplication.shared.applicationState != .background { resume() }
    }

    private func resume() {
        lock.lock()
        defer { lock.unlock() }
        guard timer == nil else { return }
        generation += 1
        pingInFlight = false
        markerWritten = false
        let source = DispatchSource.makeTimerSource(queue: queue)
        source.schedule(deadline: .now() + 1, repeating: 1, leeway: .milliseconds(200))
        source.setEventHandler { [weak self] in self?.tick() }
        timer = source
        source.resume()
    }

    /// Main is responsive enough to deliver this notification, so no stall is in progress; drop any state.
    private func pause() {
        lock.lock()
        timer?.cancel()
        timer = nil
        generation += 1
        pingInFlight = false
        markerWritten = false
        lock.unlock()
        clearMarker()
    }

    /// Store calls run on the watchdog's own serial queue and never under the lock (B341): writing UserDefaults
    /// can wait for the main thread, and main waits for the lock in `pong`. `tick` already runs on that queue, so
    /// a clear asked for by main always lands after a write `tick` is still finishing — no stale marker survives.
    private func clearMarker() {
        queue.async { [store] in store.clear() }
    }

    /// Tests only: waits until store calls already queued have run.
    func drainForTesting() {
        queue.sync {}
    }

    func tick() {
        lock.lock()
        let nowNs = self.nowNs()
        if !pingInFlight {
            pingInFlight = true
            pingSentNs = nowNs
            let token = generation
            lock.unlock()
            sendPing { [weak self] in self?.pong(token: token) }
            return
        }
        let stalledMs = Int((nowNs &- pingSentNs) / 1_000_000)
        var marker: MainStallMarker?
        if stalledMs >= Self.thresholdMs {
            let now = Date().timeIntervalSince1970
            if !markerWritten {
                markerWritten = true
                markerStartedAt = now - TimeInterval(stalledMs) / 1000
            }
            marker = MainStallMarker(startedAt: markerStartedAt, lastSeenAt: now, appVersion: Self.appVersion())
        }
        lock.unlock()
        // B341: writing UserDefaults can wait for the main thread, and main (answering the ping) waits for this lock.
        if let marker { store.write(marker) }
    }

    /// Runs on main when it finally answers a ping.
    private func pong(token: Int) {
        lock.lock()
        guard token == generation, pingInFlight else { lock.unlock(); return }
        let stalledMs = Int((nowNs() &- pingSentNs) / 1_000_000)
        pingInFlight = false
        let wasMarked = markerWritten
        markerWritten = false
        lock.unlock()
        if wasMarked { clearMarker() }
        if wasMarked, stalledMs >= Self.thresholdMs {
            queue.async { [weak self] in self?.report(stallMs: stalledMs, recovered: true, appVersion: Self.appVersion()) }
        }
    }

    private func reportUnrecoveredStall() {
        let defaults = UserDefaults.standard
        let stored = defaults.dictionary(forKey: Self.markerKey)
        defaults.removeObject(forKey: Self.markerKey)
        guard let marker = stored.flatMap(MainStallMarker.init(dictionary:)) else { return }
        let ms = marker.knownDurationMs
        guard ms >= Self.thresholdMs else { return }
        queue.async { [weak self] in self?.report(stallMs: ms, recovered: false, appVersion: marker.appVersion) }
    }

    private func report(stallMs: Int, recovered: Bool, appVersion: String) {
        lock.lock()
        guard reported < Self.maxEventsPerLaunch else { lock.unlock(); return }
        reported += 1
        lock.unlock()
        PostHogSDK.shared.capture(
            "ios_main_stall",
            properties: [
                "stall_ms": min(stallMs, 3_600_000),
                "app_version": appVersion,
                "recovered": recovered,
            ]
        )
    }

    private static func appVersion() -> String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "?"
        let build = info?["CFBundleVersion"] as? String ?? "?"
        return MetricKitStackFlattener.safeLabel("\(short)(\(build))", limit: 40)
    }
}

/// Where the stall marker lives. Writing UserDefaults posts `didChangeNotification` synchronously, and an observer
/// registered on the main queue makes that post WAIT for main — so the watchdog must never call a store while it
/// holds its lock (B341).
protocol MainStallMarkerStore: AnyObject {
    func write(_ marker: MainStallMarker)
    func clear()
}

final class UserDefaultsMainStallMarkerStore: MainStallMarkerStore {
    func write(_ marker: MainStallMarker) {
        UserDefaults.standard.set(marker.dictionary, forKey: MainThreadStallWatchdog.markerKey)
    }

    func clear() {
        UserDefaults.standard.removeObject(forKey: MainThreadStallWatchdog.markerKey)
    }
}

/// What is persisted while main is stalled. Pure so it tests without UserDefaults or timers.
struct MainStallMarker: Equatable {
    var startedAt: TimeInterval
    var lastSeenAt: TimeInterval
    var appVersion: String

    var knownDurationMs: Int {
        Int(max(0, min(86_400, lastSeenAt - startedAt)) * 1000)
    }

    var dictionary: [String: Any] {
        ["started_at": startedAt, "last_seen_at": lastSeenAt, "app_version": appVersion]
    }

    init(startedAt: TimeInterval, lastSeenAt: TimeInterval, appVersion: String) {
        self.startedAt = startedAt
        self.lastSeenAt = lastSeenAt
        self.appVersion = appVersion
    }

    init?(dictionary: [String: Any]) {
        guard let started = dictionary["started_at"] as? Double,
              let seen = dictionary["last_seen_at"] as? Double else { return nil }
        self.init(startedAt: started, lastSeenAt: seen, appVersion: dictionary["app_version"] as? String ?? "?")
    }
}

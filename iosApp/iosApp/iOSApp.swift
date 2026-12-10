import SwiftUI
import ComposeApp
import PostHog

/// Feeds the OS's real-time memory-pressure events into the shared Kotlin memory tier
/// (`AppMemory`): warning/critical escalate (and trim every registered cache), normal
/// relaxes. This is the dynamic half of the iOS probe — the static half is
/// ProcessInfo.physicalMemory read Kotlin-side. os_proc_available_memory() needs a
/// cinterop the shared framework doesn't have, so the event source lives here in Swift.
private final class MemoryPressureObserver {
    static let shared = MemoryPressureObserver()
    private var source: DispatchSourceMemoryPressure?

    func start() {
        guard source == nil else { return }
        let source = DispatchSource.makeMemoryPressureSource(
            eventMask: [.normal, .warning, .critical],
            queue: .main
        )
        source.setEventHandler {
            let event = source.data
            if !event.intersection([.warning, .critical]).isEmpty {
                AppMemory.shared.onPressure()
            } else if event.contains(.normal) {
                AppMemory.shared.onRelax()
            }
        }
        source.activate()
        self.source = source
    }
}

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(OrientationLockAppDelegate.self) private var appDelegate
    @Environment(\.scenePhase) private var scenePhase

    init() {
        #if DEBUG
        // stdout is block-buffered when attached to `devicectl --console` (not a TTY), so the last
        // few KB of logs — the ones that matter when the app hangs and gets SIGKILLed — were lost.
        setvbuf(stdout, nil, _IOLBF, 0)
        #endif
        // QA lab (`TUVORA_QA_LAB=1` in the environment, set by the lab's simulator launches): NO telemetry at all.
        // The SDK is never set up and no sink is registered, so nothing is queued or sent; the Kotlin service runs
        // silent (IosTelemetry.start reads the same flag).
        let qaLab = IosTelemetry.shared.isQaLab
        // PostHog: crash autocapture, event scrubbing and the diagnostics consent switch
        // (TuvoraTelemetry.swift, shared with the Apple TV app).
        if !qaLab { TuvoraTelemetry.start() }
        // Sentry crash + freeze reports, same switch (TuvoraCrashReporting.swift, shared with the Apple TV app).
        // After PostHog: Sentry's crash handler chains to the one installed before it, so both still see a crash.
        TuvoraCrashReporting.start(qaLab: qaLab)
        // Playback telemetry (Apple lane): the QA mirror sink (only with -TUVORA_QA 1) and the memory probe are
        // registered BEFORE the Kotlin service starts: its host reads the mirror switch once, at creation.
        TuvoraQaLog.installIfRequested()
        AppleTelemetryBridge.shared.registerMemoryProbe(probe: AppleMemoryProbeImpl())
        // Ask: the in-app browser, the loopback listener and CryptoKit, registered before any sign-in or pairing can start.
        registerAssistantBridges()
        // Telemetry v2: the Kotlin service and its crash hook come up first, before any other shared code runs.
        IosTelemetry.shared.start()
        // Lets shared Kotlin code capture without linking a PostHog SDK into the framework.
        // Registered before any shared code can run, so no early event is dropped. Only the Kotlin
        // telemetry service calls these (send policy, consent, support code, trail live there).
        if !qaLab {
            AnalyticsSink.shared.register { event, properties in
                PostHogSDK.shared.capture(event, properties: properties)
            }
            // A recovered crash keeps the time it happened, not the time it was sent.
            AnalyticsSink.shared.registerTimed { event, properties, atEpochMs in
                PostHogSDK.shared.capture(
                    event,
                    properties: properties,
                    timestamp: Date(timeIntervalSince1970: TimeInterval(atEpochMs.int64Value) / 1000.0)
                )
            }
            AnalyticsSink.shared.registerSuperProperties { properties in
                PostHogSDK.shared.register(properties as [String: Any])
            }
            AnalyticsSink.shared.registerFlush {
                PostHogSDK.shared.flush()
            }
        }
        IosTelemetry.shared.onSdkReady()
        // Unclean-exit marker, memory-warning counter, playback breadcrumbs. After onSdkReady: it may report the previous run.
        AppleRunLifecycle.shared.start()
        Task.detached(priority: .utility) {
            // Off Main; the Kotlin side has its own deadline and never throws.
            try? await IosTelemetry.shared.sendPendingCrash()
        }
        // Registered next to the AnalyticsSink bridge, before shared code can allocate:
        // pressure events trim the Kotlin-side budget registry from the very first screen.
        MemoryPressureObserver.shared.start()

        if #available(iOS 14.0, *), !qaLab {
            // MetricKit supplies delayed hangs and resource failures that exception
            // autocapture cannot observe. The singleton remains subscribed for app life.
            MetricKitReliabilityReporter.shared.start()
            // Complements MetricKit with a live main-thread stall breadcrumb (B302); same gate as the reporter.
            MainThreadStallWatchdog.shared.start()
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .preferredColorScheme(.dark)
                .onOpenURL { url in
                    AppUrlBridgeKt.handleAppUrl(url: url.absoluteString)
                }
                // session_health goes out when the app leaves the foreground (Telemetry v2).
                .onChange(of: scenePhase) { phase in
                    switch phase {
                    case .active: IosTelemetry.shared.onForeground()
                    case .background: IosTelemetry.shared.onBackground()
                    default: break
                    }
                }
        }
    }
}

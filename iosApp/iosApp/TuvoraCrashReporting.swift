import Foundation
import Sentry

/// Sentry crash and app-hang reporting for both Apple apps (the Apple TV app compiles this same file, like
/// TuvoraTelemetry.swift), next to PostHog and behind the same diagnostics switch. Mirrors the Android/desktop
/// setup (`SentryInitializer.configureCollection`): errors only, no PII, no screenshots or view hierarchy, no
/// tracing, no network breadcrumbs, freezes reported.
enum TuvoraCrashReporting {
    /// Client keys for `hastkari/tuvora-tvos` and `hastkari/tuvora-ios`: one Sentry project per app. Public by
    /// design (they only allow sending events) and shipped in the binary like the PostHog project token.
    #if os(tvOS)
    static let dsn = "https://d50fc44dc613fdd8d4b042ec86d3c7a3@o4512577037598720.ingest.us.sentry.io/4512577099923456"
    static let platformTag = "tvos"
    #else
    static let dsn = "https://ffa7c523c5c5132accb3976d79d00d42@o4512577037598720.ingest.us.sentry.io/4512577286504448"
    static let platformTag = "ios"
    #endif

    /// A main thread blocked this long is reported as an app hang. 5 s matches Android's ANR threshold, so a
    /// "freeze" means the same thing on every platform; the SDK default (2 s) would also count short stalls
    /// against the shared 5k/month quota.
    static let appHangTimeout: TimeInterval = 5

    static let maxBreadcrumbs: UInt = 50

    /// Whether Sentry should be running. Debug builds stay silent unless a run asks for it (`-sentryDebug`),
    /// like Android, where only CI release builds carry the DSN. The QA lab never reports.
    static func shouldRun(consent: Bool, qaLab: Bool, isDebugBuild: Bool, debugOverride: Bool) -> Bool {
        guard consent, !qaLab else { return false }
        return !isDebugBuild || debugOverride
    }

    /// Everything Sentry collects is decided here, so a test can pin it.
    static func configure(_ options: Options, release: String, environment: String) {
        options.dsn = dsn
        options.releaseName = release
        options.environment = environment
        options.sendDefaultPii = false
        options.maxBreadcrumbs = maxBreadcrumbs
        // Crashes and freezes: the point of this SDK.
        options.enableCrashHandler = true
        options.enableAppHangTracking = true
        options.appHangTimeoutInterval = appHangTimeout
        // Heuristic "probably killed" reports: PostHog's unclean-exit marker already covers these, and Android
        // doesn't send its low-memory kills to Sentry either.
        options.enableWatchdogTerminationTracking = false
        #if os(iOS)
        // MetricKit already feeds PostHog's aggregate crash/hang counts on iPhone; Sentry reports its own.
        options.enableMetricKit = false
        #endif
        // No performance data, no network recording, no screen capture.
        options.tracesSampleRate = 0
        options.enableAutoPerformanceTracing = false
        options.enableUserInteractionTracing = false
        options.enableNetworkTracking = false
        options.enableFileIOTracing = false
        options.enableCoreDataTracing = false
        options.enableNetworkBreadcrumbs = false
        options.enableCaptureFailedRequests = false
        options.enableSwizzling = false
        options.attachScreenshot = false
        options.attachViewHierarchy = false
        options.beforeSend = { event in
            // The switch can be turned off while events sit in the queue.
            guard TuvoraTelemetry.crashReportsEnabled() else { return nil }
            return scrub(event)
        }
        options.beforeBreadcrumb = { crumb in
            crumb.message = crumb.message.map(TuvoraTelemetry.sanitizedString)
            if let data = crumb.data {
                crumb.data = data.mapValues { value in (value as? String).map(TuvoraTelemetry.sanitizedString) ?? value }
            }
            return crumb
        }
    }

    /// No user or request, and URLs, credentials and tokens removed from messages: the same scrubbing PostHog
    /// events get.
    static func scrub(_ event: Event) -> Event? {
        event.user = nil
        event.request = nil
        event.serverName = nil
        if let message = event.message {
            event.message = SentryMessage(formatted: TuvoraTelemetry.sanitizedString(message.formatted))
        }
        event.exceptions?.forEach { exception in
            exception.value = exception.value.map(TuvoraTelemetry.sanitizedString)
        }
        event.breadcrumbs?.forEach { crumb in
            crumb.message = crumb.message.map(TuvoraTelemetry.sanitizedString)
        }
        return event
    }

    // MARK: - Lifecycle

    private static var running = false
    private static var observer: NSObjectProtocol?

    /// Starts Sentry when allowed and follows the diagnostics switch while the app runs.
    static func start(qaLab: Bool) {
        apply(qaLab: qaLab)
        guard observer == nil, !qaLab else { return }
        observer = NotificationCenter.default.addObserver(
            forName: UserDefaults.didChangeNotification,
            object: nil,
            queue: .main
        ) { _ in apply(qaLab: qaLab) }
    }

    private static func apply(qaLab: Bool) {
        #if DEBUG
        let isDebugBuild = true
        #else
        let isDebugBuild = false
        #endif
        let wanted = shouldRun(
            consent: TuvoraTelemetry.crashReportsEnabled(),
            qaLab: qaLab,
            isDebugBuild: isDebugBuild,
            debugOverride: ProcessInfo.processInfo.arguments.contains("-sentryDebug")
        )
        if wanted && !running {
            let info = Bundle.main.infoDictionary ?? [:]
            let bundleId = Bundle.main.bundleIdentifier ?? "com.tuvora.media"
            let version = info["CFBundleShortVersionString"] as? String ?? "0"
            let build = info["CFBundleVersion"] as? String ?? "0"
            SentrySDK.start { options in
                configure(
                    options,
                    release: "\(bundleId)@\(version)+\(build)",
                    environment: isDebugBuild ? "debug" : "production"
                )
            }
            SentrySDK.configureScope { scope in
                scope.setTag(value: platformTag, key: "app.platform")
            }
            running = true
        } else if !wanted && running {
            SentrySDK.close()
            running = false
        }
    }
}

import Sentry
import XCTest
#if os(tvOS)
@testable import TuvoraTV
#else
@testable import Tuvora
#endif

/// Pins what the Apple apps' Sentry setup collects (shared by the iPhone and Apple TV targets). The published privacy policy describes this list: a flag
/// flipped here (screenshots, tracing, network breadcrumbs, PII) would make the policy untrue.
final class TuvoraCrashReportingTests: XCTestCase {
    private func configured() -> Options {
        let options = Options()
        TuvoraCrashReporting.configure(options, release: "com.tuvora.media@1.0.0+1", environment: "production")
        return options
    }

    func testCollectsCrashesAndFreezesOnly() {
        let options = configured()
        XCTAssertTrue(options.enableCrashHandler)
        XCTAssertTrue(options.enableAppHangTracking)
        XCTAssertEqual(options.appHangTimeoutInterval, 5, "a freeze is 5 s, as an Android ANR")
        XCTAssertFalse(options.enableWatchdogTerminationTracking)
        XCTAssertEqual(options.tracesSampleRate?.doubleValue ?? 0, 0)
        XCTAssertFalse(options.enableAutoPerformanceTracing)
        XCTAssertFalse(options.enableNetworkTracking)
        XCTAssertFalse(options.enableNetworkBreadcrumbs)
        XCTAssertFalse(options.enableCaptureFailedRequests)
        XCTAssertFalse(options.enableSwizzling)
        XCTAssertEqual(options.maxBreadcrumbs, 50)
    }

    func testSendsNoPersonalDataOrScreenCapture() {
        let options = configured()
        XCTAssertFalse(options.sendDefaultPii)
        XCTAssertFalse(options.attachScreenshot)
        XCTAssertFalse(options.attachViewHierarchy)
        XCTAssertEqual(options.dsn, TuvoraCrashReporting.dsn)
        XCTAssertEqual(options.releaseName, "com.tuvora.media@1.0.0+1")
        #if os(iOS)
        XCTAssertFalse(options.enableMetricKit, "PostHog owns MetricKit on iPhone")
        #endif
    }

    func testScrubRemovesUserRequestAndCredentials() {
        let event = Event(level: .error)
        event.user = User(userId: "installation-id")
        event.serverName = "living-room"
        event.message = SentryMessage(formatted: "open http://portal.example:8080/get.php?username=u&password=p failed")
        let exception = Exception(value: "token=abc123 rejected", type: "PlaylistError")
        event.exceptions = [exception]

        let scrubbed = TuvoraCrashReporting.scrub(event)

        XCTAssertNil(scrubbed?.user)
        XCTAssertNil(scrubbed?.request)
        XCTAssertNil(scrubbed?.serverName)
        XCTAssertEqual(scrubbed?.message?.formatted, "open [REDACTED_URL] failed")
        XCTAssertEqual(scrubbed?.exceptions?.first?.value, "token=[REDACTED] rejected")
        XCTAssertEqual(scrubbed?.exceptions?.first?.type, "PlaylistError", "the error type stays readable")
    }

    func testRunsOnlyWithConsentOutsideTheLabAndInReleaseBuilds() {
        typealias C = TuvoraCrashReporting
        XCTAssertTrue(C.shouldRun(consent: true, qaLab: false, isDebugBuild: false, debugOverride: false))
        XCTAssertFalse(C.shouldRun(consent: false, qaLab: false, isDebugBuild: false, debugOverride: false), "switch off")
        XCTAssertFalse(C.shouldRun(consent: true, qaLab: true, isDebugBuild: false, debugOverride: true), "QA lab")
        XCTAssertFalse(C.shouldRun(consent: true, qaLab: false, isDebugBuild: true, debugOverride: false), "debug build")
        XCTAssertTrue(C.shouldRun(consent: true, qaLab: false, isDebugBuild: true, debugOverride: true), "-sentryDebug")
        XCTAssertFalse(C.shouldRun(consent: false, qaLab: false, isDebugBuild: true, debugOverride: true), "override never beats consent")
    }

    // MARK: TUVORA-ANDROID-TV-R parity: the native-player black box ring

    func testNativePlayerRingKeepsTheLastEightLinesAndFoldsRepeats() {
        typealias P = TuvoraCrashReporting.NativePlayer
        var ring: [P.Entry] = []
        for i in 1...10 { ring = P.appending("line \(i)", to: ring) }
        ring = P.appending("line 10", to: ring)
        ring = P.appending("line 10", to: ring)
        XCTAssertEqual(ring.count, 8, "bounded")
        XCTAssertEqual(ring.first?.line, "line 3", "oldest dropped")
        XCTAssertEqual(ring.last, P.Entry(line: "line 10", count: 3), "repeat folded")
        XCTAssertEqual(P.contextLines(ring).last, "line 10 (x3)")
    }

    func testMpvLevelNamesMapToClientLevels() {
        typealias P = TuvoraCrashReporting.NativePlayer
        XCTAssertEqual(P.mpvLevel("fatal"), 10)
        XCTAssertEqual(P.mpvLevel("error"), 20)
        XCTAssertEqual(P.mpvLevel("warn"), 30)
        XCTAssertEqual(P.mpvLevel("v"), 50, "verbose is never kept")
    }
}

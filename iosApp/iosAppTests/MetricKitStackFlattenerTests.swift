import XCTest
@testable import Tuvora

final class MetricKitStackFlattenerTests: XCTestCase {
    private func frame(
        _ name: String, _ uuid: String = "AAAA-1111", offset: Int = 1, samples: Int = 1, sub: [[String: Any]] = []
    ) -> [String: Any] {
        var f: [String: Any] = [
            "binaryName": name, "binaryUUID": uuid, "offsetIntoBinaryTextSegment": offset,
            "address": 4_000_000_000, "sampleCount": samples,
        ]
        if !sub.isEmpty { f["subFrames"] = sub }
        return f
    }

    private func tree(_ stacks: [[String: Any]]) -> [String: Any] { ["callStacks": stacks] }

    func testAttributedThreadIsChosenOverFirst() {
        let other: [String: Any] = ["threadAttributed": false, "callStackRootFrames": [frame("Other")]]
        let main: [String: Any] = ["threadAttributed": true, "callStackRootFrames": [frame("Tuvora")]]
        let out = MetricKitStackFlattener.flatten(tree: tree([other, main]))
        XCTAssertEqual(out.binaries, "0:Tuvora:AAAA-1111")
    }

    func testFirstStackWhenNoneAttributed() {
        let a: [String: Any] = ["callStackRootFrames": [frame("First")]]
        let b: [String: Any] = ["callStackRootFrames": [frame("Second")]]
        XCTAssertEqual(MetricKitStackFlattener.flatten(tree: tree([a, b])).binaries, "0:First:AAAA-1111")
    }

    func testWalksHottestSubFrameAndReportsInnermostFirst() {
        let cold = frame("Cold", "C", offset: 9, samples: 1)
        let leaf = frame("Leaf", "A1", offset: 3, samples: 7)
        let hot = frame("Hot", "B2", offset: 2, samples: 7, sub: [leaf])
        let root = frame("Root", "C3", offset: 1, samples: 8, sub: [cold, hot])
        let stack: [String: Any] = ["threadAttributed": true, "callStackRootFrames": [root]]
        let out = MetricKitStackFlattener.flatten(tree: tree([stack]))
        XCTAssertEqual(out.frames, "0+3;1+2;2+1")
        XCTAssertEqual(out.binaries, "0:Leaf:A1,1:Hot:B2,2:Root:C3")
        XCTAssertEqual(out.frameCount, 3)
        XCTAssertFalse(out.parseError)
    }

    func testFortyFrameCapKeepsInnermost() {
        var node = frame("Bin", offset: 0)
        for i in 1..<100 { node = frame("Bin", offset: i, sub: [node]) }  // root offset 99 ... leaf offset 0
        let stack: [String: Any] = ["callStackRootFrames": [node]]
        let out = MetricKitStackFlattener.flatten(tree: tree([stack]))
        XCTAssertEqual(out.frameCount, 40)
        XCTAssertTrue(out.frames.hasPrefix("0+0;0+1;"))
        XCTAssertEqual(out.frames.split(separator: ";").count, 40)
    }

    func testBinaryTableDedupesAndNeverIncludesAddress() {
        let inner = frame("Tuvora", "D4", offset: 5)
        let mid = frame("UIKit", "E5", offset: 6, sub: [inner])
        let root = frame("Tuvora", "D4", offset: 7, sub: [mid])
        let out = MetricKitStackFlattener.flatten(tree: tree([["callStackRootFrames": [root]]]))
        XCTAssertEqual(out.binaries, "0:Tuvora:D4,1:UIKit:E5")
        XCTAssertEqual(out.frames, "0+5;1+6;0+7")
        XCTAssertFalse((out.frames + out.binaries).contains("4000000000"))
    }

    func testPathsAreStrippedToLastComponentAndSanitised() {
        XCTAssertEqual(MetricKitStackFlattener.binaryName("/private/var/containers/Bundle/Application/X/Tuvora.app/Tuvora"), "Tuvora")
        XCTAssertEqual(MetricKitStackFlattener.binaryName("libc++ abi?.dylib"), "libc++_abi_.dylib")
        XCTAssertEqual(MetricKitStackFlattener.binaryName(nil), "?")
        XCTAssertEqual(MetricKitStackFlattener.binaryName("///"), "?")
        XCTAssertEqual(MetricKitStackFlattener.binaryUUID("12AB-cd34-zz/.."), "12AB-cd34-")
    }

    func testMalformedInputNeverCrashes() {
        XCTAssertTrue(MetricKitStackFlattener.flatten(jsonData: Data("not json".utf8)).parseError)
        XCTAssertTrue(MetricKitStackFlattener.flatten(jsonData: Data("[1,2]".utf8)).parseError)
        XCTAssertTrue(MetricKitStackFlattener.flatten(tree: [:]).parseError)
        XCTAssertEqual(MetricKitStackFlattener.flatten(tree: [:]).frames, "")
        XCTAssertEqual(MetricKitStackFlattener.flatten(tree: tree([])).frameCount, 0)
        XCTAssertFalse(MetricKitStackFlattener.flatten(tree: tree([])).parseError)
        let bare: [String: Any] = ["callStackRootFrames": [["sampleCount": "x", "subFrames": 3]]]
        let out = MetricKitStackFlattener.flatten(tree: tree([bare]))
        XCTAssertEqual(out.frames, "0+?")
    }

    func testRealJsonRoundTrip() throws {
        let json = #"{"callStacks":[{"threadAttributed":true,"callStackRootFrames":[{"binaryUUID":"AB-1","offsetIntoBinaryTextSegment":10,"binaryName":"Tuvora","address":1,"sampleCount":2,"subFrames":[{"binaryUUID":"CD-2","offsetIntoBinaryTextSegment":20,"binaryName":"UIKitCore","address":2,"sampleCount":2}]}]}]}"#
        let out = MetricKitStackFlattener.flatten(jsonData: Data(json.utf8))
        XCTAssertEqual(out.frames, "0+20;1+10")
        XCTAssertEqual(out.binaries, "0:UIKitCore:CD-2,1:Tuvora:AB-1")
    }

    func testSafeLabelKeepsReasonReadableAndDropsSeparators() {
        XCTAssertEqual(MetricKitStackFlattener.safeLabel("Namespace X, Code 0x8badf00d"), "Namespace X_ Code 0x8badf00d")
        XCTAssertEqual(MetricKitStackFlattener.safeLabel(nil), "")
        XCTAssertEqual(MetricKitStackFlattener.safeLabel(String(repeating: "a", count: 500)).count, 120)
    }

    func testStallMarkerRoundTripAndDuration() {
        let marker = MainStallMarker(startedAt: 1_000, lastSeenAt: 1_004.5, appVersion: "1.2(3)")
        XCTAssertEqual(marker.knownDurationMs, 4_500)
        XCTAssertEqual(MainStallMarker(dictionary: marker.dictionary), marker)
        XCTAssertNil(MainStallMarker(dictionary: ["started_at": 1.0]))
    }
}

/// B341: writing the stall marker posts UserDefaults' change notification, which can wait for the main thread;
/// main, answering the ping, waits for the watchdog's lock. A store call made while holding that lock therefore
/// deadlocks the app for good. The store must only ever be called with the lock free.
final class MainThreadStallWatchdogTests: XCTestCase {
    private final class ProbeStore: MainStallMarkerStore {
        weak var watchdog: MainThreadStallWatchdog?
        var calls: [String] = []
        var calledUnderLock: [String] = []

        func write(_ marker: MainStallMarker) { record("write") }
        func clear() { record("clear") }

        private func record(_ op: String) {
            calls.append(op)
            if watchdog?.lockIsFreeForTesting() == false { calledUnderLock.append(op) }
        }
    }

    func testMarkerStoreIsNeverCalledWhileTheLockIsHeld() {
        let store = ProbeStore()
        var now: UInt64 = 0
        var pings: [() -> Void] = []
        let watchdog = MainThreadStallWatchdog(store: store, nowNs: { now }, sendPing: { pings.append($0) })
        store.watchdog = watchdog

        watchdog.tick()                    // ping sent to main
        XCTAssertEqual(pings.count, 1)
        now = 4_000_000_000                // main silent for 4 s (threshold 3 s)
        watchdog.tick()                    // stall: marker written
        pings[0]()                         // main answers: marker cleared
        watchdog.drainForTesting()

        XCTAssertEqual(store.calls, ["write", "clear"])
        XCTAssertEqual(store.calledUnderLock, [], "marker store called while the watchdog lock was held")
    }
}

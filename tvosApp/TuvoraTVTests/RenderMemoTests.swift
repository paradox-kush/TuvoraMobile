import XCTest
@testable import TuvoraTV

/// TUVORA-TVOS-4 / TVOS-3: the Live TV guide recomputed its visible channel list (a filter over the
/// whole lineup, through the Kotlin bridge) for every use in one redraw — the screen key, the empty
/// check, the list and each row's hold-OK menu — and hung for 12–14 s on a large playlist.
/// The guide now asks a RenderMemo, which computes once per redraw and key.
final class RenderMemoTests: XCTestCase {
    func testSameKeyComputesOnce() {
        let memo = RenderMemo<String, [Int]>()
        var runs = 0
        for _ in 0..<50 { _ = memo.value(for: "all") { runs += 1; return [1, 2, 3] } }
        XCTAssertEqual(1, runs, "fifty reads in one redraw filter the lineup once")
    }

    func testChangedKeyRecomputes() {
        let memo = RenderMemo<String, [Int]>()
        XCTAssertEqual([1], memo.value(for: "all") { [1] })
        XCTAssertEqual([2], memo.value(for: "sports") { [2] }, "another category is never served the old rows")
    }

    func testInvalidateRecomputesWithSameKey() {
        let memo = RenderMemo<String, [Int]>()
        _ = memo.value(for: "all") { [1] }
        memo.invalidate()
        XCTAssertEqual([9], memo.value(for: "all") { [9] }, "a new redraw reads the lineup again")
    }
}

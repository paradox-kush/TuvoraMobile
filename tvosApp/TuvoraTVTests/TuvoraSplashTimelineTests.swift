import XCTest
@testable import TuvoraTV

/// DR-63 Apple TV splash: the timeline matches the README tables, the loop is seamless, and it plays
/// on a cold launch only and never under Reduce Motion.
final class TuvoraSplashTimelineTests: XCTestCase {
    private let eps = 1e-3

    func testPlaysOnColdLaunchOnlyAndNeverUnderReduceMotion() {
        XCTAssertTrue(TuvoraSplashTimeline.plays(coldLaunch: true, reduceMotion: false))
        XCTAssertFalse(TuvoraSplashTimeline.plays(coldLaunch: false, reduceMotion: false), "a profile opening keeps today's splash")
        XCTAssertFalse(TuvoraSplashTimeline.plays(coldLaunch: true, reduceMotion: true))
    }

    func testFrameZeroIsTheCentredSystemSplashTile() {
        let f = TuvoraSplashTimeline.frame(at: 0)
        XCTAssertEqual(f.tileScale, 3.743, accuracy: eps)
        XCTAssertEqual(f.tileCenterX, 542.5, accuracy: eps)
        XCTAssertEqual(f.triangleScale, 1, accuracy: eps)
        XCTAssertEqual(f.letterOpacity, Array(repeating: 0, count: 6))
        XCTAssertEqual(f.letterAccent, Array(repeating: 1, count: 6))
    }

    func testTheTriangleIsPressedThenReturns() {
        XCTAssertEqual(TuvoraSplashTimeline.frame(at: 0.133).triangleScale, 0.84, accuracy: eps)
        XCTAssertEqual(TuvoraSplashTimeline.frame(at: 0.267).triangleScale, 1, accuracy: eps)
    }

    func testTheIntroEndsOnTheLockupInCloud() {
        let f = TuvoraSplashTimeline.frame(at: 0.999)
        XCTAssertEqual(f.tileScale, 1, accuracy: eps)
        XCTAssertEqual(f.tileCenterX, 158, accuracy: eps)
        for n in 0..<6 {
            XCTAssertEqual(f.letterOpacity[n], 1, accuracy: eps)
            XCTAssertEqual(f.letterOffsetX[n], 0, accuracy: eps)
            XCTAssertEqual(f.letterAccent[n], 0, accuracy: eps)
        }
    }

    func testTheLoopSeamMatchesTheEndOfTheIntro() {
        XCTAssertEqual(TuvoraSplashTimeline.frame(at: 1.0), TuvoraSplashTimeline.frame(at: 2.6))
        let mid = TuvoraSplashTimeline.frame(at: 1.8), nextCycle = TuvoraSplashTimeline.frame(at: 3.4)
        for n in 0..<6 { XCTAssertEqual(mid.letterAccent[n], nextCycle.letterAccent[n], accuracy: eps) }
        XCTAssertEqual(TuvoraSplashTimeline.frame(at: 1.0).letterAccent, Array(repeating: 0, count: 6))
    }

    func testTheGlowRunsThroughTheNameInOrder() {
        // Letter n peaks at w + 0.133 into the cycle, w = 0.167 + 0.0833 n.
        let t = TuvoraSplashTimeline.frame(at: 1.0 + 0.300)
        XCTAssertEqual(t.letterAccent[0], 1, accuracy: eps)
        XCTAssertLessThan(t.letterAccent[5], 0.01, "a has not lit yet")
        let a = TuvoraSplashTimeline.frame(at: 1.0 + 0.167 + 0.0833 * 5 + 0.133)
        XCTAssertEqual(a.letterAccent[5], 1, accuracy: eps)
    }

    func testEasingEndsAreFixed() {
        for curve in [CubicBezier.settle, .arrive, .soft] {
            XCTAssertEqual(curve.value(at: 0), 0)
            XCTAssertEqual(curve.value(at: 1), 1)
            XCTAssertEqual(curve.value(at: 0.5), curve.value(at: 0.5))
        }
        XCTAssertEqual(CubicBezier.soft.value(at: 0.5), 0.5, accuracy: eps, "soft is symmetric")
    }
}

import XCTest
@testable import TuvoraTV

/// DR-38: Back goes one level (page that opened it, then the root).
final class SportsBackStackTests: XCTestCase {
    func testBackFromAPageGoesToRoot() {
        var nav = SportsBackStack<String>()
        nav.open("league")
        XCTAssertTrue(nav.back())
        XCTAssertTrue(nav.isAtRoot)
    }
    func testLeagueToFixturesBackReturnsToTheLeagueNotTheRoot() {
        var nav = SportsBackStack<String>()
        nav.open("league"); nav.open("fixtures")
        nav.back()
        XCTAssertEqual("league", nav.top)
        nav.back()
        XCTAssertTrue(nav.isAtRoot)
    }
    func testBackAtRootIsNotHandled() {
        var nav = SportsBackStack<String>()
        XCTAssertFalse(nav.back())
    }
    func testResetLeavesEveryPage() {
        var nav = SportsBackStack<String>()
        nav.open("a"); nav.open("b"); nav.reset()
        XCTAssertTrue(nav.isAtRoot)
    }
}

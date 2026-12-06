import XCTest
@testable import TuvoraTV

/// DR-38: Back goes one level (page that opened it, then the root).
final class SportsBackStackTests: XCTestCase {
    func testBackFromAPageGoesToRoot() {
        var nav = SportsBackStack<String>()
        nav.open("league")
        XCTAssertNotNil(nav.back())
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
        XCTAssertNil(nav.back())
    }
    func testResetLeavesEveryPage() {
        var nav = SportsBackStack<String>()
        nav.open("a"); nav.open("b"); nav.reset()
        XCTAssertTrue(nav.isAtRoot)
    }

    /// A league picked from a category's list remembers that list; Back hands it back so the list reopens.
    func testBackReturnsThePoppedPageSoTheCategoryListCanReopen() {
        enum Page: Equatable { case league(String, from: String?) }
        var nav = SportsBackStack<Page>()
        nav.open(.league("epl", from: "Soccer"))
        XCTAssertEqual(.league("epl", from: "Soccer"), nav.back())
        XCTAssertTrue(nav.isAtRoot)
    }
}

import XCTest
import TuvoraCore
@testable import TuvoraTV

/// B290: Menu out of the add-playlist flow opened on the IPTV tab returns to the IPTV tab (the shared policy, one Boolean).
final class TvAddPlaylistExitTests: XCTestCase {
    func testHubOpenedFlowRootReturnsToHub() {
        XCTAssertTrue(TvAddPlaylistExit.shared.returnsToHub(fromHub: true, atFlowRoot: true))
    }

    func testLaterStepOrSettingsOriginDoesNotReturnToHub() {
        XCTAssertFalse(TvAddPlaylistExit.shared.returnsToHub(fromHub: true, atFlowRoot: false))
        XCTAssertFalse(TvAddPlaylistExit.shared.returnsToHub(fromHub: false, atFlowRoot: true))
    }
}

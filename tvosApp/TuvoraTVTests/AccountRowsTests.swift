import XCTest
@testable import TuvoraTV

/// DR-44: a local or anonymous profile gets a Sign in row above "Sources on this device".
final class AccountRowsTests: XCTestCase {
    func testLocalProfileShowsSignInAboveDeviceSources() {
        XCTAssertEqual([.signIn, .deviceSources], AccountRows.rows(.localOrAnonymous))
    }
    func testSignedInProfileHasNoSignInRow() {
        XCTAssertEqual([.deviceSources], AccountRows.rows(.signedIn))
    }
    func testWhileLoadingThereIsNoSignInRow() {
        XCTAssertEqual([.deviceSources], AccountRows.rows(.loading))
    }
}

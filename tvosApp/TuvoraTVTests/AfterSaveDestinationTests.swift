import XCTest
@testable import TuvoraTV

/// DR-40: an added playlist lands on its Live TV; an edit returns to the list.
final class AfterSaveDestinationTests: XCTestCase {
    func testAddingLandsOnTheNewPlaylistsLiveTv() {
        XCTAssertEqual(.liveTv(accountId: "b"), AfterSaveDestination.forSave(editing: false, idsBefore: ["a"], idsAfter: ["a", "b"]))
    }
    func testAddingTheFirstPlaylistLandsOnIt() {
        XCTAssertEqual(.liveTv(accountId: "a"), AfterSaveDestination.forSave(editing: false, idsBefore: [], idsAfter: ["a"]))
    }
    func testEditingGoesBack() {
        XCTAssertEqual(.back, AfterSaveDestination.forSave(editing: true, idsBefore: ["a"], idsAfter: ["a"]))
    }
    func testAddThatCreatedNothingNewGoesBack() {
        XCTAssertEqual(.back, AfterSaveDestination.forSave(editing: false, idsBefore: ["a"], idsAfter: ["a"]))
    }
    func testSetupCodeFinishOpensLiveTvOfTheKey() {
        XCTAssertEqual(.liveTv(accountId: "k9"), AfterSaveDestination.forSetupCode(openKey: "k9"))
        XCTAssertEqual(.back, AfterSaveDestination.forSetupCode(openKey: nil))
    }
}

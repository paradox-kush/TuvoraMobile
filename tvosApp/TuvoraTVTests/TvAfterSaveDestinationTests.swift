import XCTest
@testable import TuvoraTV

/// DR-40: an added playlist lands on its Live TV; an edit returns to the list.
final class TvAfterSaveDestinationTests: XCTestCase {
    func testAddingLandsOnTheNewPlaylistsLiveTv() {
        XCTAssertEqual(.liveTv(accountId: "b"), TvAfterSaveDestination.forSave(editing: false, idsBefore: ["a"], idsAfter: ["a", "b"]))
    }
    func testAddingTheFirstPlaylistLandsOnIt() {
        XCTAssertEqual(.liveTv(accountId: "a"), TvAfterSaveDestination.forSave(editing: false, idsBefore: [], idsAfter: ["a"]))
    }
    func testEditingGoesBack() {
        XCTAssertEqual(.back, TvAfterSaveDestination.forSave(editing: true, idsBefore: ["a"], idsAfter: ["a"]))
    }
    func testAddThatCreatedNothingNewGoesBack() {
        XCTAssertEqual(.back, TvAfterSaveDestination.forSave(editing: false, idsBefore: ["a"], idsAfter: ["a"]))
    }
    func testSetupCodeFinishOpensLiveTvOfTheKey() {
        XCTAssertEqual(.liveTv(accountId: "k9"), TvAfterSaveDestination.forSetupCode(openKey: "k9"))
        XCTAssertEqual(.back, TvAfterSaveDestination.forSetupCode(openKey: nil))
    }

    func testSelectsOnceTheHubHoldsThePlaylist() {
        XCTAssertEqual(.select, HubSelectionWait.decide(hubAccountIds: ["a", "k9"], target: "k9", waitedMs: 0))
    }
    func testWaitsWhileTheHubDoesNotHoldItYet() {
        XCTAssertEqual(.wait, HubSelectionWait.decide(hubAccountIds: ["a"], target: "k9", waitedMs: 0))
    }
    func testGivesUpAtTheLimit() {
        XCTAssertEqual(.giveUp, HubSelectionWait.decide(hubAccountIds: ["a"], target: "k9", waitedMs: HubSelectionWait.limitMs))
    }
    func testAPlaylistThatArrivesAtTheLimitIsStillSelected() {
        XCTAssertEqual(.select, HubSelectionWait.decide(hubAccountIds: ["k9"], target: "k9", waitedMs: HubSelectionWait.limitMs))
    }
}

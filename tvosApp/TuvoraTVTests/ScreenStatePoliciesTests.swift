import XCTest
@testable import TuvoraTV

final class ScreenStatePoliciesTests: XCTestCase {
    private func folder(hasFolder: Bool = true, isLoading: Bool = false, tabs: Int = 0, tabLoading: Bool = false,
                        items: Bool = false, error: Bool = false) -> FolderScreenPhase {
        FolderScreenPhase.resolve(hasFolder: hasFolder, isLoading: isLoading, tabCount: tabs, anyTabLoading: tabLoading, anyItems: items, anyTabError: error)
    }

    func testFolderWithNoSourcesIsEmptyNotBlank() {
        XCTAssertEqual(folder(tabs: 0), .empty)
        XCTAssertEqual(folder(tabs: 1), .empty)
    }
    func testFolderStillLoadingStaysContent() {
        XCTAssertEqual(folder(isLoading: true), .content)
        XCTAssertEqual(folder(tabs: 1, tabLoading: true), .content)
    }
    func testFolderWithItemsOrATabErrorShowsContent() {
        XCTAssertEqual(folder(tabs: 1, items: true), .content)
        XCTAssertEqual(folder(tabs: 1, error: true), .content)
    }
    func testMissingFolderIsLoadingThenNotFound() {
        XCTAssertEqual(folder(hasFolder: false, isLoading: true), .loading)
        XCTAssertEqual(folder(hasFolder: false, isLoading: false), .notFound)
    }

    private func match(_ p: Bool = true, matching: Bool = false, failed: Bool = false, groups: Bool = false) -> MatchSheetPhase {
        MatchSheetPhase.resolve(hasPlaylists: p, matching: matching, failed: failed, hasGroups: groups)
    }
    func testMatchSheetPhases() {
        XCTAssertEqual(match(false), .noPlaylists)
        XCTAssertEqual(match(matching: true), .finding)
        XCTAssertEqual(match(failed: true), .failed)
        XCTAssertEqual(match(), .none)
        XCTAssertEqual(match(matching: true, groups: true), .results)
    }
    func testDeadlineFailsOnlyWhenNothingMatched() {
        XCTAssertTrue(MatchSheetPhase.failsAtDeadline(hasGroups: false))
        XCTAssertFalse(MatchSheetPhase.failsAtDeadline(hasGroups: true))
    }

    private func feed(targets: Bool = true, content: Bool = false, loading: Bool = false, failed: Bool = false) -> SportsFeedPhase {
        SportsFeedPhase.resolve(hasTargets: targets, hasContent: content, loading: loading, failed: failed)
    }
    func testSportsFeedFailedWithNothingHeldOffersRetry() {
        XCTAssertEqual(feed(failed: true), .failed)
        XCTAssertTrue(SportsFeedPhase.retryForcesFetch(.failed))
    }
    func testSportsFeedWithDataIsLoadedEvenIfARefreshFailed() {
        XCTAssertEqual(feed(content: true, failed: true), .loaded)
        XCTAssertEqual(feed(content: true, loading: true), .loaded)
    }
    func testSportsFeedLoadingThenIdleWhenNothingFollowed() {
        XCTAssertEqual(feed(loading: true), .loading)
        XCTAssertEqual(feed(targets: false, failed: true), .idle)
        XCTAssertEqual(feed(), .loaded, "a finished fetch with nothing to draw is empty, not a spinner")
        XCTAssertFalse(SportsFeedPhase.retryForcesFetch(.loading))
    }
    func testSportsNilStateEndsAtTheLoadDeadline() {
        XCTAssertFalse(LoadDeadline.hasTimedOut(elapsed: 19, deadline: LoadDeadline.defaultSeconds))
        XCTAssertTrue(LoadDeadline.hasTimedOut(elapsed: 20, deadline: LoadDeadline.defaultSeconds))
    }

    func testLoadDeadlineDefaultsToTwentySeconds() {
        XCTAssertEqual(LoadDeadline.seconds(arguments: []), 20)
        XCTAssertEqual(LoadDeadline.seconds(arguments: ["-smokeLoadDeadline"]), 20, "a missing value falls back")
        XCTAssertEqual(LoadDeadline.seconds(arguments: ["-smokeLoadDeadline", "nope"]), 20)
    }
    func testLoadDeadlineSmokeOverrideAppliesInDebugSimulatorOnly() {
        #if DEBUG && targetEnvironment(simulator)
        XCTAssertEqual(LoadDeadline.seconds(arguments: ["-smokeLoadDeadline", "3"]), 3)
        XCTAssertEqual(LoadDeadline.seconds(arguments: ["-smokeLoadDeadline", "0"]), 20, "zero is not a deadline")
        #endif
    }
    func testLoadTimesOutAtTheDeadlineNotBefore() {
        XCTAssertFalse(LoadDeadline.hasTimedOut(elapsed: 19.9, deadline: 20))
        XCTAssertTrue(LoadDeadline.hasTimedOut(elapsed: 20, deadline: 20))
    }

    func testSettingsRailEntryRedirectsToSelectedCategory() {
        XCTAssertTrue(SettingsRailEntry.redirect(previous: nil, landed: "advanced", selected: "account"), "entering on another row goes to the selected one")
        XCTAssertFalse(SettingsRailEntry.redirect(previous: nil, landed: "account", selected: "account"), "already on the selected row")
        XCTAssertFalse(SettingsRailEntry.redirect(previous: "account", landed: "profiles", selected: "account"), "browsing the rail is left alone")
    }
}

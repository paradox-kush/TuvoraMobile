import XCTest
@testable import Tuvora

/// DR-40: a playlist added in the Settings cover lands on the IPTV tab; closing the cover must not restore the old tab.
/// DR-55: an off-bar tab (Settings always; Library while Ask holds slot 3) opens as a cover; Ask is never selected.
final class TabActivationPolicyTests: XCTestCase {
    private let settingsOnly: Set<NuvioAppTab> = [.settings]
    private let askInBar: Set<NuvioAppTab> = [.settings, .library]

    func testActivatingATabUnderTheSettingsCoverClosesItAndKeepsTheTab() {
        let before = TabActivationState(selectedTab: .home, tabBeforeCover: .home, cover: .settings)
        let next = TabActivationPolicy.activate(.iptv, isAppReady: true, offBar: settingsOnly, state: before)
        XCTAssertEqual(next.selectedTab, .iptv)
        XCTAssertEqual(next.tabBeforeCover, .iptv, "dismissing the cover restores this tab")
        XCTAssertNil(next.cover)
    }

    func testActivatingATabWithoutTheCoverOnlySelectsIt() {
        let before = TabActivationState(selectedTab: .home, tabBeforeCover: .library, cover: nil)
        let next = TabActivationPolicy.activate(.iptv, isAppReady: true, offBar: settingsOnly, state: before)
        XCTAssertEqual(next, TabActivationState(selectedTab: .iptv, tabBeforeCover: .library, cover: nil))
    }

    func testNothingChangesBeforeTheAppIsReady() {
        let before = TabActivationState(selectedTab: .home, tabBeforeCover: .home, cover: .settings)
        XCTAssertEqual(TabActivationPolicy.activate(.iptv, isAppReady: false, offBar: settingsOnly, state: before), before)
    }

    func testSettingsOpensAsACoverOverTheSelectedTab() {
        let before = TabActivationState(selectedTab: .sports, tabBeforeCover: .home, cover: nil)
        let next = TabActivationPolicy.activate(.settings, isAppReady: true, offBar: settingsOnly, state: before)
        XCTAssertEqual(next, TabActivationState(selectedTab: .sports, tabBeforeCover: .sports, cover: .settings))
    }

    func testLibraryOffTheBarOpensAsACoverAndKeepsTheSelectedTab() {
        let before = TabActivationState(selectedTab: .sports, tabBeforeCover: .home, cover: nil)
        let next = TabActivationPolicy.activate(.library, isAppReady: true, offBar: askInBar, state: before)
        XCTAssertEqual(next, TabActivationState(selectedTab: .sports, tabBeforeCover: .sports, cover: .library))
    }

    func testLibraryInTheBarIsSelectedLikeAnyTab() {
        let before = TabActivationState(selectedTab: .sports, tabBeforeCover: .home, cover: nil)
        let next = TabActivationPolicy.activate(.library, isAppReady: true, offBar: settingsOnly, state: before)
        XCTAssertEqual(next.selectedTab, .library)
        XCTAssertNil(next.cover)
    }

    func testSwappingOneCoverForAnotherKeepsTheTabUnderBoth() {
        let before = TabActivationState(selectedTab: .iptv, tabBeforeCover: .iptv, cover: .settings)
        let next = TabActivationPolicy.activate(.library, isAppReady: true, offBar: askInBar, state: before)
        XCTAssertEqual(next, TabActivationState(selectedTab: .iptv, tabBeforeCover: .iptv, cover: .library))
    }

    func testWhenLibraryReturnsToTheBarItsCoverClosesOntoTheLibraryTab() {
        let before = TabActivationState(selectedTab: .sports, tabBeforeCover: .sports, cover: .library)
        let next = TabActivationPolicy.reconcile(before, offBar: settingsOnly)
        XCTAssertEqual(next, TabActivationState(selectedTab: .library, tabBeforeCover: .library, cover: nil))
    }

    func testWhenLibraryLeavesTheBarItIsNeverLeftSelected() {
        let before = TabActivationState(selectedTab: .library, tabBeforeCover: .library, cover: .settings)
        let next = TabActivationPolicy.reconcile(before, offBar: askInBar)
        XCTAssertEqual(next, TabActivationState(selectedTab: .home, tabBeforeCover: .home, cover: .settings))
    }

    // MARK: - Bar selection (DR-55 §4)

    func testAskOpensTheSheetAndLeavesTheSelectedTab() {
        XCTAssertEqual(
            BarSelectionPolicy.outcome(.ask, selectedTab: .sports, isAppReady: true, suppressesProfileSelection: false),
            .openAsk
        )
    }

    func testAskDoesNothingBeforeTheAppIsReady() {
        XCTAssertEqual(
            BarSelectionPolicy.outcome(.ask, selectedTab: .home, isAppReady: false, suppressesProfileSelection: false),
            .ignore
        )
    }

    func testTheSelectedTabAgainScrollsToTop() {
        XCTAssertEqual(
            BarSelectionPolicy.outcome(.tab(.search), selectedTab: .search, isAppReady: true, suppressesProfileSelection: false),
            .reselect(.search)
        )
    }

    func testAnotherTabIsSelectedOnlyOnceReadyExceptHome() {
        XCTAssertEqual(BarSelectionPolicy.outcome(.tab(.iptv), selectedTab: .home, isAppReady: true, suppressesProfileSelection: false), .select(.iptv))
        XCTAssertEqual(BarSelectionPolicy.outcome(.tab(.iptv), selectedTab: .home, isAppReady: false, suppressesProfileSelection: false), .ignore)
        XCTAssertEqual(BarSelectionPolicy.outcome(.tab(.home), selectedTab: .iptv, isAppReady: false, suppressesProfileSelection: false), .select(.home))
    }

    func testAProfileLongPressSuppressesTheProfileSelection() {
        XCTAssertEqual(
            BarSelectionPolicy.outcome(.tab(.settings), selectedTab: .home, isAppReady: true, suppressesProfileSelection: true),
            .ignore
        )
    }

    // MARK: - Published layout

    func testThePublishedBarIsParsedAndLibraryIsOffItWhileAskHoldsSlot3() {
        let layout = NativeBarLayout.parse(items: "Home,Search,Ask,Iptv,Sports", cornerLibrary: true)
        XCTAssertEqual(layout.items, [.tab(.home), .tab(.search), .ask, .tab(.iptv), .tab(.sports)])
        XCTAssertTrue(layout.showsAsk)
        XCTAssertTrue(layout.cornerLibrary)
        XCTAssertEqual(layout.offBarTabs, [.settings, .library])
    }

    func testNothingPublishedIsTodaysBar() {
        XCTAssertEqual(NativeBarLayout.parse(items: nil, cornerLibrary: false), .fallback)
        XCTAssertEqual(NativeBarLayout.fallback.offBarTabs, [.settings])
        XCTAssertFalse(NativeBarLayout.fallback.showsAsk)
    }

    func testLibraryStaysReachableEvenIfTheStoredCornerFlagIsWrong() {
        XCTAssertTrue(NativeBarLayout.parse(items: "Home,Search,Ask,Iptv,Sports", cornerLibrary: false).cornerLibrary)
    }
}

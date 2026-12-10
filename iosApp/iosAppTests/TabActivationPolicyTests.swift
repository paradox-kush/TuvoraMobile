import XCTest
@testable import Tuvora

/// DR-40: a playlist added in the Settings cover lands on the IPTV tab; closing the cover must not restore the old tab.
final class TabActivationPolicyTests: XCTestCase {
    func testActivatingATabUnderTheSettingsCoverClosesItAndKeepsTheTab() {
        let before = TabActivationState(selectedTab: .home, tabBeforeSettings: .home, settingsPresented: true)
        let next = TabActivationPolicy.activate(.iptv, isAppReady: true, state: before)
        XCTAssertEqual(next.selectedTab, .iptv)
        XCTAssertEqual(next.tabBeforeSettings, .iptv, "dismissing the cover restores this tab")
        XCTAssertFalse(next.settingsPresented)
    }

    func testActivatingATabWithoutTheCoverOnlySelectsIt() {
        let before = TabActivationState(selectedTab: .home, tabBeforeSettings: .library, settingsPresented: false)
        let next = TabActivationPolicy.activate(.iptv, isAppReady: true, state: before)
        XCTAssertEqual(next, TabActivationState(selectedTab: .iptv, tabBeforeSettings: .library, settingsPresented: false))
    }

    func testNothingChangesBeforeTheAppIsReady() {
        let before = TabActivationState(selectedTab: .home, tabBeforeSettings: .home, settingsPresented: true)
        XCTAssertEqual(TabActivationPolicy.activate(.iptv, isAppReady: false, state: before), before)
    }
}

/// DR-56: the iPhone system bar is places only; Swift draws what Kotlin's `PhoneNavPolicy` published and nothing else.
final class NativeBarLayoutTests: XCTestCase {
    func testNothingPublishedIsHomeSearchLibraryIptvSports() {
        XCTAssertEqual(NativeBarLayout.parse(items: nil).items, [.home, .search, .library, .iptv, .sports])
        XCTAssertEqual(NativeBarLayout.parse(items: "").items, [.home, .search, .library, .iptv, .sports])
        XCTAssertEqual(NativeBarLayout.fallback.items, NuvioAppTab.tabBarCases)
    }

    func testAPublishedBarIsDrawnInOrder() {
        XCTAssertEqual(
            NativeBarLayout.parse(items: "Home,Search,Library,Iptv,Sports").items,
            [.home, .search, .library, .iptv, .sports]
        )
        XCTAssertEqual(NativeBarLayout.parse(items: "Search,Home,Sports").items, [.search, .home, .sports])
    }

    func testAskAndProfileAreNeverBarItems() {
        XCTAssertEqual(
            NativeBarLayout.parse(items: "Home,Search,Ask,Library,Iptv,Sports,Profile").items,
            [.home, .search, .library, .iptv, .sports]
        )
    }

    func testANameThatMatchesNothingFallsBack() {
        XCTAssertEqual(NativeBarLayout.parse(items: "Ask,Profile").items, NuvioAppTab.tabBarCases)
    }

    func testRepeatedNamesAreDrawnOnce() {
        XCTAssertEqual(NativeBarLayout.parse(items: "Home,Home,Search").items, [.home, .search])
    }

    func testNoTabPresentsLibraryAsACover() {
        // Library is a tab of the bar always; only Settings (the avatar) is presented as a cover.
        let before = TabActivationState(selectedTab: .home, tabBeforeSettings: .home, settingsPresented: false)
        let next = TabActivationPolicy.activate(.library, isAppReady: true, state: before)
        XCTAssertEqual(next.selectedTab, .library)
        XCTAssertFalse(next.settingsPresented)
    }
}

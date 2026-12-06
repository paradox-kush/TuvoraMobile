import XCTest
@testable import Nuvio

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

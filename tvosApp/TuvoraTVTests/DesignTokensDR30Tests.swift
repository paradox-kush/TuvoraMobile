import XCTest
import SwiftUI
@testable import TuvoraTV

/// DR-30 (Apple TV beyond the NuvioTV baseline): Apple's TV safe area (HIG › Layout, 60 pt top and bottom,
/// 80 pt sides) and Bold Text through the type tokens (HIG › Typography). Pure token and policy maths, no views.
final class DesignTokensDR30Tests: XCTestCase {

    // MARK: Safe area

    func testSafeAreaFloorIsApplesSixtyByEighty() {
        XCTAssertEqual(NuvioSafeArea.vertical, 60)
        XCTAssertEqual(NuvioSafeArea.horizontal, 80)
        XCTAssertEqual(NuvioSafeArea.floor, EdgeInsets(top: 60, leading: 80, bottom: 60, trailing: 80))
    }

    func testResolvedNeverDropsBelowTheFloor() {
        // Under a view that ignores the safe area the system reports zero; the floor still holds.
        XCTAssertEqual(NuvioSafeArea.resolved(system: EdgeInsets()), NuvioSafeArea.floor)
        // A larger system inset (a TV with a bigger overscan setting) wins.
        let big = EdgeInsets(top: 90, leading: 120, bottom: 70, trailing: 100)
        XCTAssertEqual(NuvioSafeArea.resolved(system: big), big)
    }

    func testAMarginInsideTheSafeAreaIsFoldedNotStacked() {
        // A screen's 60 pt header sat exactly on the safe edge: it keeps its place (adds nothing).
        XCTAssertEqual(NuvioSafeArea.top(60), 0)
        // NuvioTV's dp(24) vertical margin is smaller than the safe area: the edge lands at 60, not 108.
        XCTAssertEqual(NuvioSafeArea.top(dp(24)), 0)
        XCTAssertEqual(NuvioSafeArea.bottom(dp(16)), 0)
        // A margin wider than the safe area keeps its exact screen-edge position.
        XCTAssertEqual(NuvioSafeArea.bottom(dp(48)), dp(48) - 60)
        XCTAssertEqual(NuvioSafeArea.leading(dp(56)), dp(56) - 80)
        XCTAssertEqual(NuvioSafeArea.trailing(80), 0)
        XCTAssertEqual(NuvioSafeArea.leading(0), 0)
    }

    func testFullBleedMarginsAreTheLargerOfOwnAndSafe() {
        XCTAssertEqual(NuvioSafeArea.margin(dp(24), .top), 60)          // a player panel's 48 pt padding → 60
        XCTAssertEqual(NuvioSafeArea.margin(dp(24), .trailing), 80)     // → 80 at the screen edge
        XCTAssertEqual(NuvioSafeArea.margin(dp(56), .leading), dp(56))  // sign-in's 112 pt already clears 80
        XCTAssertEqual(NuvioSafeArea.margins(), NuvioSafeArea.floor)
        XCTAssertEqual(NuvioSafeArea.margins(EdgeInsets(top: 100, leading: 10, bottom: 0, trailing: 200)),
                       EdgeInsets(top: 100, leading: 80, bottom: 60, trailing: 200))
    }

    func testShellRailAndContentStayClearOfTheSideBand() {
        // The rail sits at the safe edge: its own dp(12) gap is folded in, nothing added.
        XCTAssertEqual(MainShell.railLeading, 0)
        let railLeftEdge = NuvioSafeArea.horizontal + MainShell.railLeading
        XCTAssertGreaterThanOrEqual(railLeftEdge, 80)
        // Content starts where the collapsed panel ends, never under it.
        XCTAssertEqual(railLeftEdge + MainShell.railWidth, 216)
        // The modern gutter alone also clears the band when the sidebar is collapsed.
        XCTAssertGreaterThanOrEqual(NuvioTokens.Layout.gutter, NuvioSafeArea.horizontal)
    }

    // MARK: Bold Text

    func testHeavierClimbsOneStepAndStopsAtBlack() {
        XCTAssertEqual(NuvioType.heavier(.regular), .medium)
        XCTAssertEqual(NuvioType.heavier(.medium), .semibold)
        XCTAssertEqual(NuvioType.heavier(.semibold), .bold)
        XCTAssertEqual(NuvioType.heavier(.bold), .heavy)
        XCTAssertEqual(NuvioType.heavier(.heavy), .black)
        XCTAssertEqual(NuvioType.heavier(.black), .black)
    }

    func testBoldTextOffLeavesTheNuvioTVWeight() {
        let style = NuvioType.bodyMedium
        XCTAssertEqual(style.resolvedWeight(nil), .regular)
        XCTAssertEqual(style.resolvedWeight(.regular), .regular)
    }

    func testBoldTextOnStepsEveryRoleUpAndKeepsItsSize() {
        let roles: [NuvioTextStyle] = [
            NuvioType.displayMedium, NuvioType.headlineLarge, NuvioType.headlineMedium, NuvioType.headlineSmall,
            NuvioType.titleLarge, NuvioType.titleMedium, NuvioType.titleMediumSemi, NuvioType.titleSmall,
            NuvioType.bodyLarge, NuvioType.bodyMedium, NuvioType.bodySmall,
            NuvioType.labelLarge, NuvioType.labelLargeSemi, NuvioType.labelMedium, NuvioType.labelSmall,
        ]
        for role in roles {
            XCTAssertEqual(role.resolvedWeight(.bold), NuvioType.heavier(role.weight), "role \(role)")
            XCTAssertNotEqual(role.resolvedWeight(.bold), role.weight, "Bold Text must change role \(role)")
            XCTAssertGreaterThanOrEqual(role.size, 23, "HIG tvOS minimum, role \(role)")
        }
    }

    func testAnInlineWeightOverrideStillFollowsBoldText() {
        let style = NuvioType.titleLarge.weight(.bold)
        XCTAssertEqual(style.size, NuvioType.titleLarge.size)
        XCTAssertEqual(style.resolvedWeight(nil), .bold)
        XCTAssertEqual(style.resolvedWeight(.bold), .heavy)
        // Inline sizes keep the 23 pt floor and the same mapping.
        let inline = NuvioType.inter(10, .semibold)
        XCTAssertEqual(inline.size, 23)
        XCTAssertEqual(inline.resolvedWeight(.bold), .bold)
    }
}

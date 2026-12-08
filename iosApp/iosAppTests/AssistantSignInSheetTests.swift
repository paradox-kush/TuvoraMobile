import SafariServices
import UIKit
import XCTest
@testable import Tuvora

/// F7 (2026-12-07): the ChatGPT sign-in page zoomed ~5x on email focus when the Safari view was page-sheet presented
/// from the Compose host under the Ask sheet. The zoom itself is WebKit's and cannot be asserted here (verified on the
/// iPhone simulator instead); these pin the presentation that fixed it.
final class AssistantSignInSheetTests: XCTestCase {
    private let url = URL(string: "https://auth.openai.com/log-in")!

    func testTheSignInSheetIsFullScreen() {
        let sheet = AssistantSignInSheet.make(url: url)
        XCTAssertEqual(sheet.modalPresentationStyle, .fullScreen)
        XCTAssertEqual(sheet.dismissButtonStyle, .cancel)
    }

    func testThePresenterIsTheRootWhenNothingIsPresented() {
        let root = UIViewController()
        XCTAssertTrue(AssistantSignInSheet.presenter(from: root) === root)
    }

    func testNoRootMeansNoPresenter() {
        XCTAssertNil(AssistantSignInSheet.presenter(from: nil))
    }
}

import XCTest
@testable import TuvoraTV

/// DR-41: a playlist is never called a provider, account or source in fork copy.
final class PlaylistCopyTests: XCTestCase {
    func testNoPlaylistCopyUsesTheBannedWords() {
        for text in PlaylistCopy.all {
            for word in ["provider", "account", "source"] {
                XCTAssertFalse(text.lowercased().contains(word), "\"\(text)\" says \(word)")
            }
        }
    }
    func testAddRowSaysPlaylist() {
        XCTAssertTrue(PlaylistCopy.addRowTitle.lowercased().contains("playlist"))
    }
}

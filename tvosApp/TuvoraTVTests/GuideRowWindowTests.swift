import XCTest
@testable import TuvoraTV

final class GuideRowWindowTests: XCTestCase {
    private let h: CGFloat = 88, gap: CGFloat = 8

    /// The VoiceOver hang: the focus search costs the square of the rows that exist.
    func testAHugePlaylistNeverHasMoreThanAFewHundredRows() {
        for page in stride(from: 0, through: 1_250, by: 25) {
            XCTAssertLessThanOrEqual(GuideRowWindow.rows(page: page, total: 50_000).count, 200)
        }
    }

    func testRowsOnScreenAndNearbyAlwaysExist() {
        for row in [0, 39, 40, 41, 12_345, 49_990] {
            let page = GuideRowWindow.page(offset: CGFloat(row) * (h + gap), rowHeight: h, gap: gap)
            let rows = GuideRowWindow.rows(page: page, total: 50_000)
            XCTAssertTrue(rows.contains(row))
            XCTAssertTrue(rows.contains(max(0, row - 40)) && rows.contains(min(49_999, row + 40)), "row \(row): \(rows)")
        }
    }

    func testTheListKeepsItsHeightWhereverTheWindowIs() {
        let total = 1_000, full = CGFloat(total) * (h + gap) - gap
        for page in 0...24 {
            let rows = GuideRowWindow.rows(page: page, total: total)
            let parts = [GuideRowWindow.space(rows.lowerBound, rowHeight: h, gap: gap),
                         GuideRowWindow.space(rows.count, rowHeight: h, gap: gap),
                         GuideRowWindow.space(total - rows.upperBound, rowHeight: h, gap: gap)].filter { $0 > 0 }
            XCTAssertEqual(parts.reduce(0, +) + gap * CGFloat(parts.count - 1), full, accuracy: 0.01)
        }
    }

    func testAShorterListShowsItsEnd() {
        XCTAssertEqual(GuideRowWindow.rows(page: 900, total: 30), 0..<30)
        XCTAssertEqual(GuideRowWindow.rows(page: 3, total: 0), 0..<0)
        XCTAssertEqual(GuideRowWindow.page(offset: -50, rowHeight: h, gap: gap), 0)
    }
}

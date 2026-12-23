import XCTest
import TuvoraCore
@testable import TuvoraTV

/// TUVORA-TVOS-8: with "Has guide" on, the guide asked a Swift `Set` about every channel at every redraw. Each
/// question crossed Kotlin -> Swift and compared text letter by letter; a large playlist froze the app for 31 s.
/// Ten redraws of a 50,000-channel guide took 1.2 s on a Mac that way and take about 0.2 s now.
final class GuideFilterSpeedTests: XCTestCase {
    func testTenRedrawsOfALargePlaylistStayFast() {
        let rows = (0..<50_000).map { i in
            // The app's own id builder: an id made in Swift keeps its fast Swift text and hides the slow comparison.
            LiveGuideChannel(contentId: XtreamItemRegistry.shared.liveId(accountId: "m3u|http://playlist.example/lineup.m3u", streamId: Int32(i)), name: "Channel \(i)", logo: nil,
                             streamId: Int32(i), categoryId: nil, hasArchive: false, catchUpDays: 0, entityId: "", pinned: false,
                             guideId: nil, alternates: [], orderKey: Int32(i))
        }
        let covered = TvGuideCoverage(contentIds: Set(rows.enumerated().filter { $0.offset % 2 == 0 }.map { $0.element.contentId }))
        let options = TvLiveListOptions.shared
        options.clearFilters()
        options.toggleFilter(id: "has_guide")
        defer { options.clearFilters() }
        let start = Date()
        for _ in 0..<10 {
            XCTAssertEqual(25_000, options.filter(rows: rows, favourites: [], guideCovered: covered).count)
        }
        let seconds = Date().timeIntervalSince(start)
        print("FILTERMS \(Int(seconds * 1000))")
        XCTAssertLessThan(seconds, 0.8, "the filter runs on the main thread at every redraw")
    }
}

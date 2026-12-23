import CoreGraphics

/// Which channel rows of the Live TV guide exist at a time. A lazy list still hands every row it holds to
/// Apple's focus search when VoiceOver (or any accessibility client) is on, and that search costs the square
/// of the row count, so a very large playlist hung on one press. Rows are a fixed height: space of the exact
/// size replaces the missing ones, so nothing moves when the window does.
enum GuideRowWindow {
    static let pageSize = 40
    /// Pages kept before and after the one at the top of the screen (which shows about 7 rows).
    static let margin = 2

    static func page(offset: CGFloat, rowHeight: CGFloat, gap: CGFloat) -> Int {
        max(0, Int(offset / (rowHeight + gap))) / pageSize
    }

    static func rows(page: Int, total: Int) -> Range<Int> {
        guard total > 0 else { return 0..<0 }
        // A list that just got shorter still shows its end until the scroll position catches up.
        let current = min(max(0, page), (total - 1) / pageSize)
        return max(0, current - margin) * pageSize ..< min(total, (current + margin + 1) * pageSize)
    }

    /// Height of `count` missing rows; the list adds its own gap next to the space.
    static func space(_ count: Int, rowHeight: CGFloat, gap: CGFloat) -> CGFloat {
        count <= 0 ? 0 : CGFloat(count) * (rowHeight + gap) - gap
    }
}

/// DR-38: Back from a Sports league or fixtures page goes ONE level: to the page that opened it, then the
/// Sports root (the hub), then out of the tab. A pure stack so the rule tests without SwiftUI.
struct SportsBackStack<Page> {
    private(set) var pages: [Page] = []

    var top: Page? { pages.last }
    var isAtRoot: Bool { pages.isEmpty }

    /// Opens a page on top of whichever page opened it.
    mutating func open(_ page: Page) { pages.append(page) }

    /// Back: pops one level. False when already at the root (the system handles Back there).
    @discardableResult
    mutating func back() -> Bool {
        guard !pages.isEmpty else { return false }
        pages.removeLast()
        return true
    }

    /// An "Open game" request leaves every page at once.
    mutating func reset() { pages.removeAll() }
}

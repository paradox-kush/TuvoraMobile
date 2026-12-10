import XCTest

/// Settings → Integrations → IPTV and its Add Playlist form, driven by the Siri Remote (setup-video
/// filming pass, 2026-12-07). Local guest profile, never presses Add with a reachable server, so the
/// profile is left as it was.
final class IptvSettingsFormTests: XCTestCase {
    private let remote = XCUIRemote.shared
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
    }

    /// The focused element from one accessibility snapshot (as the remote driver reads it): a per-element
    /// hasFocus query can still report a row tvOS no longer has focused.
    private func focusedId() -> String {
        guard let root = try? app.snapshot() else { return "<none>" }
        func find(_ n: XCUIElementSnapshot) -> XCUIElementSnapshot? {
            if n.hasFocus { return n }
            for c in n.children { if let f = find(c) { return f } }
            return nil
        }
        guard let f = find(root) else { return "<none>" }
        return f.identifier.isEmpty ? "#" + f.label : f.identifier
    }
    /// Types [text] on the tvOS keyboard, then presses its return key ("next" / "done", below the key rows).
    private func typeAndReturn(_ text: String) {
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 4), "no keyboard; focus \(focusedId())")
        app.typeText(text)
        for _ in 0..<5 {
            if ["#next", "#done", "#Next", "#Done"].contains(focusedId()) { break }
            press(.down, settle: 0.4)
        }
        XCTAssertTrue(["#next", "#done", "#Next", "#Done"].contains(focusedId()), "never reached the return key; focus \(focusedId())")
        press(.select, settle: 1.5)
    }
    private func press(_ b: XCUIRemote.Button, settle: TimeInterval = 0.8) { remote.press(b); Thread.sleep(forTimeInterval: settle) }
    private func waitFocus(_ timeout: TimeInterval = 10, _ match: (String) -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end { if match(focusedId()) { return true }; Thread.sleep(forTimeInterval: 0.4) }
        return false
    }
    private func downTo(_ id: String, max: Int = 20) -> Bool {
        for _ in 0..<max {
            if focusedId() == id { return true }
            press(.down, settle: 0.5)
        }
        return focusedId() == id
    }

    /// Rail → Integrations hub → "IPTV (Xtream Codes)" with the remote, as a viewer gets there.
    private func openIptvPageFromHub() {
        app.launchArguments = ["-smokeLocalGuest", "-smokePickProfile", "1", "-smokeClearPlaylists",
                               "-smokeTab", "settings", "-smokeSettings", "integrations"]
        app.launch()
        XCTAssertTrue(waitFocus(30) { $0 == "settings.rail.integrations" }, "Settings did not open on Integrations; focus \(focusedId())")
        press(.right)
        XCTAssertTrue(downTo("integrations.iptv", max: 8), "never reached the IPTV row in the hub; focus \(focusedId())")
        press(.select, settle: 1.5)
    }

    /// Item 1: the page used to open with nothing focused, so the next press went to the sidebar.
    func testIptvPageFocusesAddPlaylistOnArrival() {
        openIptvPageFromHub()
        XCTAssertTrue(waitFocus(5) { $0 == "iptv.addPlaylist" }, "the IPTV page did not focus Add playlist; focus \(focusedId())")
        // And the remote stays in the page: DOWN moves to the next row, not to the sidebar.
        press(.down)
        XCTAssertTrue(focusedId().hasPrefix("#Add from phone"), "DOWN from Add playlist went to \(focusedId())")
    }

    /// Same cause on every Integrations page: TMDB also opened with nothing focused, and Menu then left the app.
    func testTmdbPageTakesFocusAndMenuReturnsToTheHub() {
        app.launchArguments = ["-smokeLocalGuest", "-smokePickProfile", "1", "-smokeTab", "settings", "-smokeSettings", "integrations"]
        app.launch()
        XCTAssertTrue(waitFocus(30) { $0 == "settings.rail.integrations" }, "Settings did not open on Integrations; focus \(focusedId())")
        press(.right)
        for _ in 0..<6 where focusedId() != "integrations.tmdb" { press(.up, settle: 0.5) }
        XCTAssertEqual(focusedId(), "integrations.tmdb")
        press(.select, settle: 1.5)
        XCTAssertTrue(waitFocus(5) { $0 != "<none>" && !$0.hasPrefix("sidebar.") && !$0.hasPrefix("settings.rail.") },
                      "the TMDB page did not take focus; focus \(focusedId())")
        press(.menu, settle: 1.5)
        XCTAssertEqual(app.state, .runningForeground, "Menu on the TMDB page left the app")
        XCTAssertTrue(app.buttons["integrations.tmdb"].exists, "Menu did not return to the Integrations hub")
    }

    /// Item 2: the page kept the hub's scroll offset, so its title was cut by the card's top edge.
    func testIptvPageTitleIsNotClippedOnFirstOpen() {
        openIptvPageFromHub()
        let title = app.staticTexts["settings.detail.title"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        XCTAssertEqual(title.label, "IPTV (Xtream Codes)")
        let pane = app.scrollViews["settings.detail"]
        XCTAssertTrue(pane.exists, "no detail pane")
        XCTAssertGreaterThanOrEqual(title.frame.minY, pane.frame.minY - 1,
                                    "title top \(title.frame.minY) is above the pane's top \(pane.frame.minY): clipped")
    }

    /// Item 4: Next on a field moves to the next field; it never adds the playlist before the
    /// optional fields are reached.
    func testNextMovesThroughTheXtreamFieldsWithoutAdding() {
        app.launchArguments = ["-smokeLocalGuest", "-smokePickProfile", "1", "-smokeClearPlaylists",
                               "-smokeTab", "settings", "-smokeSettings", "integrations",
                               "-smokeSettingsDialog", "addPlaylist", "-smokeFormSource", "xtream"]
        app.launch()
        XCTAssertTrue(waitFocus(30) { $0 != "<none>" && !$0.hasPrefix("sidebar.") }, "the Add Playlist form never took focus")

        XCTAssertTrue(downTo("playlist.field.server"), "never reached Server URL; focus \(focusedId())")
        press(.select, settle: 2)
        // tvOS carries the open keyboard on to the next field after Next, so each value goes on typing.
        typeAndReturn("http://127.0.0.1:9")       // port 9: nothing answers, so an early Add would fail fast
        typeAndReturn("demo")                    // Username
        typeAndReturn("demo")                    // Password: the form can be submitted now, Next must still go on
        XCTAssertTrue(app.buttons["playlist.submit"].exists, "the form closed: Next on Password added the playlist")
        XCTAssertTrue(app.keyboards.firstMatch.exists, "Next on Password closed the keyboard instead of moving to Name")
        typeAndReturn("my list")                 // Name (optional)
        press(.menu, settle: 1.5)                // close the keyboard, now on User-Agent

        XCTAssertTrue(app.buttons["playlist.submit"].exists, "the form closed before Add Playlist was pressed")
        XCTAssertFalse(app.staticTexts["Verifying…"].exists, "a Next started adding the playlist")
        XCTAssertEqual(app.textFields["playlist.field.server"].value as? String, "http://127.0.0.1:9")
        XCTAssertEqual(app.textFields["playlist.field.username"].value as? String, "demo")
        XCTAssertEqual(app.textFields["playlist.field.name"].value as? String, "my list", "Name was not reached by Next")
        // Focus follows the keyboard: closing it lands on the field it was on, not the one that opened it.
        XCTAssertTrue(waitFocus(3) { $0 == "playlist.field.userAgent" }, "closing the keyboard left focus on \(focusedId())")
    }
}

import XCTest

/// The loopback IPTV lineup the guide tests import (`python3 tvosApp/Scripts/parity-guide-fixture.py`, port 18124).
/// Without it the import fails, the IPTV tab shows its empty state, and the test fails far from the cause (on
/// `iptv.empty.addPlaylist`). A test that needs the lineup checks first and says what to start.
enum GuideFixture {
    static let lineup = "http://127.0.0.1:18124/lineup.m3u"

    static var isRunning: Bool {
        var ok = false
        let done = DispatchSemaphore(value: 0)
        URLSession.shared.dataTask(with: URL(string: lineup)!) { _, response, _ in
            ok = (response as? HTTPURLResponse)?.statusCode == 200
            done.signal()
        }.resume()
        _ = done.wait(timeout: .now() + 5)
        return ok
    }
}

extension XCTestCase {
    /// Fails (never skips: a missing fixture is a setup error, not a reason to pass) with the command to run.
    func requireGuideFixture(file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(GuideFixture.isRunning,
                      "the guide fixture is not running: start `python3 tvosApp/Scripts/parity-guide-fixture.py` (port 18124)",
                      file: file, line: line)
    }
}

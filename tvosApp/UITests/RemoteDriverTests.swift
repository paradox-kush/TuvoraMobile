import XCTest

/// Interactive Siri Remote driver for simulator passes (screenshot + D-pad, like `adb shell input keyevent` on Android TV).
/// Not a test: it skips unless `/tmp/tuvora-atv-driver/enabled` exists, so the normal suite never waits on it.
///
/// Protocol (driven by `tvosApp/Scripts/atv-remote.sh`): the script writes one command to `cmd`; the driver runs it,
/// writes the result to `out` and deletes `cmd`. Commands:
///   up | down | left | right | select | menu | playpause | home   [count]   press a remote button
///   longselect                                                         hold Select (context menus)
///   launch <args...>   (re)launch the app with launch arguments          terminate   stop the app
///   focus              label + identifier of the focused element
///   texts              every visible label on screen (one per line)
///   shot <path>        PNG screenshot of the simulator screen
///   wait <seconds>     sleep                                             stop        end the driver
final class RemoteDriverTests: XCTestCase {
    private let dir = "/tmp/tuvora-atv-driver"
    private let remote = XCUIRemote.shared
    private let app = XCUIApplication()

    func testDrive() throws {
        continueAfterFailure = true
        try XCTSkipUnless(FileManager.default.fileExists(atPath: "\(dir)/enabled"), "remote driver not enabled")
        let cmdPath = "\(dir)/cmd", outPath = "\(dir)/out"
        try? "ready".write(toFile: "\(dir)/state", atomically: true, encoding: .utf8)
        var deadline = Date().addingTimeInterval(4 * 3600)
        while Date() < deadline {
            guard let raw = try? String(contentsOfFile: cmdPath, encoding: .utf8), !raw.isEmpty else {
                Thread.sleep(forTimeInterval: 0.2); continue
            }
            try? FileManager.default.removeItem(atPath: cmdPath)
            let parts = raw.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: " ").map(String.init)
            let result = run(parts)
            try? result.write(toFile: outPath, atomically: true, encoding: .utf8)
            if parts.first == "stop" { break }
            deadline = Date().addingTimeInterval(4 * 3600)
        }
    }

    private func run(_ parts: [String]) -> String {
        guard let verb = parts.first else { return "error: empty command" }
        let buttons: [String: XCUIRemote.Button] = [
            "up": .up, "down": .down, "left": .left, "right": .right,
            "select": .select, "menu": .menu, "playpause": .playPause, "home": .home,
        ]
        if let button = buttons[verb] {
            let count = parts.count > 1 ? max(1, Int(parts[1]) ?? 1) : 1
            for _ in 0..<count { remote.press(button); Thread.sleep(forTimeInterval: 0.5) }
            Thread.sleep(forTimeInterval: 0.5)
            return "ok \(verb) x\(count); focus: \(focusLine())"
        }
        switch verb {
        case "longselect":
            remote.press(.select, forDuration: 1.2); Thread.sleep(forTimeInterval: 0.8)
            return "ok longselect; focus: \(focusLine())"
        case "launch":
            app.terminate()
            app.launchArguments = Array(parts.dropFirst())
            app.launch()
            Thread.sleep(forTimeInterval: 3)
            return "ok launched \(app.launchArguments.joined(separator: " ")); focus: \(focusLine())"
        case "terminate":
            app.terminate(); return "ok terminated"
        case "focus":
            return focusLine()
        case "texts":
            guard app.state == .runningForeground, let root = try? app.snapshot() else { return "app not in foreground (state \(app.state.rawValue))" }
            var seen = Set<String>(), lines: [String] = []
            func walk(_ n: XCUIElementSnapshot) {
                let l = n.label.trimmingCharacters(in: .whitespacesAndNewlines)
                if !l.isEmpty, n.frame.width > 0, seen.insert(l).inserted { lines.append((n.hasFocus ? "* " : "  ") + l) }
                n.children.forEach(walk)
            }
            walk(root)
            return lines.joined(separator: "\n")
        case "shot":
            let path = parts.count > 1 ? parts[1] : "\(dir)/shot.png"
            do { try XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: path)); return "ok \(path)" }
            catch { return "error: \(error)" }
        case "type":
            // Types into the focused text field (tvOS opens its keyboard on select first).
            // The field must be focused; a select opens the keyboard. A failed typeText would end the driver, so check first.
            if !app.keyboards.firstMatch.exists { remote.press(.select); _ = app.keyboards.firstMatch.waitForExistence(timeout: 4) }
            guard app.keyboards.firstMatch.exists else { return "error: no keyboard (focus a text field first); focus: \(focusLine())" }
            // tvOS keyboards take no typeText and their keys report no focus, so walk the D-pad over the known
            // single-row layouts: row 1 = SPACE + letters (abc) or symbols (#+=), row 2 = digits and . - _ ! @ # $ % ^ & *
            // (same in both), row 3 = the ABC / abc / #+= chooser. Position is tracked; each row change re-anchors at
            // the row's left end. Upper-case letters are typed lower-case.
            let abc = Array(" abcdefghijklmnopqrstuvwxyz"), sym = Array(" `'\";:~=+,?|/\\()[]{}<>"), digits = Array("1234567890.-_!@#$%^&*")
            var row = 1, at = 0, mode = ""
            func press(_ b: XCUIRemote.Button, _ n: Int = 1) { for _ in 0..<n { remote.press(b); Thread.sleep(forTimeInterval: 0.08) } }
            func toRow1() { if row == 3 { press(.up) }; if row >= 2 { press(.up) }; press(.left, 30); row = 1; at = 0 }
            func toRow2() { if row == 1 { press(.down) }; if row == 3 { press(.up) }; press(.left, 25); row = 2; at = 0 }
            func setMode(_ m: String) {
                guard mode != m else { return }
                toRow2(); press(.down); press(.left, 3); press(.right, m == "abc" ? 1 : 2); press(.select)
                Thread.sleep(forTimeInterval: 0.4); row = 3; mode = m
            }
            press(.left, 30)
            for ch in parts.dropFirst().joined(separator: " ").lowercased() {
                let target: Int
                if let i = digits.firstIndex(of: ch) { if row != 2 { toRow2() }; target = i }
                else if let i = abc.firstIndex(of: ch) { setMode("abc"); if row != 1 { toRow1() }; target = i }
                else if let i = sym.firstIndex(of: ch) { setMode("sym"); if row != 1 { toRow1() }; target = i }
                else { return "error: no key for '\(ch)'" }
                press(target > at ? .right : .left, abs(target - at)); at = target
                press(.select); Thread.sleep(forTimeInterval: 0.2)
            }
            return "ok typed; focus: \(focusLine())"
        case "wait":
            Thread.sleep(forTimeInterval: Double(parts.count > 1 ? parts[1] : "1") ?? 1); return "ok"
        case "stop":
            return "ok stopping"
        default:
            return "error: unknown command \(verb)"
        }
    }

    /// One accessibility snapshot, walked in memory: never fails if the UI changes mid-read (per-element queries do).
    private func focusLine() -> String {
        guard app.state == .runningForeground, let root = try? app.snapshot() else { return "<app not in foreground>" }
        func find(_ n: XCUIElementSnapshot) -> XCUIElementSnapshot? {
            if n.hasFocus { return n }
            for c in n.children { if let f = find(c) { return f } }
            return nil
        }
        guard let f = find(root) else { return "<none>" }
        return f.identifier.isEmpty ? f.label : "\(f.label) [\(f.identifier)]"
    }
}

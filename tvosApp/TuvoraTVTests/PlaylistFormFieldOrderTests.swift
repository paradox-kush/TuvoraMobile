import XCTest
@testable import TuvoraTV

/// The Add Playlist form's return key: Next walks the fields in order, only the last one adds the playlist
/// (filming pass 2026-12-07: Next on Password added it before Name / User-Agent / EPG were reached).
final class PlaylistFormFieldOrderTests: XCTestCase {
    private func order(_ type: String, paste: Bool = false, identity: Bool = false, deviceIds: Bool = true) -> [PlaylistFormField] {
        PlaylistFormFieldOrder.fields(sourceType: type, pasteLink: paste, identityOpen: identity, showsDeviceIdFields: deviceIds)
    }

    func testXtreamDetailsWalkToTheEpgField() {
        XCTAssertEqual([.server, .username, .password, .name, .userAgent, .epgUrl], order("xtream"))
    }
    func testNextOnPasswordGoesToNameNotSubmit() {
        XCTAssertEqual(.focus(.name), PlaylistFormFieldOrder.afterReturn(on: .password, in: order("xtream")))
    }
    func testEveryFieldButTheLastMovesOn() {
        for type in ["xtream", "m3u_url", "stalker"] {
            let fields = order(type, identity: true)
            for (i, field) in fields.dropLast().enumerated() {
                XCTAssertEqual(.focus(fields[i + 1]), PlaylistFormFieldOrder.afterReturn(on: field, in: fields), "\(type) \(field)")
            }
        }
    }
    func testTheLastFieldSubmits() {
        XCTAssertEqual(.submit, PlaylistFormFieldOrder.afterReturn(on: .epgUrl, in: order("xtream")))
        XCTAssertEqual(.submit, PlaylistFormFieldOrder.afterReturn(on: .epgUrl, in: order("m3u_file")))
    }
    func testPasteLinkIsTheLinkThenEpg() {
        XCTAssertEqual([.playlistUrl, .epgUrl], order("xtream", paste: true))
    }
    func testUrlSourceOrder() {
        XCTAssertEqual([.m3uUrl, .userAgent, .name, .epgUrl], order("m3u_url"))
    }
    func testStalkerSkipsTheClosedAdvancedSection() {
        XCTAssertEqual([.portalUrl, .macAddress, .epgUrl], order("stalker"))
    }
    func testStalkerAdvancedFollowsTheScreenAndTheDeviceIdChoice() {
        XCTAssertEqual([.portalUrl, .macAddress, .stalkerUsername, .stalkerPassword, .serialNumber, .deviceId, .deviceId2,
                        .signature, .stbModel, .hwVersion, .epgUrl], order("stalker", identity: true))
        XCTAssertFalse(order("stalker", identity: true, deviceIds: false).contains(.deviceId))
        XCTAssertEqual(.focus(.signature), PlaylistFormFieldOrder.afterReturn(on: .serialNumber, in: order("stalker", identity: true, deviceIds: false)))
    }
}

import XCTest
@testable import Nuvio

/// B212/B303 audit: the AutoSync subtitle replace (MPVPlayerBridge.replaceExternalSubtitle) ran on Main and read
/// the track list from mpv synchronously, behind the core lock a stalled demuxer holds. It now reads the observed
/// track-list node; this pins the field it matches on, so a decode change cannot silently stop the replace.
final class MPVPropertyShadowTests: XCTestCase {
    func testExternalSubtitleFilenameComesFromTheTrackListNode() {
        let track = MPVTrackShadow(fields: [
            "id": .int(7),
            "type": .string("sub"),
            "external": .flag(true),
            "external-filename": .string("https://subs.example.invalid/en.srt"),
            "title": .string("English"),
        ])

        XCTAssertEqual("https://subs.example.invalid/en.srt", track.externalFilename)
        XCTAssertTrue(track.external)
        XCTAssertEqual(7, track.id)
    }

    func testAnEmbeddedTrackHasNoExternalFilename() {
        let track = MPVTrackShadow(fields: ["id": .int(2), "type": .string("sub")])
        XCTAssertEqual("", track.externalFilename)
        XCTAssertFalse(track.external)
    }

    /// Apple TV reads these from the same shared shadow (B191).
    func testLiveVideoFormatFieldsAreObserved() {
        let observed = Set(MPVPlaybackProperties.observed.map(\.name))
        XCTAssertTrue(observed.contains("video-params/gamma"))
        XCTAssertTrue(observed.contains("current-tracks/video/codec"))
    }
}

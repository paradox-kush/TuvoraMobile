import AVFoundation
import XCTest
@testable import TuvoraTV

@MainActor
final class AVPlayerBridgeTests: XCTestCase {
    func testRetryKeepsAllRequestHeadersAndAddress() {
        var requests: [(URL, [String: Any])] = []
        let bridge = AVPlayerBridgeImpl(makeAsset: { url, options in
            requests.append((url, options))
            return AVURLAsset(url: url, options: options)
        })
        defer { bridge.destroy() }
        bridge.loadFileWithAudio(videoUrl: "file:///tmp/tuvora-header-regression.mp4", audioUrl: nil,
            headersJson: #"{"User-Agent":"VLC/3","X-Emby-Token":"test-token","Referer":"https://portal.invalid"}"#,
            subtitlesJson: nil, startOption: nil, lavfOptions: nil)
        bridge.retry()
        XCTAssertEqual(requests.count, 2)
        XCTAssertEqual(requests.first?.0, requests.last?.0)
        let expected = ["User-Agent": "VLC/3", "X-Emby-Token": "test-token", "Referer": "https://portal.invalid"]
        for request in requests {
            XCTAssertEqual(request.1["AVURLAssetHTTPHeaderFieldsKey"] as? [String: String], expected)
        }
    }

    func testLoadingAnotherSourceDoesNotKeepPreviousCredentials() {
        var options: [[String: Any]] = []
        let bridge = AVPlayerBridgeImpl(makeAsset: { url, config in
            options.append(config)
            return AVURLAsset(url: url, options: config)
        })
        defer { bridge.destroy() }
        bridge.loadFileWithAudio(videoUrl: "file:///tmp/tuvora-first.mp4", audioUrl: nil,
            headersJson: #"{"X-Emby-Token":"first-token"}"#, subtitlesJson: nil, startOption: nil, lavfOptions: nil)
        bridge.loadFile(url: "file:///tmp/tuvora-second.mp4")
        bridge.retry()
        XCTAssertEqual(options.count, 3)
        XCTAssertNil(options[1]["AVURLAssetHTTPHeaderFieldsKey"])
        XCTAssertNil(options[2]["AVURLAssetHTTPHeaderFieldsKey"])
    }

    func testStartSecondsReadsTheResumeFromACombinedOptionList() {
        // A split source's audio is appended to the loadfile options after the resume (Kotlin MpvExternalAudio).
        XCTAssertEqual(AVPlayerBridgeImpl.startSeconds("start=12.500,audio-files-append=%3%abc"), 12.5)
        XCTAssertEqual(AVPlayerBridgeImpl.startSeconds("start=7.000"), 7.0)
        XCTAssertNil(AVPlayerBridgeImpl.startSeconds("audio-files-append=%3%abc"))
        XCTAssertNil(AVPlayerBridgeImpl.startSeconds(nil))
    }

    /// TUVORA-TVOS-3: the session polls track counts on the main thread while a stream opens. Asking before
    /// AVFoundation has parsed the stream must answer at once (no tracks yet), never wait for the network.
    func testTrackCountsNeverWaitForAnUnloadedStream() {
        let bridge = AVPlayerBridgeImpl()
        defer { bridge.destroy() }
        // A non-routable address: the stream can never load, so any blocking read would stall here.
        bridge.loadFile(url: "http://10.255.255.1/tuvora-hang-regression.m3u8")
        let start = Date()
        XCTAssertEqual(bridge.getAudioTrackCount(), 0)
        XCTAssertEqual(bridge.getSubtitleTrackCount(), 0)
        XCTAssertEqual(bridge.getAudioTrackLang(at: 0), "")
        XCTAssertLessThan(Date().timeIntervalSince(start), 0.5, "track getters blocked the main thread")
        XCTAssertFalse(bridge.hasLoadedTrackGroups)
    }
}

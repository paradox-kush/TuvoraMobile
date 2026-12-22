import XCTest
@testable import TuvoraTV

/// B191: the Apple TV player read mpv synchronously on Main (the 250 ms state poll, track lists, `path` on
/// foreground). It now reads the observed shadow shared with iOS. These pin what the Apple TV readers need
/// from it, so a property dropped from the observed list fails here instead of reading a silent default.
final class MPVPropertyShadowTests: XCTestCase {
    /// Every property MPVPlayerBridge (tvOS) reads on Main must be observed, or the shadow never fills it.
    func testEveryPropertyTheAppleTvReadersNeedIsObserved() {
        let observed = Set(MPVPlaybackProperties.observed.map(\.name))
        let readOnMain: [String] = [
            // refreshPlaybackState
            "duration", "time-pos", "demuxer-cache-time", "speed", "pause", "eof-reached", "core-idle",
            "seeking", "paused-for-cache", "estimated-vf-fps", "container-fps", "video-format",
            "frame-drop-count", "vo-delayed-frame-count",
            // refreshLiveVideoFormat (display criteria)
            "video-params/w", "video-params/h", "video-params/gamma", "current-tracks/video/codec",
            // tracks, stream info, retry / restart / foreground rejoin, audio language
            "track-list", "video-bitrate", "audio-bitrate", "path", "aid",
        ]
        for name in readOnMain {
            XCTAssertTrue(observed.contains(name), "\(name) is read on Main but never observed")
        }
    }

    func testLiveVideoFormatFieldsLandInTheShadow() {
        var properties = MPVPlaybackProperties()
        XCTAssertTrue(properties.apply("video-params/gamma", .string("pq")))
        XCTAssertTrue(properties.apply("current-tracks/video/codec", .string("hevc")))
        XCTAssertTrue(properties.apply("video-params/w", .int(3840)))
        XCTAssertTrue(properties.apply("video-params/h", .int(2160)))

        XCTAssertEqual("pq", properties.videoGamma)
        XCTAssertEqual("hevc", properties.videoCodec)
        XCTAssertEqual(3840, properties.videoWidth)
        XCTAssertEqual(2160, properties.videoHeight)

        // A `.none` event (no video right now) resets to the old failed-read default.
        properties.apply("video-params/gamma", .none)
        XCTAssertNil(properties.videoGamma)
    }

    /// Same formulas the tvOS poll computed from its direct reads.
    func testLoadingAndPlayingMatchTheOldPollFormulas() {
        var properties = MPVPlaybackProperties()
        XCTAssertTrue(properties.isLoading, "a fresh core is idle: loading, not playing")
        XCTAssertFalse(properties.isPlaying)

        properties.apply("core-idle", .flag(false))
        XCTAssertFalse(properties.isLoading)
        XCTAssertTrue(properties.isPlaying)

        properties.apply("paused-for-cache", .flag(true))
        XCTAssertTrue(properties.isLoading)

        properties.apply("paused-for-cache", .flag(false))
        properties.apply("pause", .flag(true))
        XCTAssertFalse(properties.isPlaying)
    }

    func testTracksAndPathComeFromTheShadowThreadSafely() {
        let shadow = MPVPropertyShadow()
        shadow.setTracks([
            MPVTrackShadow(fields: ["id": .int(1), "type": .string("audio"), "selected": .flag(true)]),
            MPVTrackShadow(fields: ["id": .int(2), "type": .string("sub"), "external": .flag(true)]),
        ])
        shadow.apply("path", .string("http://example.invalid/live.ts"))

        let done = expectation(description: "reads from another thread")
        done.expectedFulfillmentCount = 100
        DispatchQueue.concurrentPerform(iterations: 100) { i in
            if i % 2 == 0 { shadow.apply("time-pos", .double(Double(i))) }
            let snapshot = shadow.snapshot
            XCTAssertEqual(2, snapshot.tracks.count)
            done.fulfill()
        }
        wait(for: [done], timeout: 5)

        let snapshot = shadow.snapshot
        XCTAssertEqual("http://example.invalid/live.ts", snapshot.path)
        XCTAssertEqual([2], snapshot.tracks.filter { $0.type == "sub" && $0.external }.map(\.id))
    }

    /// A dry live stream keeps its last fps: the picture counter must stop on the idle core, or the channel spins forever.
    func testADryStreamStopsCountingFramesDespiteItsStaleRate() {
        var shadow = MPVPlaybackProperties()
        shadow.apply("estimated-vf-fps", .double(25))
        shadow.apply("core-idle", .flag(false))
        XCTAssertTrue(shadow.isVideoFlowing)
        shadow.apply("core-idle", .flag(true))
        XCTAssertFalse(shadow.isVideoFlowing)
    }
}

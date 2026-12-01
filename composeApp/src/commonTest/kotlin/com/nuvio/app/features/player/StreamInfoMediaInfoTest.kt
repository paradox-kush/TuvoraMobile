package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Drift decision C (2026-12): upstream's stream-info overlay is the one stream-info UI. Its default media facts come
 * from [PlayerEngineController.getStreamInfo] (mpv on iPhone/iPad, live and desktop), so every fact the retired
 * compact readout showed — resolution, video codec, bitrate, frame rate, channel count, audio codec — must reach
 * the overlay's [PlayerMediaInfo].
 */
class StreamInfoMediaInfoTest {

    @Test
    fun `every fact the retired readout showed reaches the overlay`() {
        val info = PlayerStreamInfo(
            videoCodec = "H.264",
            videoWidth = 1920,
            videoHeight = 1080,
            videoFrameRate = 50f,
            videoBitrate = 7_400_000,
            audioCodec = "E-AC-3",
            audioChannelCount = 6,
            audioSampleRate = 48_000,
            playerEngine = "libmpv",
        )

        assertEquals(
            PlayerMediaInfo(
                videoCodec = "H.264",
                videoWidth = 1920,
                videoHeight = 1080,
                videoFrameRate = 50f,
                videoBitrate = 7_400_000,
                audioCodec = "E-AC-3",
                audioChannels = 6,
                audioSampleRate = 48_000,
            ),
            info.toMediaInfo(),
            "the overlay must get the same facts the engine reported",
        )
    }

    @Test
    fun `unknown facts stay unknown so the overlay hides their rows`() {
        assertEquals(PlayerMediaInfo(), PlayerStreamInfo(playerEngine = "libmpv").toMediaInfo())
    }
}

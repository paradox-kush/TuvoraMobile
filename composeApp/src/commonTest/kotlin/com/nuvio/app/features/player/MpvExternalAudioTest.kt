package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Trailers played silent on Android (libmpv, the default engine) and intermittently on iOS: the
 * separate YouTube audio was attached with an `audio-add` that mpv refuses before the new file has
 * started. The audio now rides the `loadfile` as a per-file option.
 */
class MpvExternalAudioTest {

    // A real-shaped googlevideo URL: commas in `mn`/`sparams`, colons in the scheme.
    private val audioUrl =
        "https://rr3---sn-abc.googlevideo.com/videoplayback?expire=1&mn=sn-abc,sn-def&sparams=expire,itag&itag=140"

    @Test
    fun splitSourceAudioRidesTheLoadfileAsAPerFileOption() {
        assertEquals(
            "audio-files-append=%${audioUrl.length}%$audioUrl",
            MpvExternalAudio.loadOption(audioUrl),
            "the audio must be part of the load, not an audio-add mpv rejects while the file is opening",
        )
    }

    @Test
    fun quotedLengthCountsUtf8BytesNotCharacters() {
        val url = "https://example.com/bande-annonce-é.m4a"
        val option = MpvExternalAudio.loadOption(url)
        assertEquals("audio-files-append=%${url.encodeToByteArray().size}%$url", option)
        assertEquals(url.length + 1, url.encodeToByteArray().size)
    }

    @Test
    fun noSeparateAudioAddsNoOption() {
        assertNull(MpvExternalAudio.loadOption(null))
        assertNull(MpvExternalAudio.loadOption(""))
        assertNull(MpvExternalAudio.loadOption("   "))
    }

    @Test
    fun resumeAndAudioOptionsAreJoinedIntoOneOptionList() {
        val audio = MpvExternalAudio.loadOption(audioUrl)
        assertEquals("start=12.500,$audio", MpvExternalAudio.loadOptions("start=12.500", audio))
        assertEquals("start=12.500", MpvExternalAudio.loadOptions("start=12.500", null))
        assertEquals(audio, MpvExternalAudio.loadOptions(null, audio))
        assertNull(MpvExternalAudio.loadOptions(null, null))
    }
}

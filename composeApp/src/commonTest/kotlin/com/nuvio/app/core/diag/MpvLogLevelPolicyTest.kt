package com.nuvio.app.core.diag

import kotlin.test.Test
import kotlin.test.assertEquals

/** B116: raw mpv/FFmpeg modules that format provider URLs must print nothing (twin: TV JUnit). */
class MpvLogLevelPolicyTest {
    @Test
    fun urlBearingModulesAreSilenced() {
        listOf("cplayer", "stream", "ffmpeg/demuxer", "lavf", "demux", "file", "osd/libass").forEach { module ->
            assertEquals("no", MpvLogLevelPolicy.levelFor(module), "module $module")
        }
    }

    @Test
    fun decoderAndOutputModulesStayVisible() {
        assertEquals("warn", MpvLogLevelPolicy.levelFor("vo/gpu"), "video output")
        assertEquals("warn", MpvLogLevelPolicy.levelFor("vd"), "video decoder")
        assertEquals("warn", MpvLogLevelPolicy.levelFor("ao/audiotrack"), "audio output")
        assertEquals("warn", MpvLogLevelPolicy.levelFor("ffmpeg/video"), "ffmpeg video decoder")
    }

    @Test
    fun lastMatchingEntryWinsLikeMpvMsgC() {
        assertEquals("warn", MpvLogLevelPolicy.levelFor("ffmpeg/video", "all=no,ffmpeg=no,ffmpeg/video=warn"), "override order")
        assertEquals("no", MpvLogLevelPolicy.levelFor("vdx", "all=no,vd=warn"), "prefix needs a slash boundary")
        assertEquals("warn", MpvLogLevelPolicy.levelFor("stream", "all=warn"), "the old Android setting reproduces the leak")
    }

    @Test
    fun theHttpStatusLineIsOnlyAskedForWhileALiveOpenIsPending() {
        // Device pass (Android emulator, verbose log): FFmpeg's status arrives as module "ffmpeg" (NOT "ffmpeg/http"),
        // text "http: HTTP error 458", level warn. mpv cannot narrow below the module, so the whole ffmpeg module is
        // let through for the open only; the steady state stays silent (hls/tcp warnings carry segment URLs and hosts).
        assertEquals("warn", MpvLogLevelPolicy.levelFor("ffmpeg", MpvLogLevelPolicy.specFor(liveOpen = true)), "status line during a live open")
        assertEquals("fatal", MpvLogLevelPolicy.levelFor("ffmpeg", MpvLogLevelPolicy.specFor(liveOpen = false)), "steady state: assertions only")
        assertEquals("fatal", MpvLogLevelPolicy.levelFor("ffmpeg", MpvLogLevelPolicy.MSG_LEVEL), "init level: assertions only")
        assertEquals("no", MpvLogLevelPolicy.levelFor("stream", MpvLogLevelPolicy.specFor(liveOpen = true)), "stream formats the URL")
        assertEquals("no", MpvLogLevelPolicy.levelFor("cplayer", MpvLogLevelPolicy.specFor(liveOpen = true)), "cplayer prints the URL")
        assertEquals("warn", MpvLogLevelPolicy.levelFor("vo/gpu", MpvLogLevelPolicy.specFor(liveOpen = true)), "outputs keep their level")
    }

    @Test
    fun curlErrorsAreAskedForWhileALiveOpenIsPending() {
        // F-2 (sim pass 12-09): Android's libmpv (mpv-android-lib 0.2.1, -Dlibcurl=enabled) opens HTTP in stream_curl.c,
        // module "curl". A refused open logs only MP_ERR "error: Could not connect to server" (curl_easy_strerror, no
        // host); its MP_WARN retry line is not needed. Silenced, END_FILE said only "loading failed".
        assertEquals("error", MpvLogLevelPolicy.levelFor("curl", MpvLogLevelPolicy.specFor(liveOpen = true)), "live open")
        assertEquals("no", MpvLogLevelPolicy.levelFor("curl", MpvLogLevelPolicy.specFor(liveOpen = false)), "steady state")
        assertEquals("no", MpvLogLevelPolicy.levelFor("stream", MpvLogLevelPolicy.specFor(liveOpen = true)), "stream still prints the URL")
    }

    @Test
    fun ffmpegAssertionsReachTheNativeCrashBlackBox() {
        // TUVORA-ANDROID-TV-R: av_assert0 logs through av_log(NULL, AV_LOG_PANIC, ...), which mpv's av_log.c sends to the
        // root "ffmpeg" logger at MSGL_FATAL just before abort(). Off ("no"), the crash's only clue never reaches the observer.
        assertEquals("fatal", MpvLogLevelPolicy.levelFor("ffmpeg"), "assertion line delivered")
        assertEquals("no", MpvLogLevelPolicy.levelFor("ffmpeg/demuxer"), "demuxer (segment URLs) stays off")
    }
}

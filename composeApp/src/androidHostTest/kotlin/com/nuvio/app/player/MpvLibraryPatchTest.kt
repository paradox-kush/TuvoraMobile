package com.nuvio.app.player

import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Sentry TUVORA-ANDROID-TV-R: stock mpv-android-lib 0.2.2 aborts the app when hevc_mediacodec opens an
 * HEVC live stream whose VPS/SPS/PPS are only in-band (FFmpeg bytestream.h:141 assert). The app must
 * ship the rebuilt AAR (NuvioTV native/mpv-ffmpeg) whose libavcodec skips the empty extradata; its log
 * line is the marker. A plain bump back to the Maven artifact silently brings the crash back.
 */
class MpvLibraryPatchTest {
    private val marker = "No extradata, expecting VPS/SPS/PPS in-band"

    private fun aar(): File {
        val rel = "libs/mpv-android-lib-0.2.2-tuvora1.aar"
        val cwd = File(System.getProperty("user.dir"))
        return listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isFile }
            ?: fail("patched mpv-android-lib AAR not found from ${cwd.absolutePath}")
    }

    @Test
    fun everyShippedAbiCarriesThePatchedLibavcodec() {
        ZipFile(aar()).use { zip ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a")) {
                val entry = zip.getEntry("jni/$abi/libavcodec.so") ?: fail("$abi libavcodec.so missing")
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                assertTrue(String(bytes, Charsets.ISO_8859_1).contains(marker), "$abi libavcodec.so is not the patched build")
            }
        }
    }
}

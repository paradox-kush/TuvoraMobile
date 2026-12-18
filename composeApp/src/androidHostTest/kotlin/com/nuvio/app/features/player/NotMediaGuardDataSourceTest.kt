package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 12-18: a VOD answer that is a page, not media, ends the open at once; media and playlists pass unchanged. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotMediaGuardDataSourceTest {

    private val movieUrl = "https://cdn.example/movie.mp4"

    private class FakeSource(
        private val contentType: String?,
        private val body: ByteArray,
        private val chunk: Int = 7,
    ) : DataSource {
        var closes = 0
        var bytesServed = 0
        private var pos = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            pos = 0
            return body.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= body.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, chunk, body.size - pos)
            body.copyInto(buffer, offset, pos, pos + n)
            pos += n
            bytesServed += n
            return n
        }

        override fun getUri(): Uri? = null

        override fun getResponseHeaders(): Map<String, List<String>> =
            contentType?.let { mapOf("Content-Type" to listOf(it)) } ?: emptyMap()

        override fun close() {
            closes++
        }
    }

    private fun spec(url: String = movieUrl) = DataSpec(Uri.parse(url))

    private fun readAll(source: DataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(5)
        while (true) {
            val n = source.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun assertNotMedia(fake: FakeSource, expectedType: String, expectedBody: String) {
        val e = assertFailsWith<NotMediaResponseException>("a page answer must end the open") {
            NotMediaGuardDataSource(fake, movieUrl).open(spec())
        }
        assertEquals(expectedType, e.contentTypeClass, "content type class")
        assertEquals(expectedBody, e.bodyClass, "body class")
        assertEquals(1, fake.closes, "the upstream is closed, not left open")
    }

    @Test
    fun theReportedAnswerHtmlLabelWithEmptyBodyFailsTheOpen() {
        assertNotMedia(FakeSource("text/html; charset=UTF-8", ByteArray(0)), "html", "empty")
    }

    @Test
    fun anHtmlErrorPageFailsTheOpen() {
        assertNotMedia(FakeSource("text/html", "<!DOCTYPE html><html>Link expired</html>".encodeToByteArray()), "html", "html")
    }

    @Test
    fun aJsonRefusalFailsTheOpen() {
        assertNotMedia(FakeSource("application/json", "{\"error\":\"not cached\"}".encodeToByteArray()), "other", "json")
    }

    @Test
    fun aVideoMislabelledAsHtmlPlaysWithItsBytesUnchanged() {
        val video = ByteArray(300) { (it * 31 + 7).toByte() }
        (byteArrayOf(0, 0, 0, 0x20) + "ftypisom".encodeToByteArray()).copyInto(video)
        val fake = FakeSource("text/html", video)
        val guard = NotMediaGuardDataSource(fake, movieUrl)
        assertEquals(video.size.toLong(), guard.open(spec()), "open length")
        assertContentEquals(video, readAll(guard), "every byte in order once")
        assertEquals(video.size, fake.bytesServed, "upstream read exactly once through")
    }

    @Test
    fun anHlsPlaylistUnderATextLabelPassesUnchanged() {
        val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10,\nseg1.ts\n".encodeToByteArray()
        val guard = NotMediaGuardDataSource(FakeSource("text/plain", playlist), movieUrl)
        guard.open(spec())
        assertContentEquals(playlist, readAll(guard), "playlist bytes")
    }

    @Test
    fun aMediaLabelIsNotReadAhead() {
        val fake = FakeSource("video/mp4", "<html>".encodeToByteArray())
        NotMediaGuardDataSource(fake, movieUrl).open(spec())
        assertEquals(0, fake.bytesServed, "nothing peeked under a video label")
        val octet = FakeSource("application/octet-stream", ByteArray(0))
        NotMediaGuardDataSource(octet, movieUrl).open(spec())
        assertEquals(0, octet.bytesServed, "nothing peeked under octet-stream")
    }

    @Test
    fun aSidecarUrlThroughTheSameChainIsNeverJudged() {
        val fake = FakeSource("text/html", "<html>".encodeToByteArray())
        NotMediaGuardDataSource(fake, movieUrl).open(spec("https://subs.example/en.srt"))
        assertEquals(0, fake.bytesServed, "not the movie url: no read-ahead")
        assertEquals(0, fake.closes, "not closed")
    }
}

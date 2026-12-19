package com.nuvio.app.features.player

import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotMediaResponsePolicyTest {

    private fun notMedia(contentType: String?, head: String): Boolean =
        notMedia(contentType, head.encodeToByteArray())

    private fun notMedia(contentType: String?, head: ByteArray): Boolean =
        NotMediaResponsePolicy.isDefinitelyNotMedia(
            PlaybackFailureProps.contentTypeClass(contentType),
            PlaybackFailureProps.bodyClass(head),
            NotMediaResponsePolicy.xmlRootOf(head),
        )

    private val mp4Head = byteArrayOf(0, 0, 0, 0x20) + "ftypisom".encodeToByteArray()
    private val mkvHead = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1, 2, 3, 4)
    private val binaryHead = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0x90.toByte(), 0x10, 0x20, 0x30)

    @Test
    fun theReportedAnswerHtmlLabelWithEmptyBodyIsNotMedia() {
        assertTrue(notMedia("text/html; charset=utf-8", ""), "html + empty (12-18 reports)")
    }

    @Test
    fun anHtmlErrorPageIsNotMediaUnderAnyLabel() {
        assertTrue(notMedia("text/html", "<!DOCTYPE html><html><head>"), "text/html page")
        assertTrue(notMedia("application/octet-stream", "<html><body>Link expired"), "octet-stream page")
        assertTrue(notMedia("video/mp4", "  <html>"), "video label page")
        assertTrue(notMedia(null, "<!doctype html>"), "no label page")
        assertTrue(notMedia("text/html", "<?xml version=\"1.0\"?><html"), "xhtml page")
        assertTrue(notMedia("text/html", "File not found"), "plain text under html")
    }

    @Test
    fun aJsonRefusalIsNotMedia() {
        assertTrue(notMedia("application/json", "{\"error\":\"expired\"}"), "json api answer")
        assertTrue(notMedia("application/octet-stream", "[]"), "json under octet")
    }

    @Test
    fun mediaBytesWinOverAWrongLabel() {
        assertFalse(notMedia("text/html", mp4Head), "mp4 served as text/html")
        assertFalse(notMedia("text/html", mkvHead), "mkv served as text/html")
        assertFalse(notMedia("text/html", binaryHead), "binary served as text/html")
        assertFalse(notMedia("text/html", byteArrayOf(0x47, 0x40, 0x11, 0x10)), "ts served as text/html")
        assertFalse(notMedia("application/octet-stream", mp4Head), "mp4 as octet-stream")
        assertFalse(notMedia(null, binaryHead), "binary with no label")
    }

    @Test
    fun playlistsAndManifestsAreLeftToTheEngine() {
        assertFalse(notMedia("application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-VERSION:3"), "hls apple label")
        assertFalse(notMedia("audio/mpegurl", "#EXTM3U"), "hls audio label")
        assertFalse(notMedia("text/plain", "﻿#EXTM3U\n"), "hls text/plain label")
        assertFalse(notMedia("text/html", "#EXTM3U\n"), "hls under an html label")
        assertFalse(notMedia("application/dash+xml", "<?xml version=\"1.0\"?><MPD"), "dash manifest")
        assertFalse(notMedia("text/plain", "1\n00:00:01,000 --> 00:00:02,000"), "srt subtitle text")
    }

    @Test
    fun anEmptyBodyUnderANonHtmlLabelIsLeftToTheEngine() {
        assertFalse(notMedia("application/octet-stream", ""), "empty octet")
        assertFalse(notMedia("video/mp4", ""), "empty video")
        assertFalse(notMedia(null, ""), "empty unlabelled")
    }

    @Test
    fun anXmlErrorDocumentIsNotMedia() {
        assertTrue(notMedia("application/xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>AccessDenied</Code>"), "storage error, xml label (12-19 report)")
        assertTrue(notMedia(null, "<?xml version=\"1.0\"?><Error><Code>ExpiredToken"), "expired link, unknown label")
        assertTrue(notMedia("video/x-matroska", "<?xml version=\"1.0\"?>\n<!-- note -->\n<response status=\"fail\">"), "xml error under a video label")
    }

    @Test
    fun xmlThatMayBeMediaIsLeftToTheEngine() {
        assertFalse(notMedia("application/xml", "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash\">"), "dash under xml label")
        assertFalse(notMedia("application/ttml+xml", "<?xml version=\"1.0\"?><tt xmlns=\"http://www.w3.org/ns/ttml\">"), "ttml subtitle")
        assertFalse(notMedia(null, "<?xml version=\"1.0\"?><tt:tt xmlns:tt=\"x\">"), "prefixed ttml")
        assertFalse(notMedia("application/smil+xml", "<?xml version=\"1.0\"?><smil>"), "smil")
        assertFalse(notMedia("application/xml", "<?xml version=\"1.0\"?>"), "root not yet in the peeked bytes")
    }

    // 12-19 sim pass: an XML error document was worded "sent a web page", which it is not.
    @Test
    fun anXmlOrJsonAnswerIsWordedAsAnErrorMessage() {
        assertEquals(NotMediaResponsePolicy.Wording.ERROR_MESSAGE, NotMediaResponsePolicy.wordingFor("xml"))
        assertEquals(NotMediaResponsePolicy.Wording.ERROR_MESSAGE, NotMediaResponsePolicy.wordingFor("json"))
    }

    @Test
    fun anHtmlOrEmptyAnswerIsWordedAsAWebPage() {
        assertEquals(NotMediaResponsePolicy.Wording.WEB_PAGE, NotMediaResponsePolicy.wordingFor("html"))
        assertEquals(NotMediaResponsePolicy.Wording.WEB_PAGE, NotMediaResponsePolicy.wordingFor("empty"))
        assertEquals(NotMediaResponsePolicy.Wording.WEB_PAGE, NotMediaResponsePolicy.wordingFor("text"))
    }
}

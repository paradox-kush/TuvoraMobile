package com.nuvio.app.features.player

import com.nuvio.app.core.telemetry.api.DiagEntry
import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner report 12-13 (ZCW9BCYB): an Xtream movie failed as "unsupported" and nothing said whether the provider sent a
 * video at all. The player's own response is now classed (never kept) so the failure line says what came back.
 */
class PlaybackResponseLedgerTest {
    private fun bytes(text: String) = text.encodeToByteArray()

    @Test
    fun anErrorPageIsHtml() {
        assertEquals("html", PlaybackFailureProps.bodyClass(bytes("<html><head><title>Error</title>")))
        assertEquals("html", PlaybackFailureProps.bodyClass(bytes("﻿  \n<!DOCTYPE html><html>")))
    }

    @Test
    fun videoContainersAreNamedByTheirMagicBytes() {
        val mp4 = byteArrayOf(0, 0, 0, 0x20) + bytes("ftypisom")
        assertEquals("mp4", PlaybackFailureProps.bodyClass(mp4))
        assertEquals("mkv", PlaybackFailureProps.bodyClass(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1)))
        assertEquals("ts", PlaybackFailureProps.bodyClass(byteArrayOf(0x47, 0x40, 0x00, 0x10)))
    }

    @Test
    fun textAnswersAreNamedByTheirShape() {
        assertEquals("hls", PlaybackFailureProps.bodyClass(bytes("#EXTM3U\n#EXT-X-VERSION:3")))
        assertEquals("json", PlaybackFailureProps.bodyClass(bytes("{\"user_info\":{\"auth\":0}}")))
        assertEquals("xml", PlaybackFailureProps.bodyClass(bytes("<?xml version=\"1.0\"?><MPD")))
        assertEquals("text", PlaybackFailureProps.bodyClass(bytes("Access denied")))
        assertEquals("empty", PlaybackFailureProps.bodyClass(ByteArray(0)))
        assertEquals("binary", PlaybackFailureProps.bodyClass(byteArrayOf(0x00, 0x01, 0xFF.toByte(), 0x7F)))
    }

    @Test
    fun everyBodyClassIsInTheClosedSet() {
        val samples = listOf(
            bytes("<html>"), bytes("#EXTM3U"), bytes("{}"), bytes("<?xml"), bytes("hi"), ByteArray(0), byteArrayOf(0x47), byteArrayOf(9, 0, 0),
        )
        samples.forEach { assertTrue(PlaybackFailureProps.bodyClass(it) in PlaybackFailureProps.BODY_CLASS, it.contentToString()) }
    }

    @Test
    fun theLedgerGivesTheLastAnswerOnlyWhileFresh() {
        val ledger = PlaybackResponseLedger()
        ledger.note(nowMs = 1_000L, contentType = "text/html; charset=utf-8", head = bytes("<html>"))
        assertEquals(mapOf("content_type_class" to "html", "body_class" to "html"), ledger.factsAt(2_000L))
        assertEquals(emptyMap(), ledger.factsAt(1_000L + PlaybackResponseLedger.FRESH_MS + 1), "a stale answer says nothing")
    }

    @Test
    fun aNewPlaybackForgetsThePreviousAnswer() {
        val ledger = PlaybackResponseLedger()
        ledger.note(nowMs = 1_000L, contentType = "video/mp4", head = byteArrayOf(0, 0, 0, 0x20) + bytes("ftyp"))
        ledger.begin()
        assertEquals(emptyMap(), ledger.factsAt(1_500L))
    }

    @Test
    fun theFailureLineCarriesWhatCameBack() {
        val out = mutableListOf<DiagEntry>()
        val r = PlaybackFailureTrailRecorder(
            PlaybackFailureTrail.Surface.VOD, sourceUrl = "http://h/movie/u/p/1.mp4", nowMs = { 1L }, sink = { out += it },
        )
        r.onError(
            "Input does not start with the #EXTM3U header. [ERROR_CODE_PARSING_MANIFEST_MALFORMED]",
            engine = "exoplayer",
            response = mapOf("content_type_class" to "html", "body_class" to "html"),
        )
        assertEquals("html", out.single().fields["body_class"])
        assertEquals("html", out.single().fields["content_type_class"])
    }
}

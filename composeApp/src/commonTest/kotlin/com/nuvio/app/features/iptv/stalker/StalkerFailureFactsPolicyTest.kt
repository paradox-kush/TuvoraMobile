package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.core.telemetry.api.PlaybackFailureProps
import com.nuvio.app.core.telemetry.internal.DiagTrailPolicy
import com.nuvio.app.core.telemetry.internal.PlaybackTelemetryPrivacy
import com.nuvio.app.core.telemetry.api.DiagArea
import com.nuvio.app.core.telemetry.api.DiagEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StalkerFailureFactsPolicyTest {
    private val p = StalkerFailureFactsPolicy

    @Test
    fun `the mag identity headers read as mag_fallback and the player profile as neutral`() {
        assertEquals("mag_fallback", p.identity(mapOf("User-Agent" to "MAG250", "X-User-Agent" to "Model: MAG250")), "mag")
        assertEquals("mag_fallback", p.identity(mapOf("x-user-agent" to "Model: MAG250")), "case")
        assertEquals("neutral", p.identity(mapOf("User-Agent" to "libmpv", "Accept" to "*/*")), "neutral")
        assertEquals("neutral", p.identity(emptyMap()), "none")
    }

    @Test
    fun `the link is remint when forced else static or minted`() {
        assertEquals("remint", p.link(staticUrl = false, forceMint = true), "forced")
        assertEquals("remint", p.link(staticUrl = true, forceMint = true), "forced wins")
        assertEquals("static", p.link(staticUrl = true, forceMint = false), "static cmd")
        assertEquals("minted", p.link(staticUrl = false, forceMint = false), "first mint")
    }

    @Test
    fun `the stream host is portal for the same host on any port or scheme`() {
        assertEquals("portal", p.streamHost("http://portal.example:8080", "http://portal.example:8080/live/1.ts"), "same")
        assertEquals("portal", p.streamHost("https://Portal.Example", "http://portal.example/x"), "scheme and case")
    }

    @Test
    fun `the stream host is other for a different host and unknown when it cannot be compared`() {
        assertEquals("other", p.streamHost("http://portal.example", "http://cdn.example/x.ts"), "cdn")
        assertEquals("unknown", p.streamHost(null, "http://cdn.example/x.ts"), "no portal")
        assertEquals("unknown", p.streamHost("http://portal.example", null), "no stream")
        assertEquals("unknown", p.streamHost("http://portal.example", "rtsp://cdn.example/x"), "unparseable stream")
        assertEquals("unknown", p.streamHost("", "http://cdn.example/x"), "blank portal")
    }

    @Test
    fun `the facts hold only registered tokens and survive the diag trail allow-list`() {
        val facts = p.facts(
            requestHeaders = mapOf("X-User-Agent" to "Model: MAG250"),
            staticUrl = false, forceMint = true,
            portalBaseUrl = "http://secret-portal.example", streamUrl = "http://cdn-secret.example/live/1.ts?token=abc",
        )
        assertEquals(setOf("stalker_identity", "stalker_link", "stream_host"), facts.keys)
        assertTrue(facts["stalker_identity"] in PlaybackFailureProps.STALKER_IDENTITY, "identity")
        assertTrue(facts["stalker_link"] in PlaybackFailureProps.STALKER_LINK, "link")
        assertTrue(facts["stream_host"] in PlaybackFailureProps.STREAM_HOST, "host")
        assertTrue(facts.values.none { "secret" in it || "token" in it }, "no host or token text")
        assertTrue(PlaybackTelemetryPrivacy.violations(facts).isEmpty(), "privacy validator")
        val entry = DiagTrailPolicy.sanitize(DiagEntry(atMs = 1L, area = DiagArea.PLAYBACK, code = "playback_failed", fields = LinkedHashMap<String, Any>(facts)))!!
        assertEquals(facts, entry.fields, "none dropped by the allow-list")
    }
}

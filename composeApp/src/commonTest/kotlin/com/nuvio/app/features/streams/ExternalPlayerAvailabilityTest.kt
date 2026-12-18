package com.nuvio.app.features.streams

import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.servers.ServerPlaybackTarget
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExternalPlayerAvailabilityTest {
    private val addon = StreamItem(name = "1080p", url = "https://cdn.example/v.mkv", addonName = "A", addonId = "a")
    private val server = StreamItem(
        name = "Movie",
        addonName = "Jellyfin · Den",
        addonId = "server:c1",
        serverTarget = ServerPlaybackTarget(ServerItemRef("c1", "item"), mediaSourceId = null),
    )

    @Test
    fun `server streams never leave the app`() {
        assertFalse(ExternalPlayerAvailability.canHandOff(server), "listed server stream")
        assertFalse(ExternalPlayerAvailability.canHandOff(server.copy(url = "https://s.example/Videos/1/stream?PlaySessionId=x")), "prepared server stream")
        assertFalse(ExternalPlayerAvailability.canHandOffProvider("server:c1"), "playing server source")
    }

    @Test
    fun `clearkey streams never leave the app`() {
        val drm = addon.copy(behaviorHints = StreamBehaviorHints(clearKeys = "00112233445566778899aabbccddeeff:00112233445566778899aabbccddeeff"))
        assertFalse(ExternalPlayerAvailability.canHandOff(drm), "listed clearkey stream")
        assertFalse(ExternalPlayerAvailability.routeExternally(drm, externalPlaybackReady = true), "setting on, clearkey stream")
        assertFalse(ExternalPlayerAvailability.routeExternally(drm, externalPlaybackReady = false, forceExternal = true), "forced external, clearkey stream")
    }

    @Test
    fun `ordinary streams can be handed off`() {
        assertTrue(ExternalPlayerAvailability.canHandOff(addon), "add-on stream")
        assertTrue(ExternalPlayerAvailability.canHandOffProvider("a"), "add-on provider")
        assertTrue(ExternalPlayerAvailability.canHandOffProvider(null), "unknown provider")
        assertFalse(ExternalPlayerAvailability.canHandOff(null), "nothing to hand off")
    }

    @Test
    fun `routing honours the setting force flags and the server rule`() {
        assertTrue(ExternalPlayerAvailability.routeExternally(addon, externalPlaybackReady = true), "setting on")
        assertTrue(ExternalPlayerAvailability.routeExternally(addon, externalPlaybackReady = false, forceExternal = true), "forced external")
        assertFalse(ExternalPlayerAvailability.routeExternally(addon, externalPlaybackReady = true, forceInternal = true), "forced internal")
        assertFalse(ExternalPlayerAvailability.routeExternally(addon, externalPlaybackReady = false), "setting off")
        assertFalse(ExternalPlayerAvailability.routeExternally(server, externalPlaybackReady = true), "setting on, server stream")
        assertFalse(ExternalPlayerAvailability.routeExternally(server, externalPlaybackReady = false, forceExternal = true), "forced external, server stream")
    }

    @Test
    fun `iptv links already spent by the player are never handed off from inside it`() {
        // A Stalker or Xtream link is single-use or short-lived: this player already spent it, so the external
        // player would get a dead link. The stream list mints a fresh one, so the handoff there is unaffected.
        assertFalse(ExternalPlayerAvailability.canHandOffPlaying("xtream", ownSourceContent = true, ownSourceProvider = true), "direct lane")
        assertFalse(ExternalPlayerAvailability.canHandOffPlaying("stalker", ownSourceContent = true, ownSourceProvider = false), "stalker direct lane")
        assertFalse(ExternalPlayerAvailability.canHandOffPlaying("xtream-match:acc1", ownSourceContent = false, ownSourceProvider = true), "TMDB-matched lane")
        assertFalse(ExternalPlayerAvailability.canHandOffPlaying("server:c1", ownSourceContent = false, ownSourceProvider = false), "server source")
        assertTrue(ExternalPlayerAvailability.canHandOffPlaying("a", ownSourceContent = false, ownSourceProvider = false), "add-on stream")
        assertTrue(ExternalPlayerAvailability.canHandOff(addon.copy(addonId = "xtream-match:acc1")), "stream list re-mints, so it still hands off")
    }
}

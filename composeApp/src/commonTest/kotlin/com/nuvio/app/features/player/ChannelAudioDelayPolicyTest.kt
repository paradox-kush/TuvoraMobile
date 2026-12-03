package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChannelAudioDelayPolicyTest {

    @Test
    fun `each channel gets its own key and a blank id gets none`() {
        val a = ChannelAudioDelayPolicy.storageKey("xtream:acc1:live:101")
        val b = ChannelAudioDelayPolicy.storageKey("xtream:acc1:live:102")
        assertNotEquals(a, b)
        assertEquals(a, ChannelAudioDelayPolicy.storageKey("  xtream:acc1:live:101 "), "trimmed")
        assertNull(ChannelAudioDelayPolicy.storageKey(""))
        assertNull(ChannelAudioDelayPolicy.storageKey("   "))
        assertNull(ChannelAudioDelayPolicy.storageKey(null))
    }

    @Test
    fun `a channel key never collides with a per-output audio delay key`() {
        // Per-output keys are bare route names (e.g. "speaker"); the channel key is prefixed.
        assertNotEquals("speaker", ChannelAudioDelayPolicy.storageKey("speaker"))
    }

    @Test
    fun `the offset clamps to ten seconds and to the engine range`() {
        assertEquals(9_000, ChannelAudioDelayPolicy.clamp(9_000))
        assertEquals(10_000, ChannelAudioDelayPolicy.clamp(25_000))
        assertEquals(-10_000, ChannelAudioDelayPolicy.clamp(-60_000))
        assertEquals(350, ChannelAudioDelayPolicy.clamp(350))
        assertEquals(3_000, ChannelAudioDelayPolicy.clamp(4_000, engineMinMs = -3_000, engineMaxMs = 3_000), "Apple TV range")
    }

    @Test
    fun `opening a channel prefers its own value then the output value then zero`() {
        assertEquals(400, ChannelAudioDelayPolicy.initialDelayMs(channelSavedMs = 400, outputSavedMs = 120))
        assertEquals(0, ChannelAudioDelayPolicy.initialDelayMs(channelSavedMs = 0, outputSavedMs = 120), "an explicit zero wins")
        assertEquals(120, ChannelAudioDelayPolicy.initialDelayMs(channelSavedMs = null, outputSavedMs = 120))
        assertEquals(0, ChannelAudioDelayPolicy.initialDelayMs(channelSavedMs = null, outputSavedMs = null))
        assertEquals(10_000, ChannelAudioDelayPolicy.initialDelayMs(channelSavedMs = 40_000, outputSavedMs = null), "old wide value clamps")
    }

    @Test
    fun `only live playback on an engine that can shift audio saves per channel`() {
        assertTrue(ChannelAudioDelayPolicy.persistsForChannel(isLive = true, engineSupportsDelay = true))
        assertFalse(ChannelAudioDelayPolicy.persistsForChannel(isLive = false, engineSupportsDelay = true), "vod")
        assertFalse(ChannelAudioDelayPolicy.persistsForChannel(isLive = true, engineSupportsDelay = false), "AVPlayer")
    }
}

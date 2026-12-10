package com.nuvio.app.features.player

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_brightness_level
import nuvio.composeapp.generated.resources.compose_player_muted
import nuvio.composeapp.generated.resources.compose_player_volume_level
import kotlin.test.Test
import kotlin.test.assertEquals

/** The swipe feedback the main player shows, now shared with the trailer player. */
class GestureLevelFeedbackTest {

    @Test
    fun volumeShowsItsPercentageAndLevel() {
        val feedback = volumeGestureFeedback(PlayerAudioLevel(fraction = 0.426f, isMuted = false))
        assertEquals(Res.string.compose_player_volume_level, feedback.messageRes)
        assertEquals(listOf<Any>("43%"), feedback.messageArgs)
        assertEquals(GestureFeedbackIcon.Volume, feedback.icon)
        assertEquals(0.426f, feedback.level)
        assertEquals(false, feedback.isDanger)
    }

    @Test
    fun mutedVolumeSaysMutedAtZero() {
        val feedback = volumeGestureFeedback(PlayerAudioLevel(fraction = 0.3f, isMuted = true))
        assertEquals(Res.string.compose_player_muted, feedback.messageRes)
        assertEquals(emptyList(), feedback.messageArgs)
        assertEquals(GestureFeedbackIcon.VolumeMuted, feedback.icon)
        assertEquals(0f, feedback.level)
        assertEquals(true, feedback.isDanger)
    }

    @Test
    fun brightnessIsClampedToTheScreenRange() {
        val feedback = brightnessGestureFeedback(1.4f)
        assertEquals(Res.string.compose_player_brightness_level, feedback.messageRes)
        assertEquals(listOf<Any>("100%"), feedback.messageArgs)
        assertEquals(GestureFeedbackIcon.Brightness, feedback.icon)
        assertEquals(1f, feedback.level)
    }
}

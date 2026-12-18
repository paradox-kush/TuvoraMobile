package com.nuvio.app.features.player

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sync 21 review item 7: when the libass add-on subtitle fetch failed, the viewer was left with no
 * subtitle at all (and the URL-bearing exception message was logged raw). It must fall back to the
 * sidecar renderer, which parses SSA on its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibassSubtitleFallbackTest {
    private val ssa = """
        [Script Info]
        ScriptType: v4.00+

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, Bold, Italic, Alignment
        Style: Default,Arial,20,&H00FFFFFF,0,0,2

        [Events]
        Format: Layer, Start, End, Style, Text
        Dialogue: 0,0:00:01.00,0:00:03.00,Default,Hello
    """.trimIndent()

    @Test
    fun aFailedLibassFetchFallsBackToTheSidecar() {
        val context = RuntimeEnvironment.getApplication()
        val player = ExoPlayer.Builder(context).buildWithAssSupportCompat(context = context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val calls = AtomicInteger(0)
        val url = "https://subs.example/abc/sub.ass?token=secret"
        val controller = SidecarSubtitleController(
            scope = scope,
            getPlayer = { player },
            fetchSubtitleText = { _, _ ->
                if (calls.incrementAndGet() == 1) throw IOException("failed to fetch $url") else ssa
            },
        )
        try {
            assertTrue(controller.canAttachAddonSubtitleViaLibass(url, useLibass = true), "test setup: libass path")
            assertTrue(controller.startLibassAddonSubtitle(url))
            val deadline = System.currentTimeMillis() + 10_000
            while (controller.sidecarTimedCues.isEmpty() && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(url, controller.activeSidecarSubtitleKey, "the sidecar took over the chosen subtitle")
            assertTrue(controller.sidecarTimedCues.isNotEmpty(), "the sidecar parsed the subtitle")
            assertEquals(2, calls.get(), "one libass attempt, one sidecar attempt")
        } finally {
            scope.cancel()
            player.releaseWithAssSupportCompat()
        }
    }
}

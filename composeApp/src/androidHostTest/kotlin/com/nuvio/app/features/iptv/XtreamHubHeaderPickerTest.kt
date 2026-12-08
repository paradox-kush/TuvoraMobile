package com.nuvio.app.features.iptv

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Mobile 1.27.0 regression (owner report 2026-12-07): the DR-39 Guide chip made the IPTV hub's header
 * (Live TV / Movies / Series / Guide, search, playlist picker) wider than a phone, and the row does not
 * scroll or wrap, so the playlist picker at its end was squeezed off the right edge. The picker must
 * stay whole and on screen at phone width. Red before the fix (the picker's text is squeezed to
 * nothing / past the edge).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measurement: the default Robolectric fonts measure about 1 dp per character, so nothing overflows.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class XtreamHubHeaderPickerTest {
    @get:Rule
    val compose = createComposeRule()

    private fun header(widthDp: Int, playlistName: String) {
        compose.setContent {
            NuvioTheme(darkTheme = true) {
                Box(Modifier.width(widthDp.dp)) {
                    XtreamHubHeader(
                        accounts = listOf(XtreamAccount(id = "a1", name = playlistName, baseUrl = "http://h", username = "u", password = "p")),
                        selectedAccountId = "a1",
                        sections = XtreamHubSection.entries.toList(),
                        section = XtreamHubSection.LIVE,
                        horizontalPadding = 16.dp,
                        onSelectAccount = {},
                        onSelectSection = {},
                        onAddProvider = {},
                        onSearch = {},
                        onOpenGuide = {},
                    )
                }
            }
        }
    }

    private fun assertPickerWhole(widthDp: Int, playlistName: String) {
        header(widthDp, playlistName)
        val b = compose.onNodeWithText(playlistName, useUnmergedTree = true).getBoundsInRoot()
        assertTrue(b.right <= widthDp.dp, "picker ends at ${b.right}, past the ${widthDp}dp screen")
        assertTrue(b.right - b.left >= 48.dp, "picker text squeezed to ${b.right - b.left}")
    }

    @Test
    fun playlist_picker_stays_on_screen_on_a_small_phone() = assertPickerWhole(360, "My Playlist")

    @Test
    fun a_long_playlist_name_still_leaves_the_picker_on_screen() =
        assertPickerWhole(360, "Premium Worldwide IPTV Subscription Europe")
}

package com.nuvio.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The Live TV "Custom order" hint tells people which menu items to pick. It must name the labels the
 * long-press sheet actually shows (LiveChannelActionSheet: "Move earlier" / "Move later"), not the
 * TV app's "Move up" / "Move down".
 */
class LiveListHintStringsTest {
    private fun english(): Map<String, String> {
        val rel = "src/commonMain/composeResources/values/strings.xml"
        val cwd = File(System.getProperty("user.dir"))
        val file = listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isFile } ?: error("strings.xml not found")
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        return entry.findAll(file.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `the custom order hint names the move actions the channel sheet shows`() {
        val s = english()
        val hint = s.getValue("livetv_list_custom_hint")
        assertTrue(s.getValue("iptv_channel_action_move_earlier") in hint, "hint names the earlier action: $hint")
        assertTrue(s.getValue("iptv_channel_action_move_later") in hint, "hint names the later action: $hint")
    }
}

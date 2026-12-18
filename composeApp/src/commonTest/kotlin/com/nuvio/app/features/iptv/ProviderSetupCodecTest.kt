package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertEquals

/** The setup-code preview's add-on count: the server names the first 8 and sends `addons_total`. */
class ProviderSetupCodecTest {

    private fun preview(addons: String, total: String? = null): SetupPreview {
        val totalField = total?.let { ""","addons_total":$it""" }.orEmpty()
        return ProviderSetupCodec.preview("""{"preview":{"provider_name":"Acme","addons":$addons$totalField}}""")!!
    }

    @Test
    fun `addons_total counts add-ons beyond the names the server lists`() {
        val names = (1..8).joinToString(",", "[", "]") { """{"name":"A$it"}""" }
        val p = preview(names, total = "12")
        assertEquals(12, p.addonsTotal, "server total wins over the capped list")
        assertEquals(8, p.addons.size)
        assertEquals("A1, A2, A3, A4, A5, A6, A7, A8…", p.addonNamesLine())
    }

    @Test
    fun `without addons_total the count falls back to the names given`() {
        val p = preview("""["Cinemeta","Torrentio"]""")
        assertEquals(2, p.addonsTotal, "older server: count is the list length")
        assertEquals("Cinemeta, Torrentio", p.addonNamesLine(), "no ellipsis when every add-on is named")
    }

    @Test
    fun `add-on names arrive as name objects and URL-shaped names are still dropped`() {
        val p = preview("""[{"name":"Cinemeta"},{"name":"https://leak.example.com/manifest.json"},{"url":"x"}]""", total = "3")
        assertEquals(listOf("Cinemeta"), p.addons)
        assertEquals(3, p.addonsTotal)
        assertEquals("Cinemeta…", p.addonNamesLine())
    }

    @Test
    fun `a bad addons_total never counts below the names given`() {
        val abc = """["A","B","C"]"""
        assertEquals(3, preview(abc, total = "1").addonsTotal, "smaller than the list")
        assertEquals(3, preview(abc, total = "-4").addonsTotal, "negative")
        assertEquals(3, preview(abc, total = "\"12\"").addonsTotal, "a string is not a count")
        assertEquals(3, preview(abc, total = "null").addonsTotal, "null")
        assertEquals(3, preview(abc, total = "4.5").addonsTotal, "fractional")
    }
}

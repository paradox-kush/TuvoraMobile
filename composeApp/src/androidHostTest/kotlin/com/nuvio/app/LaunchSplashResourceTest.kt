package com.nuvio.app

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * DR-63: the launch splash files are Tuvora's, and their shape matches [LaunchIntroPolicy].
 * Upstream owns these paths (`files/splash*.json`), so a later sync could restore its Nuvio artwork
 * (or delete ours) unnoticed; this test fails the build if it does.
 */
class LaunchSplashResourceTest {
    private val expectedFiles = listOf(
        "splash.json", "splash_gold.json", "splash_arctic_blue.json", "splash_emerald.json",
        "splash_rose_gold.json", "splash_copper.json", "splash_graphite.json",
    )

    private fun resourcesDir(): File {
        val rel = "src/commonMain/composeResources"
        val cwd = File(System.getProperty("user.dir"))
        return listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isDirectory }
            ?: error("composeResources not found from ${cwd.absolutePath}")
    }

    @Test
    fun everySplashFileIsTuvorasAndMatchesThePolicy() {
        val dir = File(resourcesDir(), "files")
        val found = dir.listFiles { f -> f.name.startsWith("splash") && f.extension == "json" }!!.map { it.name }.sorted()
        assertEquals(expectedFiles.sorted(), found, "splash files present")
        for (name in expectedFiles) {
            val root = Json.parseToJsonElement(File(dir, name).readText()).jsonObject
            assertEquals("Tuvora splash", root["nm"]?.jsonPrimitive?.content, "$name: nm")
            assertEquals(LaunchIntroPolicy.FRAME_RATE, root["fr"]!!.jsonPrimitive.int, "$name: fr")
            assertEquals(LaunchIntroPolicy.TOTAL_FRAMES, root["op"]!!.jsonPrimitive.int, "$name: op")
            val markers = root["markers"]!!.jsonArray.map { it.jsonObject }
                .associateBy({ it["cm"]!!.jsonPrimitive.content }, { it.marker() })
            assertEquals(0 to LaunchIntroPolicy.INTRO_FRAMES, markers["intro"], "$name: intro marker")
            assertEquals(LaunchIntroPolicy.INTRO_FRAMES to LaunchIntroPolicy.LOOP_FRAMES, markers["loop"], "$name: loop marker")
        }
    }

    @Test
    fun launchSymbolFallbackExists() {
        val png = File(resourcesDir(), "drawable/launch_symbol.png")
        assertTrue(png.isFile && png.length() > 0, "launch_symbol.png missing: the Lottie fallback would not match frame 0")
    }

    private fun JsonObject.marker(): Pair<Int, Int> =
        this["tm"]!!.jsonPrimitive.int to this["dr"]!!.jsonPrimitive.int
}

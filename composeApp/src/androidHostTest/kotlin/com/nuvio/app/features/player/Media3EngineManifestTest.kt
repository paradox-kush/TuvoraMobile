package com.nuvio.app.features.player

import androidx.media3.common.MediaLibraryInfo
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The media3 AARs in composeApp/libs are one set built from one Tuvora engine commit
 * (paradox-kush/media, tuvora/build-aars.sh). libs/MANIFEST.txt names that commit and the sha256 of
 * every AAR; each AAR carries the commit in its build stamp. NuvioTV ships the same set (plus the IAMF decoder) and pins
 * the same commit. An upstream merge that swaps an AAR, or a hand-copied AAR, fails here.
 */
class Media3EngineManifestTest {
    private val root: File = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private val libs = File(root, "composeApp/libs")

    private fun manifest(): Pair<Properties, Map<String, String>> {
        val file = File(libs, "MANIFEST.txt")
        assertTrue(file.isFile, "composeApp/libs/MANIFEST.txt missing (copy it with the AAR set)")
        val props = Properties()
        val hashes = linkedMapOf<String, String>()
        file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val sum = Regex("^([0-9a-f]{64})\\s+(\\S+)$").find(line)
            if (sum != null) hashes[sum.groupValues[2]] = sum.groupValues[1]
            else line.split("=", limit = 2).let { props[it[0]] = it.getOrElse(1) { "" } }
        }
        return props to hashes
    }

    @Test
    fun manifestNamesTheExpectedEngineCommitAndSet() {
        val (props, hashes) = manifest()
        assertEquals(EXPECTED_ENGINE_COMMIT, props.getProperty("engine_commit"), "engine commit in MANIFEST.txt")
        assertEquals(EXPECTED_AARS, hashes.keys.toSortedSet(), "AAR set in MANIFEST.txt")
    }

    @Test
    fun everyAarMatchesItsManifestHashAndStamp() {
        val (_, hashes) = manifest()
        hashes.forEach { (name, sha) ->
            val aar = File(libs, name)
            assertTrue(aar.isFile, "missing $name")
            assertEquals(sha, sha256(aar), "sha256 of $name")
            val stamp = ZipFile(aar).use { zip ->
                val entry = zip.getEntry("tuvora-engine-build.properties")
                assertNotNull(entry, "$name has no engine build stamp")
                Properties().apply { zip.getInputStream(entry).use { load(it) } }
            }
            assertEquals(EXPECTED_ENGINE_COMMIT, stamp.getProperty("engine_commit"), "engine commit stamped in $name")
        }
    }

    @Test
    fun noUnlistedMedia3AarInLibs() {
        val (_, hashes) = manifest()
        val media3 = libs.listFiles().orEmpty().map { it.name }.filter { MEDIA3_AAR.matches(it) }.toSortedSet()
        assertEquals(hashes.keys.toSortedSet(), media3, "media3 AARs in composeApp/libs vs MANIFEST.txt")
    }

    @Test
    fun theClasspathCarriesTheStampedEngine() {
        assertEquals("1.11.0", MediaLibraryInfo.VERSION, "media3 version on the classpath")
        val stamp = javaClass.classLoader!!.getResourceAsStream("androidx/media3/tuvora-engine/lib-extractor-release.properties")
        assertNotNull(stamp, "lib-extractor on the test classpath carries no Tuvora engine stamp")
        val props = Properties().apply { stamp!!.use { load(it) } }
        assertEquals(EXPECTED_ENGINE_COMMIT, props.getProperty("engine_commit"), "engine commit of the classpath lib-extractor")
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val EXPECTED_ENGINE_COMMIT = "edd2e2eddb875615d23c7fc2113e7e34010718f0"
        val EXPECTED_AARS = sortedSetOf(
            "lib-common-release.aar", "lib-datasource-okhttp-release.aar", "lib-datasource-release.aar",
            "lib-decoder-av1-release.aar", "lib-decoder-ffmpeg-release.aar",
            "lib-decoder-mpegh-release.aar", "lib-exoplayer-hls-release.aar", "lib-exoplayer-release.aar",
            "lib-extractor-release.aar",
        )
        val MEDIA3_AAR = Regex(
            "lib-(common|container|database|datasource.*|decoder.*|effect|exoplayer.*|extractor|session|ui.*)-release\\.aar",
        )
    }
}

package com.nuvio.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * B318: the link sign-in button said "Open nuvio.tv/link" while the app opens tuvora.co/link.
 * No user-visible string may name upstream's nuvio.tv host, except the explicit allowlist.
 */
class NoUpstreamHostInStringsTest {
    // Keys that deliberately name upstream's hosted backend (custom-server dialog, inert in Tuvora).
    private val allowedKeys = setOf("server_error_official_active", "server_error_official_available")

    private fun resourcesDir(): File {
        val rel = "src/commonMain/composeResources"
        val cwd = File(System.getProperty("user.dir"))
        return listOf(File(cwd, rel), File(cwd, "composeApp/$rel")).firstOrNull { it.isDirectory }
            ?: error("composeResources not found from ${cwd.absolutePath}")
    }

    @Test
    fun noStringMentionsNuvioTvHostOutsideAllowlist() {
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val files = resourcesDir().walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()
        assertTrue(files.isNotEmpty(), "no string resource files found")
        val offenders = files.flatMap { file ->
            entry.findAll(file.readText()).mapNotNull { m ->
                val (key, value) = m.destructured
                if (key !in allowedKeys && value.contains("nuvio.tv", ignoreCase = true)) "${file.parentFile.name}/${file.name}:$key" else null
            }.toList()
        }
        assertTrue(offenders.isEmpty(), "strings still name nuvio.tv (use tuvora.co): $offenders")
    }
}

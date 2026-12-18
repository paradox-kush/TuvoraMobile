package com.nuvio.app.core.diagnostics

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-TV-10 (TV; the phone app merges the same provider): Background ANR inside
 * io.sentry.android.core.SentryPerformanceProvider.onCreate. It runs before Application.onCreate in every process
 * start and only serves performance tracing / app-start profiling, which the app keeps off. The app manifest removes it.
 *
 * Red on the old code: the manifest had no tools:node="remove" entry for the provider.
 */
class SentryProviderManifestTest {

    @Test
    fun sentryPerformanceProviderIsRemovedFromTheMergedManifest() {
        val path = "androidApp/src/main/AndroidManifest.xml"
        val file = listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("not found: $path")
        val provider = Regex("""<provider\b[^>]*>""").findAll(file.readText())
            .map { it.value }
            .firstOrNull { "io.sentry.android.core.SentryPerformanceProvider" in it }
        assertTrue(provider != null, "SentryPerformanceProvider entry missing from the app manifest")
        assertTrue("tools:node=\"remove\"" in provider, "SentryPerformanceProvider must carry tools:node=\"remove\"")
    }
}

package com.nuvio.app.features.assistant

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-PHONE-2: the store (Play) flavor removes FOREGROUND_SERVICE, but the ChatGPT sign-in keep-alive (a
 * foreground service) stayed declared and was started, so every Play sign-in crashed 30 s later. Every foreground
 * service composeApp declares must either be removed in the store manifest or be one whose start is guarded by
 * ForegroundServicePermission (listed here, with the guard in its launch code).
 */
class StoreManifestForegroundServiceTest {
    private val guarded = setOf(
        // RecordingServiceLaunch: plain start without the permission; never startForegroundService.
        "com.nuvio.app.features.recordings.internal.RecordingService",
    )

    private fun file(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("not found: $path")

    @Test
    fun everyForegroundServiceIsRemovedOrGuardedInStoreBuilds() {
        val store = file("androidApp/src/playstore/AndroidManifest.xml").readText()
        if (!Regex("""android\.permission\.FOREGROUND_SERVICE"\s+tools:node="remove"""").containsMatchIn(store)) return
        val declared = Regex("""<service\s+android:name="([^"]+)"[^>]*android:foregroundServiceType="[^"]+"""")
            .findAll(file("composeApp/src/androidMain/AndroidManifest.xml").readText())
            .map { it.groupValues[1] }
            .filterNot { it.startsWith("androidx.") }
            .toList()
        assertTrue(declared.isNotEmpty(), "parsed the composeApp services")
        for (service in declared) {
            val removed = Regex("""android:name="${Regex.escape(service)}"\s+tools:node="remove"""").containsMatchIn(store)
            assertTrue(removed || service in guarded, "$service is a foreground service but store builds have no FOREGROUND_SERVICE")
        }
    }
}

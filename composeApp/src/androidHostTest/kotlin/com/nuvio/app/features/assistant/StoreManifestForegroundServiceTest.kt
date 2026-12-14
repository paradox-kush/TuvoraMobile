package com.nuvio.app.features.assistant

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-PHONE-2: a foreground service declared in a store (Play) build whose permissions the build does not
 * hold is started, cannot call startForeground(), and Android kills the app 30 s later. Store builds now keep
 * FOREGROUND_SERVICE for the recorder (dataSync), so the rule is per service: every foreground service composeApp or
 * the app declares is either removed in the store manifest, or FOREGROUND_SERVICE and the permission of its type (as
 * the store build sees it, after overrides) are both present there.
 */
class StoreManifestForegroundServiceTest {

    private fun file(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("not found: $path")

    private class Service(val name: String, val type: String?, val removed: Boolean)

    private val elementRegex = Regex("""<(service|uses-permission)\b([^>]*?)/?>""", RegexOption.DOT_MATCHES_ALL)

    private fun attr(attrs: String, name: String): String? =
        Regex("""$name="([^"]*)"""").find(attrs)?.groupValues?.get(1)

    private fun services(xml: String): List<Service> = elementRegex.findAll(xml)
        .filter { it.groupValues[1] == "service" }
        .map { val a = it.groupValues[2]; Service(attr(a, "android:name")!!, attr(a, "android:foregroundServiceType"), attr(a, "tools:node") == "remove") }
        .toList()

    /** Permissions declared (not removed) in [xml], and those [xml] removes. */
    private fun permissions(xml: String): Pair<Set<String>, Set<String>> {
        val all = elementRegex.findAll(xml).filter { it.groupValues[1] == "uses-permission" }.map { it.groupValues[2] }.toList()
        val removed = all.filter { attr(it, "tools:node") == "remove" }.mapNotNull { attr(it, "android:name") }.toSet()
        val declared = all.filterNot { attr(it, "tools:node") == "remove" }.mapNotNull { attr(it, "android:name") }.toSet()
        return declared to removed
    }

    /** `dataSync` -> FOREGROUND_SERVICE_DATA_SYNC; shortService needs none. */
    private fun typePermission(type: String): String? =
        if (type == "shortService") null
        else "android.permission.FOREGROUND_SERVICE_" + type.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()

    private val composeApp get() = file("composeApp/src/androidMain/AndroidManifest.xml").readText()
    private val appMain get() = file("androidApp/src/main/AndroidManifest.xml").readText()
    private val store get() = file("androidApp/src/playstore/AndroidManifest.xml").readText()

    @Test
    fun everyForegroundServiceIsRemovedOrHasItsPermissionsInStoreBuilds() {
        val (storeDeclared, storeRemoved) = permissions(store)
        val granted = (permissions(composeApp).first + permissions(appMain).first + storeDeclared) - storeRemoved
        val storeServices = services(store).associateBy { it.name }
        val declared = (services(composeApp) + services(appMain))
            .filter { it.type != null && !it.removed && !it.name.startsWith("androidx.") }
        assertTrue(declared.size >= 3, "parsed the foreground services (recorder, sign-in, now playing)")
        for (service in declared) {
            val override = storeServices[service.name]
            if (override?.removed == true) continue
            val type = override?.type ?: service.type!!
            assertTrue("android.permission.FOREGROUND_SERVICE" in granted, "${service.name} stays in store builds without FOREGROUND_SERVICE")
            for (t in type.split("|")) {
                val needed = typePermission(t) ?: continue
                assertTrue(needed in granted, "${service.name} runs as $t in store builds without $needed")
            }
        }
    }

    /** Owner request 12-13: recordings work on Play, as dataSync (saving a stream to disk), never mediaPlayback there. */
    @Test
    fun theRecorderStaysInStoreBuildsAsDataSync() {
        // Read from the manifest rather than naming another feature's internal class here (ArchitectureTest R2a).
        val recorder = services(composeApp).map { it.name }.single { it.endsWith(".recordings.internal.RecordingService") }
        val override = services(store).firstOrNull { it.name == recorder }
        assertFalse(override?.removed == true, "recordings must be available in store builds")
        assertEquals("dataSync", override?.type, "store builds record as dataSync")
        assertTrue("tools:replace=\"android:foregroundServiceType\"" in store, "the override replaces the library's type")
        val (_, removed) = permissions(store)
        assertTrue("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" in removed, "no mediaPlayback foreground service on Play")
        assertFalse("android.permission.FOREGROUND_SERVICE" in removed)
        assertFalse("android.permission.FOREGROUND_SERVICE_DATA_SYNC" in removed)
    }
}

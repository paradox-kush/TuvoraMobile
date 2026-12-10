package com.nuvio.app.arch

import com.lemonappdev.konsist.api.Konsist
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Architecture enforcement (rules doc Rule 6) — the mechanism that makes the design stick. JVM-only:
 * Konsist is a static source scan, so it runs once on the host test set, not per platform.
 *
 * Fork side = UPSTREAM-ABSENT paths (verified via `git cat-file -e origin/cmp-rewrite:<path>`), NOT a
 * features/ name list: fork-only code also lives under core/{analytics,diag,memory,rec} and as a few
 * files inside shared dirs. RE-VERIFY the fork set at every upstream sync.
 *
 * Baseline-and-ratchet: ~200 pre-existing objects + 26 crossing files cannot be greened today, so the
 * baseline in [ArchBaseline] freezes them; the test fails only on NEW violations and the baseline only
 * shrinks (each seam deletes its entries). A wrong fork set bakes wrong entries into the baseline —
 * and baseline entries are forever — which is why the set is computed, not guessed.
 */
class ArchitectureTest {

    // Only THIS checkout's sources. Nested worktrees (wt/…) hold their own copy of composeApp/src and
    // must not be scanned. scopeFromProject/Module/SourceSet parse EVERY .kt under the project root
    // before filtering (Konsist 0.17 KoFileDeclarationProvider), so 60+ nested worktrees (~140k files)
    // ran the test out of heap and wedged it. scopeFromDirectory walks only the given directory,
    // relative to the nearest project root — this checkout's, also when the checkout itself is a wt/.
    private val files: List<Pair<String, String>> =
        Konsist.scopeFromDirectory("composeApp/src").files.map { it.path to it.text }

    // --- fork-side definition (upstream absence, not directory naming) ---
    private val forkPaths = listOf(
        "/features/radar/", "/features/iptv/", "/features/epg/", "/features/livetv/", "/features/dev/", "/features/recordings/",
        // Sync 19: upstream now owns the flat `features/calendar` package (episode calendar core); the fork's
        // Calendar feature is its api/ + internal/ halves, which upstream does not have.
        "/features/announcements/", "/features/calendar/api/", "/features/calendar/internal/", "/features/sportsdetail/",
        // Tuvora Assistant (2026-12-04): absent upstream, so fork side; it reuses iptv's BoundedLoad.
        "/features/assistant/",
        // Signed-in devices (2026-12-10): absent upstream, so fork side; reached from upstream's Account page only
        // through core/contracts/SignedInDevices.kt.
        "/features/devices/",
        // Tracker sign-ins kept in the account + "Sign in from your phone" (2026-12-10): absent upstream. The upstream
        // Trakt / Simkl repositories reach it only through core/contracts/TrackerSignIns.kt.
        "/features/trackersync/",
        "/core/analytics/", "/core/db/", "/core/diag/", "/core/memory/", "/core/rec/", "/core/telemetry/",
    )
    private val forkFiles = listOf("ImmersivePlaybackGate.kt", "TraktTrackerSignIn.kt")
    private fun isForkFile(path: String) =
        forkPaths.any { path.contains(it) } || forkFiles.any { path.endsWith("/$it") }
    private fun isWiringFile(path: String) =
        path.endsWith("/com/nuvio/app/FeatureWiring.kt") ||
        // Logic-port half of the composition root, split out so Apple TV (:tvosCore) shares the list.
        path.endsWith("/com/nuvio/app/FeatureContributions.kt") ||
        path.endsWith("/com/nuvio/app/AndroidFeatureWiring.kt") ||
        // iOS twin of AndroidFeatureWiring (platform factories that need iOS-only APIs).
        path.endsWith("/com/nuvio/app/IosFeatureWiring.kt")

    // fork FEATURE refs (R2b) + fork-only core SUBSYSTEM refs (R2d — rec+memory get ports;
    // analytics+diag are DELIBERATELY EXEMPT: cross-cutting telemetry, accepted as thin diff).
    private val forkRef = Regex("""\bcom\.nuvio\.app\.features\.(radar|iptv|epg|livetv|dev|announcements|calendar\.(?:api|internal)|recordings|sportsdetail|assistant|devices|trackersync)\.""")
    private val forkCoreRef = Regex("""\bcom\.nuvio\.app\.core\.(rec|memory)\.""")

    // Strip block + WHOLE-LINE // comments only. A naive //.* eats the // in "https://…" literals and
    // silently disables enforcement for that line (an invisible false NEGATIVE).
    private fun stripComments(text: String): String =
        text.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""(?m)^\s*//.*$"""), "")

    private fun rel(path: String) = path.substringAfter("/composeApp/src/")

    @Test
    fun `the scan covers this checkout's sources`() {
        // Guard against a vacuous pass: every rule below iterates [files].
        assertTrue(files.size > 200, "scanned only ${files.size} source files")
        assertTrue(files.any { (p, _) -> isWiringFile(p) }, "composition root not in the scan")
    }

    @Test
    fun `the fork's own media-server feature stays deleted (Jellyfin and Emby live in features-servers)`() {
        // 13th upstream sync: Jellyfin/Emby is upstream's features/servers on every platform. A second
        // implementation under features/mediaserver would fork the product again, so its return is a red build.
        assertTrue(files.none { (p, _) -> p.contains("/features/mediaserver/") }, "features/mediaserver is back")
        assertTrue(!forkRef.containsMatchIn("com.nuvio.app.core.contracts.OwnSourcePolicy"), "neutral ports stay reachable")
    }

    @Test
    fun `non-fork code never references a fork feature or fork-only core subsystem (R2b + R2d)`() {
        val violations = files
            .filter { (p, _) -> !isForkFile(p) && !isWiringFile(p) }
            .filter { (_, text) ->
                val code = stripComments(text)
                forkRef.containsMatchIn(code) || forkCoreRef.containsMatchIn(code)
            }
            .map { (p, _) -> rel(p) }
            .filterNot { it in ArchBaseline.crossings }
            .sorted()
        assertTrue(
            violations.isEmpty(),
            "NEW firewall crossing(s) — cross via an extension point (design §7), not a direct reference:\n" +
                violations.joinToString("\n"),
        )
    }

    @Test
    fun `features are reached only through their api package (R2a)`() {
        val internalRef = Regex("""\bcom\.nuvio\.app\.features\.([a-z]+)\.internal\.""")
        val violations = files
            .filter { (p, text) ->
                internalRef.findAll(stripComments(text)).any { m ->
                    m.groupValues[1] != "common" && "/features/${m.groupValues[1]}/" !in p
                }
            }
            .map { (p, _) -> rel(p) }
            .filterNot { it in ArchBaseline.crossings }
            .sorted()
        assertTrue(
            violations.isEmpty(),
            "cross-feature internal access — go through the feature's api package:\n" +
                violations.joinToString("\n"),
        )
    }

    /**
     * R7 — every IPTV / Live TV loading state has a deadline and a terminal outcome (repo-root CLAUDE.md).
     * "Live TV spins forever" was fixed path by path three times and came back each time, because any code
     * could switch a loading flag on with nothing guaranteeing it ever switched off. So a loading state is
     * entered only through BoundedLoad (deadline + Loaded/Empty/Failed, failure never "empty"): this forbids
     * a raw Boolean loading flag set to true (or declared defaulting to true), a `loading by remember { mutableStateOf(true) }`, and building
     * a LoadStatus.Loading anywhere but BoundedLoad.kt. Main sources only; tests may build any state.
     * No baseline — there were no violations left when the rule landed, so there is nothing to grandfather.
     */
    @Test
    fun `IPTV and Live TV loading states are entered only through BoundedLoad (R7)`() {
        val rawFlagOn = Regex("""\b\w*[lL]oading\w*\s*=\s*true\b""")
        val rememberedOn = Regex("""\b\w*[lL]oading\w*\s+by\s+remember[^\n]*mutableStateOf\(\s*true\s*\)""")
        val builtLoading = Regex("""\bLoadStatus\.Loading\s*\(""")
        // A loading Boolean that STARTS true (`val loading: Boolean = true`) is the same switch, set at birth.
        val declaredOn = Regex("""\b\w*[lL]oading\w*\s*:\s*Boolean\s*=\s*true\b""")
        val mainSourceSet = Regex("""/composeApp/src/[A-Za-z]*Main/""")
        val violations = files
            // The Calendar adopted BoundedLoad (its refresh is LoadSurface.CALENDAR), so R7 covers it too.
            .filter { (p, _) -> ("/features/iptv/" in p || "/features/livetv/" in p || "/features/calendar/" in p) && mainSourceSet.containsMatchIn(p) }
            .filterNot { (p, _) -> p.endsWith("/features/iptv/BoundedLoad.kt") }
            .flatMap { (p, text) ->
                stripComments(text).lines().withIndex()
                    .filter { (_, line) -> rawFlagOn.containsMatchIn(line) || rememberedOn.containsMatchIn(line) || builtLoading.containsMatchIn(line) || declaredOn.containsMatchIn(line) }
                    .map { (i, line) -> "${rel(p)}:${i + 1}: ${line.trim()}" }
            }
        assertTrue(
            violations.isEmpty(),
            "IPTV/Live TV loading state entered outside BoundedLoad — use BoundedLoad.begin/run so it always ends:\n" +
                violations.joinToString("\n"),
        )
    }

    /**
     * B302 — SQLite stores serialise through DbGate, never a bare Mutex. A Mutex guarding a SQLiteConnection only
     * suspends the waiters: once it is held, the SQL (lazy open, schema migrations with DROP TABLE, big write
     * transactions) runs on the CALLER's thread, which is very often Main, and iOS kills the app when Main is blocked
     * for seconds (0x8badf00d). DbGate hops to a per-store IO lane FIRST and takes the lock second. Main sources of
     * features/iptv and features/epg only; no baseline — the four stores were converted in the same change.
     */
    @Test
    fun `the gate rule catches a Mutex in a SQLite store (self-check)`() {
        assertTrue(sqliteMutexRef.containsMatchIn("import kotlinx.coroutines.sync.Mutex"))
        assertTrue(!sqliteMutexRef.containsMatchIn("import com.nuvio.app.core.db.DbGate"))
    }

    private val sqliteMutexRef = Regex("""(?m)^\s*import\s+kotlinx\.coroutines\.sync\.Mutex\s*$""")

    @Test
    fun `SQLite stores in iptv and epg guard their connection with DbGate not a Mutex (B302)`() {
        val mainSourceSet = Regex("""/composeApp/src/[A-Za-z]*Main/""")
        val violations = files
            .filter { (p, _) -> ("/features/iptv/" in p || "/features/epg/" in p) && mainSourceSet.containsMatchIn(p) }
            .filter { (_, text) -> text.contains("SQLiteConnection") }
            .filter { (_, text) -> sqliteMutexRef.containsMatchIn(stripComments(text)) }
            .map { (p, _) -> rel(p) }
            .sorted()
        assertTrue(
            violations.isEmpty(),
            "a SQLite store imports kotlinx.coroutines.sync.Mutex — use core.db.DbGate so the SQL runs off the caller's thread:\n" +
                violations.joinToString("\n"),
        )
    }

    /**
     * Telemetry v2 — one door to the analytics SDKs. Feature code reports through `TelemetryPort` (send policy,
     * consent, support code and flight recorder live behind it); only `core/telemetry/internal` may import a PostHog
     * SDK, name the iOS SDK, or call `AnalyticsSink.capture`. A second path is how success-path chatter and
     * unscrubbed properties crept back before. Main source sets only; tests may drive the sink directly.
     * No baseline: the call sites were migrated in the same change.
     */
    @Test
    fun `the architecture rule catches a fully-qualified SDK call (self-check)`() {
        val sdkRef = Regex("""\bcom\.posthog\.|\bPostHogSDK\b|\bAnalyticsSink\s*\.\s*capture(At)?\b|\bAnalyticsSink\s*::\s*capture""")
        assertTrue(sdkRef.containsMatchIn("com.posthog.PostHog.capture(\"x\")"))
        assertTrue(sdkRef.containsMatchIn("AnalyticsSink.capture(a, b)"))
        assertTrue(sdkRef.containsMatchIn("val c = AnalyticsSink::capture"))
        assertTrue(!sdkRef.containsMatchIn("TelemetryAccess.current().emit(a, b)"))
    }

    @Test
    fun `only core-telemetry-internal calls the PostHog SDK or AnalyticsSink capture (Telemetry v2)`() {
        // Any mention of the SDK package (import OR fully-qualified call), the iOS SDK type, or the sink's capture.
        val sdkRef = Regex("""\bcom\.posthog\.|\bPostHogSDK\b|\bAnalyticsSink\s*\.\s*capture(At)?\b|\bAnalyticsSink\s*::\s*capture""")
        val mainSourceSet = Regex("""/(composeApp|tvosCore)/src/[A-Za-z]*Main/""")
        // tvosCore compiles composeApp's commonMain for Apple TV and adds its own tvosMain: both are in scope.
        val tvosFiles = Konsist.scopeFromDirectory("tvosCore/src").files.map { it.path to it.text }
        val violations = (files + tvosFiles)
            .filter { (p, _) -> mainSourceSet.containsMatchIn(p) }
            .filterNot { (p, _) -> "/core/telemetry/internal/" in p || p.endsWith("/core/analytics/AnalyticsSink.kt") }
            .flatMap { (p, text) ->
                stripComments(text).lines().withIndex()
                    .filter { (_, line) -> sdkRef.containsMatchIn(line) }
                    .map { (i, line) -> "${p.substringAfter("/wt/telemetry-v2-mobile/").substringAfter("NuvioMobile/")}:${i + 1}: ${line.trim()}" }
            }
        assertTrue(
            violations.isEmpty(),
            "analytics SDK / AnalyticsSink.capture used outside core/telemetry/internal — go through TelemetryAccess.current().emit/reportError:\n" +
                violations.joinToString("\n"),
        )
    }

    /**
     * One door for OS notifications. Every notification Tuvora schedules is planned by `NotificationGatePolicy.plan`
     * (quiet hours, one a day, nothing on a day the app was opened, the viewer's cap, "Pause everything"), so only
     * `features/notifications` may call `EpisodeReleaseNotificationPlatform.schedule*`. A second caller would be a
     * notification the budget cannot see. User-started ongoing work (recording, download, now playing) uses its own
     * channels and is exempt by not going through this platform object. Main source sets only; tests may drive it.
     * No baseline: nothing outside the feature calls it.
     */
    @Test
    fun `the architecture rule catches a scheduling call (self-check)`() {
        val schedules = Regex("""\bEpisodeReleaseNotificationPlatform\s*\.\s*schedule\w*|\bEpisodeReleaseNotificationPlatform\s*::\s*schedule\w*""")
        assertTrue(schedules.containsMatchIn("EpisodeReleaseNotificationPlatform.scheduleEpisodeReleaseNotifications(requests)"))
        assertTrue(schedules.containsMatchIn("EpisodeReleaseNotificationPlatform\n  .scheduleEpisodeReleaseNotifications(x)"))
        assertTrue(schedules.containsMatchIn("val f = EpisodeReleaseNotificationPlatform::scheduleEpisodeReleaseNotifications"))
        assertTrue(!schedules.containsMatchIn("EpisodeReleaseNotificationPlatform.notificationsAuthorized()"))
    }

    @Test
    fun `only features-notifications calls EpisodeReleaseNotificationPlatform schedule (alert gate)`() {
        val schedules = Regex("""\bEpisodeReleaseNotificationPlatform\s*\.\s*schedule\w*|\bEpisodeReleaseNotificationPlatform\s*::\s*schedule\w*""")
        val mainSourceSet = Regex("""/(composeApp|tvosCore)/src/[A-Za-z]*Main/""")
        val tvosFiles = Konsist.scopeFromDirectory("tvosCore/src").files.map { it.path to it.text }
        val violations = (files + tvosFiles)
            .filter { (p, _) -> mainSourceSet.containsMatchIn(p) }
            .filterNot { (p, _) -> "/features/notifications/" in p }
            .flatMap { (p, text) ->
                // Whole text, not line by line: a call may break after the dot.
                schedules.findAll(stripComments(text)).map { "${p.substringAfter("/composeApp/src/").substringAfter("/tvosCore/src/")}: ${it.value.trim()}" }.toList()
            }
        assertTrue(
            violations.isEmpty(),
            "OS notifications are scheduled only from features/notifications, through NotificationGatePolicy.plan:\n" +
                violations.joinToString("\n"),
        )
    }
}

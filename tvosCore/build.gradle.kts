import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

// Apple TV shared core. Compiles composeApp's OWN source folders in place for tvOS, excluding every
// file that imports Compose UI (which has no tvOS build). No shared file moves, so upstream merges
// are unaffected; see the design doc "Tuvora for Apple TV — Design", section "Where the code lives".
//
// Compose resources has no tvOS build either, so this module also generates the `Res.string.*`
// accessors the shared logic calls (keys + English defaults) and the per-language string tables the
// Apple TV app bundles; `getString` resolves through those tables at runtime (tvosMain).

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinxSerialization)
    // Swift-friendly API for the Apple TV app: StateFlow as an observable, suspend as async.
    alias(libs.plugins.skie)
}

val composeAppSrc = rootProject.file("composeApp/src")
val composeResourcesDir = composeAppSrc.resolve("commonMain/composeResources")

// A file belongs to the shared logic layer unless it imports Compose UI or another UI-only library.
// `androidx.compose.ui.graphics.Color` alone is allowed: data models carry colours, and tvosCore
// provides that one type (src/commonMain/.../ComposeColor.kt).
val uiImport = Regex(
    "^import (androidx\\.compose\\.(ui|foundation|material|material3|animation)|org\\.jetbrains\\.compose\\.(ui|foundation|material)" +
        "|coil3|dev\\.chrisbanes|sh\\.calvin|com\\.kmpalette|androidx\\.navigation3|platform\\.(PhotosUI|MediaPlayer|UserNotifications)|com\\.dokar)[^\\n]*",
    RegexOption.MULTILINE,
)
// Library types logic uses that tvosCore supplies itself (src/commonMain/androidx/...).
val allowedUiImport = Regex("^import androidx\\.compose\\.ui\\.(graphics\\.(Color|lerp|luminance|toArgb)|text\\.intl\\.Locale)$")

// Files with no Compose-UI import that are still UI glue or iPhone-only, reviewed one by one. Anything
// here has no Apple TV role, or Apple TV supplies its own version (named in the comment).
val tvosExcludedCommon = listOf(
    // Composition root and navigation: Apple TV has TvAppGraph and SwiftUI navigation.
    "com/nuvio/app/FeatureWiring.kt", "com/nuvio/app/AppGateOverlay.kt", "com/nuvio/app/DownloadsDestinations.kt",
    "com/nuvio/app/RecordingsDestinations.kt", "com/nuvio/app/features/recordings/api/RecordingsContentImpl.kt",
    "com/nuvio/app/features/recordings/internal/ui/RecordingsController.kt",
    "com/nuvio/app/navigation/PlayerChromePolicy.kt", "com/nuvio/app/navigation/RouteAnalyticsName.kt",
    // Compose UI slots and effects (use collectAsStateWithLifecycle / LazyList / composable hosts).
    "com/nuvio/app/features/announcements/api/Announcements.kt", "com/nuvio/app/features/radar/RadarHomeSportsSection.kt",
    "com/nuvio/app/core/rec/RecShelfTracking.kt", "com/nuvio/app/features/auth/AccountSessionPrompts.kt",
    "com/nuvio/app/features/library/TrackingMembershipRemovalConfirmation.kt",
    // Sync 21 (12-17): upstream's Compose glue for the Simkl rewatch / tracker-membership flows (toasts, the rewatch
    // prompt dialog, the detail-screen rating helpers, the Home completed-series candidate). Apple TV has no rewatch
    // or membership-removal UI yet; the pure rules (SimklRewatchRuns, RewatchRunPosition, LibraryStatusRules) compile.
    "com/nuvio/app/features/library/TrackingMembershipFeedback.kt",
    "com/nuvio/app/features/tracking/RewatchPromptHost.kt",
    "com/nuvio/app/features/details/EpisodeRewatchActions.kt",
    "com/nuvio/app/features/home/ContinueWatchingRewatchMarks.kt",
    "com/nuvio/app/features/livetv/LiveTvOrientation.kt",
    // Live pause: the Compose composition binding (remember/DisposableEffect around PlayerEngineController).
    // Apple TV drives LivePauseController from its own SwiftUI player; the controller and ports compile here.
    "com/nuvio/app/features/livetv/pause/LivePauseBinding.kt",
    // Calendar: the Compose slots and their string helpers; Apple TV draws the Calendar in SwiftUI (TvCalendar facade).
    "com/nuvio/app/features/calendar/api/CalendarUiSlots.kt", "com/nuvio/app/features/calendar/internal/CalendarUiText.kt",
    // Upstream's episode-calendar page: its @Composable date-label helper (the page's other files import Compose UI and
    // drop out through uiFiles). Apple TV would draw these views in SwiftUI over CalendarRepository.uiState.
    "com/nuvio/app/features/calendar/CalendarDateText.kt",
    // Signed-in devices: the api factory names the Compose settings section (dropped by uiFiles). Apple TV draws the
    // list in SwiftUI over TvSignedInDevices, which uses the shared controller and policy directly.
    "com/nuvio/app/features/devices/api/SignedInDevicesFeature.kt",
    // Tracker sign-in sync: the Compose settings row and its factory (runtime-only imports, so uiFiles keeps them).
    // Apple TV keeps sign-ins through the shared coordinator and has its own SwiftUI phone sign-in.
    "com/nuvio/app/features/trackersync/api/TrackerSignInSettingsUi.kt",
    "com/nuvio/app/features/trackersync/internal/TrackerSignInSettingsRow.kt",
    // Game screen: the Compose locals (Apple TV draws its own game screen in SwiftUI over the shared core).
    "com/nuvio/app/features/sportsdetail/api/SportsDetailLocals.kt",
    // Ask on phone and tablet: the factory names the Compose sheet host. Apple TV draws Ask in SwiftUI; the shared
    // signer, card and copy policies under features/assistant/internal/phone compile here.
    "com/nuvio/app/features/assistant/api/PhoneAskFeature.kt",
    // Phone/desktop long-press channel menu (sheet + toast); Apple TV has its own SwiftUI context menu.
    "com/nuvio/app/features/iptv/IptvLiveChannelMenu.kt",
    // Phone/desktop shell hook for setup links and the empty-screen button; it opens the Add Playlist page
    // (a Compose page object). Apple TV has its own setup-code screen and no deep links.
    "com/nuvio/app/features/iptv/SetupCodeEntryImpl.kt",
    // iOS-only SwiftUI tab bridge, and the announcements feature (not in Apple TV v1).
    "com/nuvio/app/features/announcements/internal/AnnouncementsRepository.kt", "com/nuvio/app/features/home/HomeEpisodeShuffle.kt",
    // In-app APK updater: App Store builds update through the store.
    "com/nuvio/app/features/updater/**",
    // Telemetry v2 report UI (toast + category labels over Compose runtime state); Apple TV draws "Send report" in SwiftUI
    // and calls TelemetryPort.sendUserReport itself.
    "com/nuvio/app/core/telemetry/ui/**",
    // Platform key: Apple TV supplies its own ("tvos") in tvosCore/src/commonMain/.../SyncPlatform.tvos.kt.
    "com/nuvio/app/core/sync/SyncPlatform.kt",
    // Trailer surface: Compose player host.
    "com/nuvio/app/features/trailer/TrailerPlaybackState.kt",
    // The Compose player runtime. Phase 1 extracts its decisions into PlayerSessionController, which tvOS uses.
    "com/nuvio/app/features/player/PlayerNextEpisodeAutoPlay.kt",
    "com/nuvio/app/features/player/PlayerScreenModalHosts.kt", "com/nuvio/app/features/player/ResumeLoadingUi.kt",
    "com/nuvio/app/features/player/PlayerScreenRuntime*.kt",
    // 16th sync: upstream fall-back-to-next-source; its runtime half is PlayerScreenRuntime*, so the run helper goes with it.
    "com/nuvio/app/features/player/PlayerSourceFallbackRun.kt",
    // 18th sync (12-04): upstream "Are you still watching?" runtime (PlayerScreenRuntime extensions; the pure policy is
    // PlayerStillWatchingPolicy.kt, compiled here). Apple TV
    // has no auto-play-next (TvPlayerSession only shows the next-episode card), so there is nothing to prompt.
    "com/nuvio/app/features/player/PlayerStillWatching.kt",
    // Wraps the engine controller (PlayerEngine.kt is Compose-side); Apple TV has no loopback-relayed subtitles.
    "com/nuvio/app/features/player/RelayedSubtitleController.kt",
    // Compose player toast text (uses PlayerLayout's time formatter); Apple TV shows its own skip feedback.
    "com/nuvio/app/features/player/PlayerAutoSkipNotification.kt",
    // Compose settings page whose UI moved behind shared Chip/Settings* helpers; Apple TV settings are SwiftUI.
    "com/nuvio/app/features/settings/RatingsSettings.kt",
    // Compose-only page grouping; native TV owns its Settings navigation.
    "com/nuvio/app/features/settings/PlaybackSettingsModel.kt",
    // Upstream subtitle AutoSync (16th sync, 2026-10-16): engine glue on the Compose player runtime
    // (PlayerScreenRuntime / PlayerEngineController) and its Compose settings rows. Apple TV has its own
    // player session and SwiftUI settings; AutoSync is a named gap there (needs the sidecar API, as on TV).
    "com/nuvio/app/features/player/PlayerAutoSyncAdapter.kt",
    "com/nuvio/app/features/player/PlayerRuntimeAutoSync.kt",
    "com/nuvio/app/features/settings/AutoSyncPlaybackSettings.kt",
    // 15th sync (2026-11-12): upstream moved the AutoSync engine to commonMain and added an mpv coordinator
    // that wraps the Compose PlayerEngineController (iPhone libmpv). Same Apple TV gap as above.
    "com/nuvio/app/features/autosync/AutoSyncMpvCoordinator.kt",
    // 2026-12-01 sync: upstream's audio subtitle sync mpv fallback implements AutoSyncMpvAudioFallback (declared
    // in AutoSyncMpvCoordinator.kt, excluded above) and marks AutoSyncSyncedSubtitle (Compose-side). Same Apple TV
    // gap as AutoSync; the pure audio-sync core (features/audiosync/**) still compiles here.
    // Checked 2026-12-01 (feat/tvos-subtitle-parity), not just inherited: besides AutoSync, the native half
    // cannot link on tvOS today. sherpa-onnx's Package.swift (v1.13.8, pinned by iosApp) declares only
    // .iOS/.macOS, and its onnxruntime.xcframework ships no tvOS slice (Swift Package Index tvOS builds fail
    // with "no library for this platform"). The 73 MB speech model could only live in purgeable Caches or
    // On-Demand Resources (tvOS: 500 KB persistent local storage, all else purgeable — Apple TV programming
    // guide, "Local Storage for Your App Is Limited"). Unblock: a tvOS build of onnxruntime + sherpa-onnx,
    // the AutoSync runtime ported to TvPlayerSession, and the model in Caches with re-download. No Apple TV
    // UI offers audio sync until then.
    "com/nuvio/app/features/audiosync/MpvSpotAudioSyncFallback.kt",
    // Back for an in-screen mode (the phone hub search): Android Back / iPhone swipe. Apple TV closes its
    // search sheet with the Menu button in SwiftUI (IptvHubScreen onExitCommand / .sheet).
    "com/nuvio/app/core/ui/ModeBackHandler.kt",
    // 2026-12-01 sync: the audio-sync spot engine loads its Silero VAD weights through Compose resources
    // (Res.readBytes), which have no tvOS build (tvosCore generates only string/drawable accessors). Its only
    // caller is MpvSpotAudioSyncFallback (excluded above), so the engine and its weight loader go with it.
    "com/nuvio/app/features/audiosync/SpotAudioSyncEngine.kt",
    "com/nuvio/app/features/audiosync/SileroVadBundle.kt",
)
val tvosExcludedIos = listOf(
    // iPhone-only APIs; Apple TV supplies its own actual in tvosCore/src/tvosMain (named gaps).
    "com/nuvio/app/features/iptv/M3UFilePicker.ios.kt",              // UIDocumentPicker
    "com/nuvio/app/features/settings/AppIconPlatform.ios.kt",        // alternate app icons
    "com/nuvio/app/features/profiles/ProfileHoverHapticFeedback.ios.kt", // haptics
    "com/nuvio/app/features/livetv/LiveTvOrientation.ios.kt",        // device orientation
    "com/nuvio/app/features/updater/**",                              // in-app APK updater
    "com/nuvio/app/core/storage/AppleDataDirectory.ios.kt",          // tvOS writes only to Caches
    "com/nuvio/app/features/assistant/api/IosPhoneAskPlatform.kt",   // the phone Ask surface (Apple TV has its own)
    "com/nuvio/app/IosFeatureWiring.kt",                              // names the phone Ask platform (excluded above)
    "com/nuvio/app/features/autosync/AutoSyncMpvPlatform.ios.kt",    // iPhone libmpv AutoSync glue (Apple TV: AutoSync gap)
    "com/nuvio/app/features/audiosync/IosAudioSyncFallback.kt",      // iPhone libmpv audio-sync glue (AutoSync platform + bridge)
    "com/nuvio/app/features/audiosync/IosAudioSyncAdapters.kt",      // its spot reader/recognizers implement SpotAudioSyncEngine types (excluded); only the fallback uses them
    "com/nuvio/app/core/ui/ModeBackHandler.ios.kt",                   // iPhone swipe-back; Apple TV uses the Menu button in SwiftUI
)

fun uiFiles(sourceSet: String): List<String> {
    val root = composeAppSrc.resolve("$sourceSet/kotlin")
    if (!root.isDirectory) return emptyList()
    return root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .filter { file -> uiImport.findAll(file.readText()).any { !allowedUiImport.matches(it.value) } }
        .map { it.relativeTo(root).invariantSeparatorsPath }
        .toList()
}

abstract class GenerateTvosResources : DefaultTask() {
    @get:InputDirectory
    abstract val resourcesDir: DirectoryProperty

    @get:OutputDirectory
    abstract val kotlinOut: DirectoryProperty

    @get:OutputDirectory
    abstract val tablesOut: DirectoryProperty

    private fun unescape(raw: String): String = raw.trim()
        .replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\t", "\t").replace("\\@", "@")
        .replace("\\?", "?").replace("\\\\", "\\")

    private fun kotlinLiteral(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t").replace("\$", "\\\$") + "\""

    private fun appleLiteral(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t") + "\""

    /** values -> Base, values-pt-rBR -> pt-BR, values-b+zh+Hant -> zh-Hant, values-in -> id (Apple's code for Indonesian). */
    private fun lproj(dir: String): String? {
        if (dir == "values") return "Base"
        val q = dir.removePrefix("values-")
        if (q == "in") return null // duplicate of values-id under the legacy Android code
        val lang = if (q.startsWith("b+")) q.removePrefix("b+").replace('+', '-') else q.replace("-r", "-")
        // Apple ignores a folder it cannot read as a language, so that language silently falls back to English.
        require(Regex("[a-z]{2,3}(-[A-Z][a-z]{3})?(-([A-Z]{2}|[0-9]{3}))?").matches(lang)) { "$dir would become $lang.lproj, which Apple cannot read" }
        return lang
    }

    private fun parse(dir: java.io.File): Pair<Map<String, String>, Map<String, Map<String, String>>> {
        val strings = linkedMapOf<String, String>()
        val plurals = linkedMapOf<String, Map<String, String>>()
        dir.listFiles { f -> f.name.endsWith(".xml") }!!.sortedBy { it.name }.forEach { file ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val strs = doc.getElementsByTagName("string")
            for (i in 0 until strs.length) {
                val e = strs.item(i) as Element
                strings[e.getAttribute("name")] = unescape(e.textContent)
            }
            val pls = doc.getElementsByTagName("plurals")
            for (i in 0 until pls.length) {
                val e = pls.item(i) as Element
                val items = e.getElementsByTagName("item")
                plurals[e.getAttribute("name")] = (0 until items.length).associate {
                    val item = items.item(it) as Element
                    item.getAttribute("quantity") to unescape(item.textContent)
                }
            }
        }
        return strings to plurals
    }

    @TaskAction
    fun generate() {
        val root = resourcesDir.get().asFile
        val (strings, plurals) = parse(root.resolve("values"))
        val drawables = root.resolve("drawable").listFiles()?.map { it.nameWithoutExtension }?.sorted().orEmpty()
        val fonts = root.resolve("font").listFiles()?.map { it.nameWithoutExtension }?.sorted().orEmpty()

        val kt = StringBuilder()
        kt.appendLine("// GENERATED by :tvosCore:generateTvosResources from composeApp/src/commonMain/composeResources. Do not edit.")
        kt.appendLine("@file:Suppress(\"unused\", \"ObjectPropertyName\")")
        kt.appendLine("package nuvio.composeapp.generated.resources")
        kt.appendLine("import org.jetbrains.compose.resources.*")
        kt.appendLine("object Res { object string; object plurals; object drawable; object font }")
        strings.forEach { (k, v) -> kt.appendLine("val Res.string.`$k`: StringResource get() = StringResource(${kotlinLiteral(k)}, ${kotlinLiteral(v)})") }
        plurals.forEach { (k, q) ->
            kt.appendLine("val Res.plurals.`$k`: PluralStringResource get() = PluralStringResource(${kotlinLiteral(k)}, ${kotlinLiteral(q["one"] ?: q["other"].orEmpty())}, ${kotlinLiteral(q["other"].orEmpty())})")
        }
        // Compose's own generator turns '-' into '_' in accessor names (a file "a-b.xml" -> Res.drawable.a_b);
        // a hyphen would also be an invalid Objective-C name in the framework header.
        fun accessor(name: String) = name.replace('-', '_').replace('.', '_')
        drawables.forEach { kt.appendLine("val Res.drawable.`${accessor(it)}`: DrawableResource get() = DrawableResource(${kotlinLiteral(it)})") }
        fonts.forEach { kt.appendLine("val Res.font.`${accessor(it)}`: FontResource get() = FontResource(${kotlinLiteral(it)})") }
        val ktFile = kotlinOut.get().asFile.resolve("nuvio/composeapp/generated/resources/Res.tvos.kt")
        ktFile.parentFile.mkdirs()
        ktFile.writeText(kt.toString())

        val tables = tablesOut.get().asFile
        tables.deleteRecursively()
        root.listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!.sortedBy { it.name }.forEach { dir ->
            val lang = lproj(dir.name) ?: return@forEach
            val (localized, _) = parse(dir)
            val out = tables.resolve("$lang.lproj/Tuvora.strings")
            out.parentFile.mkdirs()
            out.writeText(buildString {
                appendLine("/* GENERATED from composeResources/${dir.name}. Do not edit. */")
                localized.forEach { (k, v) -> appendLine("${appleLiteral(k)} = ${appleLiteral(v)};") }
            })
        }
    }
}

val generatedKotlin = layout.buildDirectory.dir("generated/tvosResources/kotlin")
val generateTvosResources = tasks.register<GenerateTvosResources>("generateTvosResources") {
    resourcesDir.set(composeResourcesDir)
    kotlinOut.set(generatedKotlin)
    tablesOut.set(layout.buildDirectory.dir("generated/tvosResources/lproj"))
}

kotlin {
    listOf(tvosArm64(), tvosSimulatorArm64()).forEach { target ->
        // The framework the Apple TV Xcode project links (tvosApp/). Static, like the iOS app's.
        target.binaries.framework {
            baseName = "TuvoraCore"
            isStatic = true
        }
        // Same CommonCrypto binding the iOS build uses (Stalker MAC signing, PIN hashing, Simkl PKCE).
        target.compilations.getByName("main").cinterops.create("commoncrypto") {
            defFile(rootProject.file("composeApp/src/nativeInterop/cinterop/commoncrypto.def"))
            compilerOpts("-I${rootProject.file("composeApp/src/nativeInterop/cinterop")}")
        }
    }
    applyDefaultHierarchyTemplate()

    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xexpect-actual-classes",
            "-opt-in=kotlin.time.ExperimentalTime",
            "-opt-in=kotlin.uuid.ExperimentalUuidApi",
            "-opt-in=kotlinx.cinterop.ExperimentalForeignApi",
            "-opt-in=kotlinx.cinterop.BetaInteropApi",
        )
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(composeAppSrc.resolve("commonMain/kotlin"))
            kotlin.exclude(uiFiles("commonMain") + tvosExcludedCommon)
            kotlin.srcDir(generateTvosResources.flatMap { it.kotlinOut })
            kotlin.srcDir(rootProject.file("composeApp/build/generated/runtime-config/kotlin"))
            dependencies {
                implementation(libs.compose.runtime)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.kotlinx.atomicfu)
                implementation(libs.kermit)
                implementation(libs.supabase.postgrest)
                implementation(libs.supabase.realtime)
                implementation(libs.supabase.auth)
                implementation(libs.supabase.functions)
                implementation(libs.supabase.storage)
                implementation(libs.androidx.sqlite)
                implementation(libs.androidx.sqlite.framework)
                implementation(libs.androidx.savedstate)
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime:${libs.versions.androidx.lifecycle.get()}")
                implementation(libs.androidx.lifecycle.runtimeCompose)
                implementation(libs.ksoup)
            }
        }
        commonTest {
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/sources"))
            // Account sync cadence (WP4): the activity/full policy and the periodic loop TvAppLifecycle drives.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/sync/cadence"))
            // DbGate (B302): the lane that keeps every SQLite store's SQL off Main; tvOS runs the same stores, so the same tests.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/db"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/iptv/refresh"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/iptv/match/progress"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/epg"))
            // The epg telemetry tests record through RecordingTelemetryPort; the rest of this folder tests shared telemetry too.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/telemetry"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/iptv/epg"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/iptv/overlay/customgroup"))
            // Pin suggestions: the shared rules and play-count store Apple TV's Suggested group runs on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/iptv/pins"))
            // Watch party: the shared rules Apple TV's party screen and player sync run on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/party"))
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/calendar"))
            // Screen keep-awake by watch intent (B279): the pure policy Apple TV's player host applies to the idle timer.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/player/keepawake"))
            // Tuvora Connect (B246): the empty-state, play-gate and skip-notice rules Apple TV's sources screen runs on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/servers/managed"))
            // Decode-health telemetry: the pure policy Apple TV's player feeds (kept in its own folder so the rest of core/analytics tests stay out).
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/analytics/decodehealth"))
            // Game screen core (sections, moments, refresh, assembler, strips): the shared rules Apple TV's game screen runs on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/sportsdetail"))
            // In-app sports alerts: the show / hold / drop policy, topics and settings Apple TV's banner runs on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/radar/alerts"))
            // Live player's Game control (S1b): which Sports game a live channel is showing; Apple TV's player runs the same policy.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/radar/nowshowing"))
            // MCP collection builder v1: the golden collection the MCP writes decodes and builds the same TMDB queries on Apple TV.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/collection/mcp"))
            // Copy Settings: the shared policy + controller tests run on tvOS too.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/profilecopy"))
            // Kids marker + profile-management PIN gate (KidsProfilePolicy, ProfileSavePayloads, ProfileEditGate):
            // shared pure code Apple TV's editor and picker run on. Own folder so the other profiles tests stay out.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/profiles/kids"))
            // DR-55: the phone/tablet nav layout and the one-presenter rule are shared commonMain logic; their tests run
            // here too so a tvOS-breaking change to them shows up (Apple TV draws its own sidebar and uses neither).
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/core/ui/nav"))
            // DR-56: the Search Ask row's pure policy (SearchAskPolicy) is commonMain code tvOS compiles; its test runs here too.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/search/ask"))
            // Ask (assistant): the shared connection, chat controller, wire, parser and TV-pairing logic Apple TV
            // runs on, incl. the pairing golden-vector fixture (PairingCryptoConformance, called by a platform test).
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/assistant"))
            // Signed-in devices: the policy and controller behind Apple TV's Settings › Account › Signed-in devices.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/devices"))
            // Tracker sign-ins kept in the account + "Sign in from your phone": the policy, wire, coordinator and phone
            // login Apple TV runs on.
            kotlin.srcDir(composeAppSrc.resolve("commonTest/kotlin/com/nuvio/app/features/trackersync"))
            // Tests SportsDetailLocals (Compose CompositionLocal wiring), which tvosCore excludes.
            kotlin.exclude("**/SportsDetailAccessTest.kt")
            // Tests a Compose-side helper (CalendarHomeSection.kt) that tvosCore excludes: Apple TV draws the Calendar in SwiftUI.
            kotlin.exclude("**/CalendarTitleTypeForTest.kt") // relative to the calendar srcDir above
        }
        commonTest.dependencies {
            implementation("io.ktor:ktor-client-mock:${libs.versions.ktor.get()}")
            implementation(libs.kotlin.test)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:${libs.versions.kotlinx.coroutines.get()}")
        }
        tvosMain {
            // iOS actuals compile for tvOS where they touch no iPhone-only UI (same import filter).
            kotlin.srcDir(composeAppSrc.resolve("iosMain/kotlin"))
            kotlin.srcDir(composeAppSrc.resolve("iosAppStore/kotlin"))
            kotlin.exclude(uiFiles("iosMain") + uiFiles("iosAppStore") + tvosExcludedIos)
            dependencies {
                implementation(libs.ktor.client.darwin)
                implementation(libs.androidx.sqlite.bundled)
            }
        }
    }
}

tasks.matching { it.name.startsWith("compile") && it.name.contains("Kotlin") }.configureEach {
    dependsOn(generateTvosResources, ":composeApp:generateRuntimeConfigs")
}


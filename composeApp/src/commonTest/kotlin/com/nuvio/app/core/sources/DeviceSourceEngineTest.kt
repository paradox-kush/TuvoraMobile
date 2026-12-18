package com.nuvio.app.core.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DeviceSourceEngineTest {
    private val source = DeviceSourceDescriptor("source", "iptv", "frozen-playlist-key", "My IPTV", true, 1)
    private val json = Json { encodeDefaults = true }
    private class Memory(var value: String? = null) : DevicePreferenceStorage {
        var fail = false
        override fun read() = value
        override fun write(value: String) { if (fail) error("disk full"); this.value = value }
    }
    private fun cached(values: List<DevicePreferenceValue> = emptyList()) = Memory(json.encodeToString(DevicePreferenceDisk(
        binding = SavedDeviceBinding("setup", "Phone", "secret"), cursor = 0,
        sources = mapOf(1 to listOf(source)), values = values)))
    private fun engine(memory: Memory, local: Boolean = false, rpc: suspend (String, JsonObject) -> JsonElement = { _, _ -> error("offline") }): DeviceSourceEngine {
        var ids = 0
        return DeviceSourceEngine(memory, rpc, { "id-${++ids}" }, { "new-secret" }, { 1_000L }, "android", local)
    }
    private fun page() = json.encodeToJsonElement(DevicePreferencePage(false,1,0,0,false,emptyList()))

    private suspend fun failureMessageFor(error: Exception, online: Boolean? = null): String? {
        val device = DeviceSourceEngine(Memory(), { _, _ -> throw error }, { "id" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "TV", isOnline = { online })
        device.refresh(1)
        return device.state.value.message
    }

    @Test fun b188ExpiredSessionAsksToSignInAgain() = runTest {
        assertEquals("Your session expired. Sign in again, then retry.", failureMessageFor(Exception("JWT expired 401")))
    }
    @Test fun b188OfflineAndServerUnreachableAreDifferentMessages() = runTest {
        class UnknownHostException(m: String) : Exception(m)
        assertTrue(failureMessageFor(UnknownHostException("Unable to resolve host"), online = false)!!.startsWith("No internet"))
        assertTrue(failureMessageFor(UnknownHostException("Unable to resolve host"), online = true)!!.startsWith("Could not reach Tuvora's servers"))
    }
    @Test fun b188ProfileNotFoundIsNamed() = runTest {
        assertTrue(failureMessageFor(Exception("profile_not_found"))!!.contains("profile is not on your account"))
    }
    @Test fun b188UnknownFailureKeepsGenericMessage() = runTest {
        assertEquals("Could not reach your account. Retry.", failureMessageFor(IllegalStateException("boom")))
    }

    @Test fun upgradeRegistersAutomaticallyEvenWhenOtherDevicesHaveSavedSettings() = runTest {
        val disk = Memory()
        var creates = 0
        val device = DeviceSourceEngine(disk, { name, _ -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> json.encodeToJsonElement(listOf(DeviceSetupSummary("other", "Other TV", "tv", 1, 0, "")))
            "device_setup_create" -> { creates++; json.encodeToJsonElement(DeviceSetupResult("created", 1)) }
            "device_preferences_read" -> page()
            else -> error(name)
        } }, { "automatic-id" }, { "automatic-secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name", existingInstallation = true)
        device.refresh(1)
        assertEquals("ready", device.state.value.mode)
        assertEquals("OS device name", device.state.value.disk.binding?.label)
        assertEquals(1, creates)
        device.refresh(1)
        assertEquals(1, creates)
        assertTrue(device.allows(1, "iptv", source.sourceRef))
    }

    // Owner decision 2026-11-02: a new device never asks. It uses the account's sources; restoring another
    // device's setup stays available under "Sources on this device".
    @Test fun freshInstallWithSavedSetupsStillSetsItselfUpWithoutAsking() = runTest {
        var creates = 0
        val device = DeviceSourceEngine(Memory(), { name, _ -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> json.encodeToJsonElement(listOf(DeviceSetupSummary("other", "Other TV", "tv", 1, 0, "")))
            "device_setup_create" -> { creates++; json.encodeToJsonElement(DeviceSetupResult("created", 1)) }
            "device_preferences_read" -> page()
            else -> error(name)
        } }, { "id" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name", existingInstallation = false)
        device.refresh(1)
        assertEquals("ready", device.state.value.mode)
        assertEquals(1, creates)
        assertEquals("OS device name", device.state.value.disk.binding?.label)
        assertTrue(device.allows(1, "iptv", source.sourceRef))
    }

    @Test fun freshAccountWithoutSavedSetupsRegistersWithoutASetupScreen() = runTest {
        val device = DeviceSourceEngine(Memory(), { name, _ -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> JsonArray(emptyList())
            "device_setup_create" -> json.encodeToJsonElement(DeviceSetupResult("created", 1))
            "device_preferences_read" -> page()
            else -> error(name)
        } }, { "id" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name")
        device.refresh(1)
        assertEquals("ready", device.state.value.mode)
    }

    @Test fun failedAutomaticRegistrationRetriesThePersistedIdentity() = runTest {
        val ids = mutableListOf<String>()
        var sequence = 0
        val device = DeviceSourceEngine(Memory(), { name, args -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> JsonArray(emptyList())
            "device_setup_create" -> {
                ids += args["p_setup"]!!.jsonPrimitive.content
                if (ids.size == 1) error("connection lost")
                json.encodeToJsonElement(DeviceSetupResult("created", 1))
            }
            "device_preferences_read" -> page()
            else -> error(name)
        } }, { "id-${++sequence}" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name")
        device.refresh(1)
        assertEquals("select", device.state.value.mode)
        device.refresh(1)
        assertEquals("ready", device.state.value.mode)
        assertEquals(listOf("id-1", "id-1"), ids)
    }

    @Test fun automaticBootstrapNeverResetsAnExistingOffChoice() = runTest {
        val disk = cached(listOf(DevicePreferenceValue(1, source.sourceId, false, 0)))
        val device = DeviceSourceEngine(disk, { name, _ -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> JsonArray(emptyList())
            "device_preferences_read" -> page()
            else -> error("Must not create another setup: $name")
        } }, { "new-id" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name", existingInstallation = true)
        device.refresh(1)
        assertEquals("setup", device.state.value.disk.binding?.id)
        assertFalse(device.allows(1, "iptv", source.sourceRef))
    }

    @Test fun unreadableStorageNeverAutomaticallyCreatesDefaultChoices() = runTest {
        val device = DeviceSourceEngine(Memory("not-json"), { name, _ -> when (name) {
            "device_sources_list" -> json.encodeToJsonElement(listOf(source))
            "device_setups_list" -> JsonArray(emptyList())
            else -> error("Must require recovery: $name")
        } }, { "id" }, { "secret" }, { 1000L }, "android",
            automaticSetupName = "OS device name", existingInstallation = true)
        device.refresh(1)
        assertEquals(null, device.state.value.disk.binding)
        assertFalse(device.allows(1, "iptv", source.sourceRef))
    }

    @Test fun firstSetupMakesExistingProfileSourcesAvailableWithoutAnotherProfileLoad() = runTest {
        val disk = Memory()
        val profilesRead = mutableListOf<Int>()
        val device = engine(disk) { name, args -> when (name) {
            "device_sources_list" -> {
                profilesRead += args["p_profile"]!!.jsonPrimitive.int
                json.encodeToJsonElement(listOf(source.copy(storageProfile = 2)))
            }
            "device_setups_list" -> JsonArray(emptyList())
            "device_setup_create" -> json.encodeToJsonElement(DeviceSetupResult("created", 1))
            "device_preferences_read" -> page()
            else -> error("Unexpected RPC: $name")
        } }
        device.refresh(2)
        assertEquals("select", device.state.value.mode)
        assertFalse(device.allows(2, "iptv", source.sourceRef))
        device.select("This phone", profile = 2)
        assertEquals("ready", device.state.value.mode)
        assertTrue(device.allows(2, "iptv", source.sourceRef))
        assertEquals(listOf(2, 2), profilesRead)
        assertTrue(engine(disk).allows(2, "iptv", source.sourceRef))
    }

    @Test fun iptvOffIsDurableAndIsolatedFromAnotherDeviceAndProfile() {
        val first = cached(); val phone = engine(first); val tv = engine(cached())
        phone.setChoice(1, source.sourceId, false)
        assertFalse(phone.allows(1,"iptv",source.sourceRef))
        assertTrue(tv.allows(1,"iptv",source.sourceRef))
        assertFalse(engine(first).allows(1,"iptv",source.sourceRef))
        assertFalse(phone.allows(2,"iptv",source.sourceRef), "Unloaded profile cannot start discovery")
        assertTrue(phone.state.value.disk.sources[1]!!.single().accountEnabled)
    }

    @Test fun failedDiskWriteCannotAcknowledgeASourceChoice() {
        val disk = cached(); val device = engine(disk); disk.fail = true
        assertFails { device.setChoice(1,source.sourceId,false) }
        assertTrue(device.allows(1,"iptv",source.sourceRef))
        assertTrue(device.state.value.disk.pending.isEmpty())
    }

    @Test fun lostAcknowledgementRetriesTheSameImmutableMutation() = runTest {
        val disk = cached(); val writes = mutableListOf<JsonObject>(); var failed = false
        val device = engine(disk) { name, args ->
            when(name) {
                "device_preferences_read" -> page()
                "device_preference_write" -> {
                    writes += args
                    if (!failed) { failed = true; error("connection closed after commit") }
                    json.encodeToJsonElement(DevicePreferenceWriteResult(true,false,1))
                }
                else -> error("unexpected RPC")
            }
        }
        device.setChoice(1,source.sourceId,false)
        device.refresh(1,false,false)
        assertEquals(1,device.state.value.disk.pending.size)
        device.refresh(1,false,false)
        assertEquals(2,writes.size)
        assertEquals(writes[0],writes[1])
        assertTrue(device.state.value.disk.pending.isEmpty())
        assertFalse(device.allows(1,"iptv",source.sourceRef))
    }

    @Test fun sourceDisabledDuringDiscoveryCancelsInFlightWork() = runTest {
        val device = engine(cached())
        val request = async { device.guarded(1,"iptv",source.sourceRef) { awaitCancellation() } }
        runCurrent()
        device.setChoice(1,source.sourceId,false)
        runCurrent()
        assertTrue(request.isCancelled)
        assertFailsWith<CancellationException> { request.await() }
    }

    @Test fun staleEnableConflictCannotUndoSavedOff() = runTest {
        val device = engine(cached()) { name, _ -> when(name) {
            "device_preferences_read" -> page()
            "device_preference_write" -> json.encodeToJsonElement(DevicePreferenceWriteResult(false,false,8,"revision_conflict"))
            else -> error("unexpected RPC")
        } }
        device.setChoice(1,source.sourceId,true)
        device.refresh(1,false,false)
        assertFalse(device.allows(1,"iptv",source.sourceRef))
        assertTrue(device.state.value.disk.pending.single().conflict)
    }

    @Test fun addonBaseUrlAndManifestShareTheSameDeviceChoice() {
        val disk = cached()
        disk.value = json.encodeToString(DevicePreferenceDisk(binding = SavedDeviceBinding("setup","TV","secret"), cursor = 0,
            sources = mapOf(1 to listOf(source.copy(kind = "addon", sourceRef = "https://addon.example/config/manifest.json")))))
        val device = engine(disk)
        device.setChoice(1,source.sourceId,false)
        assertFalse(device.allowsAddonRequest(1,"https://addon.example/config"))
        assertFalse(device.allowsAddonRequest(1,"https://addon.example/config/catalog/movie/top.json"))
        assertTrue(device.allowsAddonRequest(1,"https://addon.example/config-other/manifest.json"))
        assertEquals("https://addon.example/config?token=A",DeviceSourcePolicy.addonReference("https://addon.example/config/manifest.json?token=A"))
        assertEquals("https://addon.example/config?token=A",DeviceSourcePolicy.addonReference("https://addon.example/config?token=A"))
    }

    @Test fun reconnectWithNoLocalWorkMakesNoRequest() = runTest {
        var requests = 0
        val device = engine(cached()) { _, _ -> requests++; error("Must not request") }
        device.refresh(1,false,false)
        assertEquals(0,requests)
        assertFalse(DevicePreferenceRefreshPolicy.hasLocalWork(false,false,false))
        assertTrue(DevicePreferenceRefreshPolicy.hasLocalWork(false,true,false))
        assertTrue(DevicePreferenceRefreshPolicy.hasLocalWork(false,false,true))
    }

    @Test fun profileSwapSnapshotRefreshesSourceIdentityMappings() = runTest {
        val moved = source.copy(sourceId = "moved-source",sourceRef = "moved-playlist")
        val device = engine(cached()) { name, _ -> when(name) {
            "device_preferences_read" -> json.encodeToJsonElement(DevicePreferencePage(true,1,2,2,false,
                listOf(DevicePreferenceValue(1,moved.sourceId,false,2))))
            "device_sources_list" -> json.encodeToJsonElement(listOf(moved))
            else -> error("unexpected RPC")
        } }
        device.refresh(1,false,true)
        assertEquals(moved,device.state.value.disk.sources[1]!!.single())
        assertFalse(device.allows(1,"iptv",moved.sourceRef))
    }

    @Test fun corruptStorageFailsClosedRatherThanEnablingSources() {
        val device = engine(Memory("broken"))
        assertEquals("storage_error",device.state.value.mode)
        assertFalse(device.allows(1,"iptv",source.sourceRef))
    }

    @Test fun guestChoicesSurviveEmptyStartupListsAndFreshUiIds() {
        val addon = source.copy(sourceId = "addon-id",kind = "addon",sourceRef = "https://guest.example/manifest.json")
        val disk = Memory(json.encodeToString(DevicePreferenceDisk(sources = mapOf(1 to listOf(source,addon)))))
        val before = engine(disk,local = true)
        before.setChoice(1,source.sourceId,false)
        before.setChoice(1,addon.sourceId,false)
        before.localSources(1,emptyList()) // DataStore's initial value before the real source list arrives.
        assertFalse(before.allows(1,"iptv",source.sourceRef))
        assertFalse(before.allowsAddonRequest(1,"https://guest.example/catalog/movie/top.json"))
        val restarted = engine(disk,local = true)
        restarted.localSources(1,listOf(source.copy(sourceId = "new-ui-id"),addon.copy(sourceId = "new-addon-ui-id")))
        assertEquals(listOf(source.sourceId,addon.sourceId),restarted.state.value.disk.sources[1]!!.map { it.sourceId })
        assertFalse(restarted.allows(1,"iptv",source.sourceRef))
        assertFalse(restarted.allowsAddonRequest(1,addon.sourceRef))
        restarted.setChoice(1,source.sourceId,true)
        assertTrue(restarted.allows(1,"iptv",source.sourceRef))
        assertFalse(restarted.allowsAddonRequest(1,addon.sourceRef))
    }

    // Sentry DESKTOP-5/6/7 (B337): the guest source list is committed from a screen effect, and a failed protected-storage
    // write threw out of it and crashed the app. Old code: localSources rethrew the storage exception.
    @Test fun aGuestSourceListThatCannotBeSavedIsReportedNotThrown() {
        val disk = Memory()
        val guest = engine(disk,local = true)
        guest.startLocal()
        disk.fail = true
        guest.localSources(1,listOf(source))
        assertEquals(DeviceSourceEngine.LOCAL_SAVE_FAILED,guest.state.value.message,"the failed save is shown")
        assertEquals("local",guest.state.value.mode,"sources stay usable for this session")
        assertTrue(guest.allows(1,"iptv",source.sourceRef))
        assertEquals(listOf(source.sourceId),guest.state.value.disk.sources[1]!!.map { it.sourceId },"kept in memory")
        disk.fail = false
        guest.localSources(1,listOf(source)) // The next emission retries the same list.
        assertNull(guest.state.value.message,"cleared once saved")
        assertTrue(disk.value!!.contains(source.sourceRef),"the retried list reached storage")
    }

    @Test fun configuredAddonsOnTheSameHostKeepIndependentChoices() {
        val root = source.copy(sourceId = "root",kind = "addon",sourceRef = "https://addon.example")
        val path = root.copy(sourceId = "path",sourceRef = "https://addon.example/config")
        val query = root.copy(sourceId = "query",sourceRef = "https://addon.example?token=B")
        val disk = Memory(json.encodeToString(DevicePreferenceDisk(binding = SavedDeviceBinding("setup","Phone","secret"),
            cursor = 0,sources = mapOf(1 to listOf(root,path,query)))))
        val device = engine(disk)
        device.setChoice(1,root.sourceId,false)
        assertFalse(device.allowsAddonRequest(1,root.sourceRef + "/manifest.json"))
        assertTrue(device.allowsAddonRequest(1,path.sourceRef + "/manifest.json"))
        assertTrue(device.allowsAddonRequest(1,path.sourceRef + "/catalog/movie/top.json"))
        assertTrue(device.allowsAddonRequest(1,"https://addon.example/catalog/movie/top.json?token=B"))
        device.setChoice(1,query.sourceId,false)
        assertFalse(device.allowsAddonRequest(1,"https://addon.example/stream/movie/id.json?token=B"))
        assertTrue(device.allowsAddonRequest(1,path.sourceRef + "/catalog/movie/top.json"))
    }

    // --- B224 / B171: typed refusal, verify + inspect access, storage re-read ---------------------------

    @Test fun refusalIsATypedCancellationCarryingKindAndModeOnly() = runTest {
        val refusals = mutableListOf<Pair<String, String>>()
        val device = DeviceSourceEngine(Memory("broken"), { _, _ -> error("offline") }, { "id" }, { "s" }, { 1_000L }, "android",
            onRefused = { kind, mode -> refusals += kind to mode })
        val failure = assertFailsWith<SourceDisabledOnDeviceException> { device.guarded(1,"iptv",source.sourceRef) { "ran" } }
        assertEquals("iptv", failure.kind)
        assertEquals("storage_error", failure.mode)
        assertEquals(listOf("iptv" to "storage_error"), refusals, "exactly one line per refusal, no host or id")
        // Only now a second, separate refusal: it must be a cancellation to structured concurrency, not a failure.
        // Existing cancellation handling keeps working: structured concurrency treats it as cancellation, not a crash.
        val scoped = async { device.guarded(1,"iptv",source.sourceRef) { "ran" } }
        runCurrent()
        assertTrue(scoped.isCancelled || scoped.isCompleted)
        assertFailsWith<CancellationException> { scoped.await() }
    }

    @Test fun addTimeVerifyRunsForAnUnsavedPlaylistWhileTheEngineIsNotReady() = runTest {
        for (memory in listOf(Memory("broken"), Memory())) { // storage_error, and loading (no binding yet)
            val device = engine(memory)
            assertFalse(device.state.value.ready)
            assertFailsWith<SourceDisabledOnDeviceException>("discovery stays closed") {
                device.guarded(1,"iptv","brand-new-playlist") { "ran" }
            }
            assertEquals("ran", device.guarded(1,"iptv","brand-new-playlist", DeviceSourceAccess.VERIFY) { "ran" })
            assertFalse(device.allows(1,"iptv","brand-new-playlist"), "verifying never makes the source usable")
        }
    }

    @Test fun verifyStillRefusesASourceThisDeviceKnowsToBeOff() = runTest {
        val device = engine(cached(listOf(DevicePreferenceValue(1,source.sourceId,false,1))))
        assertFailsWith<SourceDisabledOnDeviceException> { device.guarded(1,"iptv",source.sourceRef,DeviceSourceAccess.VERIFY) { "ran" } }
    }

    @Test fun inspectionReadsADisabledSourceButDiscoveryStaysClosedAndNothingChanges() = runTest {
        val off = DevicePreferenceValue(1,source.sourceId,false,1)
        val device = engine(cached(listOf(off)))
        val before = device.state.value
        assertEquals("ran", device.guarded(1,"iptv",source.sourceRef,DeviceSourceAccess.INSPECT) { "ran" })
        assertFailsWith<SourceDisabledOnDeviceException> { device.guarded(1,"iptv",source.sourceRef) { "ran" } }
        assertFalse(device.allows(1,"iptv",source.sourceRef))
        assertFalse(device.choice(1,source.sourceId))
        assertEquals(before.disk, device.state.value.disk, "inspection cannot enable or alter anything")
        assertEquals(before.availabilityEpoch, device.state.value.availabilityEpoch)
    }

    @Test fun storageThatFailedAtStartupIsReadAgainOnRefreshInsteadOfStayingBrokenUntilRelaunch() = runTest {
        val memory = Memory("broken")
        val device = engine(memory)
        assertEquals("storage_error", device.state.value.mode)
        device.refresh(1,false,false)
        assertEquals("storage_error", device.state.value.mode, "still unreadable: stays closed")
        assertFalse(device.allows(1,"iptv",source.sourceRef))
        memory.value = cached().value // the keychain became readable (first unlock)
        device.refresh(1,false,false)
        assertEquals("ready", device.state.value.mode)
        assertNull(device.state.value.message)
        assertTrue(device.allows(1,"iptv",source.sourceRef))
    }

    @Test fun refusalNamesWhoTurnedTheSourceOff() = runTest {
        val accountOff = source.copy(accountEnabled = false)
        val acc = Memory(json.encodeToString(DevicePreferenceDisk(binding = SavedDeviceBinding("setup","Phone","secret"), cursor = 0, sources = mapOf(1 to listOf(accountOff)))))
        val device = engine(acc)
        assertEquals(RefusalScope.ACCOUNT, assertFailsWith<SourceDisabledOnDeviceException> { device.guarded(1,"iptv",source.sourceRef,DeviceSourceAccess.VERIFY) { "x" } }.scope)
        val here = engine(cached(listOf(DevicePreferenceValue(1,source.sourceId,false,1))))
        assertEquals(RefusalScope.DEVICE, assertFailsWith<SourceDisabledOnDeviceException> { here.guarded(1,"iptv",source.sourceRef,DeviceSourceAccess.VERIFY) { "x" } }.scope)
    }

    @Test fun signInThatNeverSettlesRefusesAfterTheWaitAndASettledOneProceeds() = runTest {
        val neverSettles = kotlinx.coroutines.flow.MutableStateFlow<com.nuvio.app.core.auth.AuthState>(com.nuvio.app.core.auth.AuthState.Loading)
        val waiting = async { awaitAuthSettled(neverSettles) }
        testScheduler.advanceTimeBy(AUTH_SETTLE_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(waiting.isCompleted, "still waiting just inside the limit")
        testScheduler.advanceTimeBy(2)
        runCurrent()
        assertFalse(waiting.await(), "refused once the wait is over")
        val settlesLater = kotlinx.coroutines.flow.MutableStateFlow<com.nuvio.app.core.auth.AuthState>(com.nuvio.app.core.auth.AuthState.Loading)
        val second = async { awaitAuthSettled(settlesLater) }
        testScheduler.advanceTimeBy(3_000)
        settlesLater.value = com.nuvio.app.core.auth.AuthState.Unauthenticated
        runCurrent()
        assertTrue(second.await(), "proceeds as soon as sign-in settles")
    }

    /** TV-J: Main serialised a `device_*` RPC body because refresh ran its calls on the caller's (Compose Main) dispatcher. */
    @Test fun refreshRunsItsCallsOnTheEnginesCallContextNotTheCallers() = runTest {
        val io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler, name = "engine-io")
        val callerInterceptor = coroutineContext[kotlin.coroutines.ContinuationInterceptor]
        val seen = mutableListOf<kotlin.coroutines.ContinuationInterceptor?>()
        val device = DeviceSourceEngine(cached(), { name, _ ->
            seen += kotlinx.coroutines.currentCoroutineContext()[kotlin.coroutines.ContinuationInterceptor]
            when (name) {
                "device_sources_list" -> json.encodeToJsonElement(listOf(source))
                "device_setups_list" -> JsonArray(emptyList())
                else -> page()
            }
        }, { "id" }, { "secret" }, { 1_000L }, "android", callContext = io)
        device.refresh(1)
        assertEquals("ready", device.state.value.mode)
        assertTrue(seen.isNotEmpty(), "the refresh made its calls")
        assertTrue(seen.all { it === io }, "every call ran on the engine's context")
        assertFalse(seen.any { it === callerInterceptor }, "no call ran on the caller's dispatcher")
    }

    /** Marks the code it dispatches, so a non-suspend storage write can tell whether it runs on the engine's context. */
    private class MarkingDispatcher(private val inner: kotlinx.coroutines.CoroutineDispatcher) : kotlinx.coroutines.CoroutineDispatcher() {
        var running = false
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: kotlinx.coroutines.Runnable) =
            inner.dispatch(context, kotlinx.coroutines.Runnable { running = true; try { block.run() } finally { running = false } })
    }

    /**
     * TV-G / TV-19 (Sentry ANR): a commit writes the protected store (keystore + synchronous file write); dialog buttons
     * ran setChoice, resolve, startLocal and select's first commit on Main. Every storage write runs on the engine's
     * context. Red on the old code: offMain did not exist and select committed on the caller's dispatcher.
     */
    @Test fun dialogMutationsCommitOnTheEnginesCallContextNotTheCallers() = runTest {
        val io = MarkingDispatcher(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler, name = "engine-io"))
        val writes = mutableListOf<Boolean>()
        val memory = cached()
        val storage = object : DevicePreferenceStorage {
            override fun read() = memory.value
            override fun write(value: String) { writes += io.running; memory.value = value }
        }
        val device = DeviceSourceEngine(storage, { name, _ ->
            when (name) {
                "device_sources_list" -> json.encodeToJsonElement(listOf(source))
                "device_setups_list" -> JsonArray(emptyList())
                else -> page()
            }
        }, { "id" }, { "secret" }, { 1_000L }, "android", callContext = io)
        device.refresh(1)
        writes.clear()

        device.offMain { setChoice(1, source.sourceId, false) }
        device.offMain { resolve(1, source.sourceId, true) }
        device.select("This device", profile = 1)

        assertTrue(writes.isNotEmpty(), "the mutations wrote storage")
        assertTrue(writes.all { it }, "every storage write ran on the engine's context: $writes")
    }
}

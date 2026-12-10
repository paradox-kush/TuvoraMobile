package com.nuvio.app.features.assistant

import com.nuvio.app.core.contracts.AskEducationState
import com.nuvio.app.features.assistant.api.StoredCard
import com.nuvio.app.features.assistant.api.StoredCardKind
import com.nuvio.app.features.assistant.api.StoredChat
import com.nuvio.app.features.assistant.api.StoredTurn
import com.nuvio.app.features.assistant.internal.FileBackedAssistantPrefs
import com.nuvio.app.features.assistant.internal.FileBackedChatHistoryStore
import com.nuvio.app.features.assistant.internal.FileBackedNames
import com.nuvio.app.features.assistant.internal.PrivateTextFiles
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class MemoryFiles : PrivateTextFiles {
    val map = HashMap<String, String>()
    override fun read(name: String): String? = map[name]
    override fun write(name: String, text: String) { map[name] = text }
    override fun delete(name: String) { map.remove(name) }
}

class FileBackedStoresTest {
    private fun chat(id: String, profile: String) = StoredChat(
        id = id, profileId = profile, title = "t", createdAtMs = 1, lastMessageAtMs = 2, lastUsedAtMs = 3,
        turns = listOf(StoredTurn("hi", "hello", StoredCard(StoredCardKind.ANSWER))),
    )

    @Test
    fun `chats are kept per profile and deleted per profile`() = runTest {
        val store = FileBackedChatHistoryStore(MemoryFiles())
        store.replaceAll("p1", listOf(chat("a", "p1"), chat("b", "p1"))).getOrThrow()
        store.replaceAll("p2", listOf(chat("c", "p2"))).getOrThrow()
        assertEquals(listOf("a", "b"), store.load("p1").getOrThrow().map { it.id })
        store.delete("p1", "a").getOrThrow()
        assertEquals(listOf("b"), store.load("p1").getOrThrow().map { it.id })
        store.deleteAll("p1").getOrThrow()
        assertEquals(emptyList(), store.load("p1").getOrThrow())
        assertEquals(listOf("c"), store.load("p2").getOrThrow().map { it.id }, "the other profile is untouched")
    }

    @Test
    fun `an unreadable chats file is a failure and never an empty list`() = runTest {
        val files = MemoryFiles()
        files.write(FileBackedNames.chats("p1"), "{garbage")
        assertTrue(FileBackedChatHistoryStore(files).load("p1").isFailure)
    }

    @Test
    fun `a profile id cannot escape the file name`() {
        assertEquals("assistant-chats-___etc_passwd.json", FileBackedNames.chats("../etc/passwd"))
    }

    @Test
    fun `watch sharing is per profile and on by default and the notice is per device`() = runTest {
        var profile: String? = "p1"
        val prefs = FileBackedAssistantPrefs(MemoryFiles()) { profile }
        assertTrue(prefs.watchSharingOn(), "default on")
        prefs.setWatchSharingOn(false)
        assertFalse(prefs.watchSharingOn())
        profile = "p2"
        assertTrue(prefs.watchSharingOn(), "another profile keeps its own switch")
        assertEquals(null, prefs.dataNoticeVersion())
        prefs.recordDataNotice(2)
        profile = "p1"
        assertEquals(2, prefs.dataNoticeVersion(), "the notice follows the device")
        assertFalse(prefs.watchSharingOn(), "p1 switch survived the notice write")
        prefs.clearDataNotice()
        assertEquals(null, prefs.dataNoticeVersion())
    }

    @Test
    fun `the Assistant switch is per device and on by default and survives other writes`() = runTest {
        var profile: String? = "p1"
        val files = MemoryFiles()
        val prefs = FileBackedAssistantPrefs(files) { profile }
        assertTrue(prefs.askShownOnDevice(), "default on")
        prefs.setAskShownOnDevice(false)
        profile = "p2"
        assertFalse(prefs.askShownOnDevice(), "one switch for every profile on this device")
        prefs.setWatchSharingOn(false)
        prefs.recordDataNotice(3)
        prefs.clearDataNotice()
        assertFalse(prefs.askShownOnDevice(), "other writes keep the key")
        assertFalse(FileBackedAssistantPrefs(files) { "p3" }.askShownOnDevice(), "stored, not held in memory")
    }

    @Test
    fun `an unreadable prefs file falls back to the defaults`() = runTest {
        val files = MemoryFiles()
        files.write(FileBackedNames.PREFS, "not json")
        val prefs = FileBackedAssistantPrefs(files) { "p1" }
        assertEquals(null, prefs.dataNoticeVersion())
        assertTrue(prefs.watchSharingOn())
        assertTrue(prefs.askShownOnDevice())
    }

    @Test
    fun `what a profile was told about Ask is per profile and survives other writes`() = runTest {
        var profile: String? = "p1"
        val files = MemoryFiles()
        val prefs = FileBackedAssistantPrefs(files) { profile }
        assertEquals(AskEducationState(), prefs.educationState(), "nothing shown by default")
        val told = AskEducationState(tipShown = true, examplesVisits = 2, examplesDismissed = false, askOpenedEver = true)
        prefs.setEducationState(told)
        profile = "p2"
        assertEquals(AskEducationState(), prefs.educationState(), "another profile is told afresh")
        prefs.setWatchSharingOn(false)
        prefs.recordDataNotice(3)
        prefs.setAskShownOnDevice(false)
        profile = "p1"
        assertEquals(told, FileBackedAssistantPrefs(files) { "p1" }.educationState(), "stored, and kept by the other writes")
    }
}

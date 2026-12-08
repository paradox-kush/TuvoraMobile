package com.nuvio.app.features.assistant.internal

import com.nuvio.app.core.contracts.AskEducationPolicy
import com.nuvio.app.core.contracts.AskEducationState
import com.nuvio.app.features.assistant.api.AssistantPrefsPort
import com.nuvio.app.features.assistant.api.ChatHistoryStore
import com.nuvio.app.features.assistant.api.StoredChat
import com.nuvio.app.features.assistant.internal.history.StoredChatCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The one OS mechanism the phone's assistant files need: small named text files in the app's private storage.
 * Android backs it with `filesDir` + `AtomicFile`; iOS with Application Support + an atomic write. Writes are
 * all-or-nothing (a crash never leaves half a file). Names are already safe file names ([FileBackedNames]).
 */
internal interface PrivateTextFiles {
    /** The file's text, or null when it does not exist. Throws when it exists but cannot be read. */
    fun read(name: String): String?
    fun write(name: String, text: String)
    fun delete(name: String)
}

internal object FileBackedNames {
    /** A profile id (or anything) as a file-name stem: only `A-Z a-z 0-9 _ -`. */
    fun safe(id: String): String = buildString(id.length) {
        for (c in id) append(if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-') c else '_')
    }

    fun chats(profileId: String) = "assistant-chats-${safe(profileId)}.json"
    const val PREFS = "assistant-prefs.json"
}

/**
 * Recent chats on THIS device (D41): one JSON file per profile. Never synced, never sent anywhere. Same behaviour as
 * Desktop's store: a file that cannot be decoded is a failure ("Couldn't open your earlier chats."), never "no chats".
 */
internal class FileBackedChatHistoryStore(private val files: PrivateTextFiles) : ChatHistoryStore {
    private val lock = Mutex()

    override suspend fun load(profileId: String): Result<List<StoredChat>> = io {
        val text = files.read(FileBackedNames.chats(profileId)) ?: return@io emptyList()
        StoredChatCodec.decode(text) ?: error("unreadable chat history")
    }

    override suspend fun replaceAll(profileId: String, chats: List<StoredChat>): Result<Unit> = io {
        if (chats.isEmpty()) files.delete(FileBackedNames.chats(profileId))
        else files.write(FileBackedNames.chats(profileId), StoredChatCodec.encode(chats))
    }

    override suspend fun delete(profileId: String, chatId: String): Result<Unit> {
        val current = load(profileId).getOrElse { return Result.failure(it) }
        return replaceAll(profileId, current.filterNot { it.id == chatId })
    }

    override suspend fun deleteAll(profileId: String): Result<Unit> = io { files.delete(FileBackedNames.chats(profileId)) }

    private suspend fun <T> io(block: () -> T): Result<T> = withContext(Dispatchers.IO) { lock.withLock { runCatching(block) } }
}

/**
 * The assistant's choices on THIS device, one small JSON file:
 * `{"data_notice": 1, "ask_shown": true, "watch_sharing.<profile>": true, "ask_education.<profile>": {…}}`.
 * The data-use notice belongs to the ChatGPT connection (one per device); the watch-history switch belongs to a
 * profile ([profileId] is read at every call, so a profile switch needs no new instance). Never synced. A file that
 * cannot be read counts as "notice not shown" and the switch as on, its default.
 */
internal class FileBackedAssistantPrefs(
    private val files: PrivateTextFiles,
    private val profileId: () -> String?,
) : AssistantPrefsPort {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun dataNoticeVersion(): Int? = (read()[NOTICE] as? JsonPrimitive)?.intOrNull

    override suspend fun recordDataNotice(version: Int) = write { it + (NOTICE to JsonPrimitive(version)) }

    override suspend fun clearDataNotice() = write { it - NOTICE }

    override suspend fun watchSharingOn(): Boolean = (read()[sharingKey()] as? JsonPrimitive)?.booleanOrNull ?: true

    override suspend fun setWatchSharingOn(on: Boolean) {
        val key = sharingKey()
        write { it + (key to JsonPrimitive(on)) }
    }

    override suspend fun askShownOnDevice(): Boolean = (read()[ASK_SHOWN] as? JsonPrimitive)?.booleanOrNull ?: true

    override suspend fun setAskShownOnDevice(on: Boolean) = write { it + (ASK_SHOWN to JsonPrimitive(on)) }

    override suspend fun educationState(): AskEducationState {
        val o = read()[educationKey()] as? JsonObject ?: return AskEducationState()
        return AskEducationState(
            tipShown = (o["tip"] as? JsonPrimitive)?.booleanOrNull ?: false,
            examplesVisits = ((o["visits"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, AskEducationPolicy.EXAMPLE_VISITS),
            examplesDismissed = (o["dismissed"] as? JsonPrimitive)?.booleanOrNull ?: false,
            askOpenedEver = (o["opened"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    override suspend fun setEducationState(state: AskEducationState) {
        val key = educationKey()
        val value = JsonObject(
            mapOf(
                "tip" to JsonPrimitive(state.tipShown),
                "visits" to JsonPrimitive(state.examplesVisits),
                "dismissed" to JsonPrimitive(state.examplesDismissed),
                "opened" to JsonPrimitive(state.askOpenedEver),
            ),
        )
        write { it + (key to value) }
    }

    private fun educationKey() = EDUCATION_PREFIX + FileBackedNames.safe(profileId() ?: "none")

    private fun sharingKey() = SHARING_PREFIX + FileBackedNames.safe(profileId() ?: "none")

    private suspend fun write(change: (Map<String, JsonElement>) -> Map<String, JsonElement>) = lock.withLock {
        withContext(Dispatchers.IO) {
            // Only the keys this class owns survive a write; a new key must be listed here or the next write drops it.
            val current = readUnlocked().filterKeys { it == NOTICE || it == ASK_SHOWN || it.startsWith(SHARING_PREFIX) || it.startsWith(EDUCATION_PREFIX) }
            files.write(FileBackedNames.PREFS, JsonObject(change(current)).toString())
        }
    }

    private suspend fun read(): JsonObject = lock.withLock { withContext(Dispatchers.IO) { readUnlocked() } }

    private fun readUnlocked(): JsonObject = runCatching {
        val text = files.read(FileBackedNames.PREFS) ?: return JsonObject(emptyMap())
        json.parseToJsonElement(text) as JsonObject
    }.getOrDefault(JsonObject(emptyMap()))

    private companion object {
        const val NOTICE = "data_notice"
        const val SHARING_PREFIX = "watch_sharing."
        /** Per profile (DR-56 §4): `{"tip": bool, "visits": 0-3, "dismissed": bool, "opened": bool}`. */
        const val EDUCATION_PREFIX = "ask_education."
        /** Device-level, like the notice: one switch for every profile on this device. */
        const val ASK_SHOWN = "ask_shown"
    }
}

package com.nuvio.app.features.assistant.internal

import com.nuvio.app.features.assistant.api.AssistantPrefsPort

/** Prefs that last for the process only: the default for tests and for platforms that do not store them yet. */
class MemoryAssistantPrefs : AssistantPrefsPort {
    private val shared = mutableSetOf<String>()

    override suspend fun watchHistoryShared(profileId: String): Boolean = profileId in shared

    override suspend fun setWatchHistoryShared(profileId: String, shared: Boolean) {
        if (shared) this.shared += profileId else this.shared -= profileId
    }
}

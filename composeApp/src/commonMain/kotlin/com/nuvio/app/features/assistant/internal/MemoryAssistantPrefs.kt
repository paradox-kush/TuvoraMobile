package com.nuvio.app.features.assistant.internal

import com.nuvio.app.features.assistant.api.AssistantPrefsPort

/** Prefs that last for the process only: the default for tests and for platforms that do not store them yet. */
class MemoryAssistantPrefs(
    private var notice: Int? = null,
    private var sharingOn: Boolean = true,
    private var askShown: Boolean = true,
) : AssistantPrefsPort {
    override suspend fun dataNoticeVersion(): Int? = notice
    override suspend fun recordDataNotice(version: Int) { notice = version }
    override suspend fun clearDataNotice() { notice = null }
    override suspend fun watchSharingOn(): Boolean = sharingOn
    override suspend fun setWatchSharingOn(on: Boolean) { sharingOn = on }
    override suspend fun askShownOnDevice(): Boolean = askShown
    override suspend fun setAskShownOnDevice(on: Boolean) { askShown = on }
}

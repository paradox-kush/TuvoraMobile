package com.nuvio.app.features.notifications

/** One OS notification for a programme reminder, already worded. [silent]: no sound or vibration (quiet hours). */
data class ProgrammeReminderNotification(
    val id: String,
    val title: String,
    val body: String,
    val fireAtMs: Long,
    val silent: Boolean,
)

/**
 * Where programme reminders live on this device, and how the OS is told about them (F5). Android: alarms posting a
 * notification; iPhone/iPad: local notifications; Apple TV and Desktop: none ([deliversOsNotifications] false) — the
 * in-app card ([ProgrammeReminderPolicy.due]) is the reminder there.
 */
internal expect object ProgrammeReminderPlatform {
    val deliversOsNotifications: Boolean
    fun loadState(key: String): String?
    fun saveState(key: String, value: String)

    /** Replaces every programme reminder this app has handed the OS with [notifications]. */
    suspend fun replaceScheduled(notifications: List<ProgrammeReminderNotification>)
}

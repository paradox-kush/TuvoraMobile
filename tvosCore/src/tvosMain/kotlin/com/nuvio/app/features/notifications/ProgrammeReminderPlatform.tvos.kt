package com.nuvio.app.features.notifications

import platform.Foundation.NSUserDefaults

// tvOS user notifications can only badge the app icon (no alert, no sound), so a programme reminder has no OS
// delivery on Apple TV. The reminder is the in-app card instead: the SwiftUI shell asks TvProgrammeReminders for
// what is due (ProgrammeReminderPolicy.due) and sleeps until nextDueAtMs. Storage is the same NSUserDefaults store.
internal actual object ProgrammeReminderPlatform {
    private const val PREFIX = "tuvora_programme_reminders."

    actual val deliversOsNotifications: Boolean = false

    actual fun loadState(key: String): String? = NSUserDefaults.standardUserDefaults.stringForKey(PREFIX + key)

    actual fun saveState(key: String, value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = PREFIX + key)
    }

    actual suspend fun replaceScheduled(notifications: List<ProgrammeReminderNotification>) = Unit
}

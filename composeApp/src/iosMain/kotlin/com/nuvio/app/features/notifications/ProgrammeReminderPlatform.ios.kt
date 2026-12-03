package com.nuvio.app.features.notifications

import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

/**
 * iPhone/iPad: one local notification per planned reminder, on a time-interval trigger (zone-free: the reminder is
 * an instant). Silent ones carry no sound. Only this app's own programme-reminder ids are ever removed, so episode
 * alerts are untouched. Apple TV supplies its own actual in tvosCore (tvOS notifications cannot show an alert).
 */
internal actual object ProgrammeReminderPlatform {
    private const val PREFIX = "tuvora_programme_reminders."
    private const val SCHEDULED_KEY = "tuvora_programme_reminders.scheduled"
    private const val ID_PREFIX = "programme-reminder:"

    actual val deliversOsNotifications: Boolean = true

    actual fun loadState(key: String): String? = NSUserDefaults.standardUserDefaults.stringForKey(PREFIX + key)

    actual fun saveState(key: String, value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = PREFIX + key)
    }

    actual suspend fun replaceScheduled(notifications: List<ProgrammeReminderNotification>) {
        val center = UNUserNotificationCenter.currentNotificationCenter()
        val defaults = NSUserDefaults.standardUserDefaults
        val previous = defaults.stringForKey(SCHEDULED_KEY)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        if (previous.isNotEmpty()) center.removePendingNotificationRequestsWithIdentifiers(previous)
        val nowSec = NSDate().timeIntervalSince1970
        val armed = ArrayList<String>()
        for (n in notifications) {
            val seconds = n.fireAtMs / 1000.0 - nowSec
            if (seconds < 1.0) continue
            val content = UNMutableNotificationContent().apply {
                setTitle(n.title)
                setBody(n.body)
                if (!n.silent) setSound(UNNotificationSound.defaultSound)
            }
            val identifier = ID_PREFIX + n.id
            val request = UNNotificationRequest.requestWithIdentifier(
                identifier = identifier,
                content = content,
                trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(seconds, repeats = false),
            )
            center.addNotificationRequest(request) { _ -> }
            armed += identifier
        }
        defaults.setObject(armed.joinToString("\n"), forKey = SCHEDULED_KEY)
    }
}

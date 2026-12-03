package com.nuvio.app.features.notifications

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.nuvio.app.features.settings.AppIconPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.notifications_channel_programme_reminders_description
import nuvio.composeapp.generated.resources.notifications_channel_programme_reminders_name
import nuvio.composeapp.generated.resources.notifications_channel_programme_reminders_quiet_name
import org.jetbrains.compose.resources.getString

/**
 * Android: one alarm per planned reminder; [ProgrammeReminderReceiver] posts the notification. Exact when the viewer
 * allowed exact alarms (the permission recordings already ask for), otherwise `setAndAllowWhileIdle`, which Doze may
 * defer by a few minutes — still before or near the start, since reminders fire five minutes early. Alarms do not
 * survive a reboot; the next app open re-arms them ([ProgrammeReminders.onAppOpened]).
 */
internal actual object ProgrammeReminderPlatform {
    private const val PREFS = "tuvora_programme_reminders"
    private const val SCHEDULED_KEY = "scheduled_ids"
    internal const val ACTION_FIRE = "com.nuvio.app.notifications.action.PROGRAMME_REMINDER"
    internal const val EXTRA_ID = "id"
    internal const val EXTRA_TITLE = "title"
    internal const val EXTRA_BODY = "body"
    internal const val EXTRA_SILENT = "silent"
    internal const val CHANNEL = "programme_reminders"
    internal const val CHANNEL_QUIET = "programme_reminders_quiet"

    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    private fun prefs(): SharedPreferences? = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    actual val deliversOsNotifications: Boolean = true

    actual fun loadState(key: String): String? = prefs()?.getString(key, null)

    actual fun saveState(key: String, value: String) {
        prefs()?.edit()?.putString(key, value)?.apply()
    }

    actual suspend fun replaceScheduled(notifications: List<ProgrammeReminderNotification>) {
        val context = appContext ?: return
        withContext(Dispatchers.IO) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return@withContext
            val prefs = prefs() ?: return@withContext
            prefs.getStringSet(SCHEDULED_KEY, emptySet()).orEmpty().forEach { id ->
                pendingIntent(context, id, null, create = false)?.let { am.cancel(it); it.cancel() }
            }
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            val armed = HashSet<String>()
            for (n in notifications) {
                val pending = pendingIntent(context, n.id, n, create = true) ?: continue
                try {
                    if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.fireAtMs, pending)
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.fireAtMs, pending)
                } catch (_: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.fireAtMs, pending)
                }
                armed += n.id
            }
            prefs.edit().putStringSet(SCHEDULED_KEY, armed).apply()
        }
    }

    private fun pendingIntent(context: Context, id: String, n: ProgrammeReminderNotification?, create: Boolean): PendingIntent? {
        val intent = Intent(context, ProgrammeReminderReceiver::class.java).apply {
            action = ACTION_FIRE
            data = android.net.Uri.parse("tuvora-reminder://$id".replace(" ", "%20"))
            if (n != null) {
                putExtra(EXTRA_ID, n.id)
                putExtra(EXTRA_TITLE, n.title)
                putExtra(EXTRA_BODY, n.body)
                putExtra(EXTRA_SILENT, n.silent)
            }
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, id.hashCode(), intent, flags)
    }

    internal fun post(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val silent = intent.getBooleanExtra(EXTRA_SILENT, false)
        ensureChannels(context)
        val launch = Intent().apply {
            component = AppIconPlatform.currentLauncherComponent(context)
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val content = PendingIntent.getActivity(context, id.hashCode(), launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, if (silent) CHANNEL_QUIET else CHANNEL)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setContentTitle(intent.getStringExtra(EXTRA_TITLE).orEmpty())
            .setContentText(intent.getStringExtra(EXTRA_BODY).orEmpty())
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setSilent(silent)
            .setAutoCancel(true)
            .setContentIntent(content)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id.hashCode(), notification) }
    }

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, runBlocking { getString(Res.string.notifications_channel_programme_reminders_name) }, NotificationManager.IMPORTANCE_HIGH).apply {
                    description = runBlocking { getString(Res.string.notifications_channel_programme_reminders_description) }
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_QUIET) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_QUIET, runBlocking { getString(Res.string.notifications_channel_programme_reminders_quiet_name) }, NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}

/** Posts a programme reminder when its alarm goes off. Not exported: only this app's alarms reach it. */
class ProgrammeReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ProgrammeReminderPlatform.ACTION_FIRE) return
        ProgrammeReminderPlatform.post(context.applicationContext, intent)
    }
}

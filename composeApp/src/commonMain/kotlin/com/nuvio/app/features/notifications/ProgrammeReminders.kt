package com.nuvio.app.features.notifications

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The viewer's programme reminders (F5 "Remind"): per device, per profile, never synced (see [ProgrammeReminder]).
 * Decisions are [ProgrammeReminderPolicy]'s; this keeps the list, persists it and hands the OS its plan.
 *
 * Rescheduled when a reminder changes, when the app opens, when the profile changes and when the alert choices
 * (quiet hours, Pause everything, Keep show names private) change — never on a timer.
 */
object ProgrammeReminders {
    private const val STATE_KEY = "programme_reminders"
    private val log = Logger.withTag("ProgrammeReminders")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ProgrammeReminder.serializer())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex()

    private val _reminders = MutableStateFlow<List<ProgrammeReminder>>(emptyList())
    val reminders: StateFlow<List<ProgrammeReminder>> = _reminders.asStateFlow()

    /**
     * True when a reminder is set on a phone whose notifications are off for Tuvora: the reminder could never arrive,
     * so the guide says so (with a way to the OS setting) instead of failing silently.
     */
    private val _notificationsBlocked = MutableStateFlow(false)
    val notificationsBlocked: StateFlow<Boolean> = _notificationsBlocked.asStateFlow()

    /** Opens the OS notification settings for Tuvora (the way back from a refused permission). */
    fun openNotificationSettings() = EpisodeReleaseNotificationPlatform.openNotificationSettings()

    private var loadedProfile: Int? = null
    private var prefsWatch: Job? = null

    /** Test seam. */
    internal var clock: () -> Long = { nowMs() }

    val deliversOsNotifications: Boolean get() = ProgrammeReminderPlatform.deliversOsNotifications

    fun ensureLoaded() {
        val profile = ProfileRepository.activeProfileId
        if (loadedProfile == profile) return
        loadedProfile = profile
        val raw = runCatching { ProgrammeReminderPlatform.loadState(ProfileScopedKey.of(STATE_KEY, profile)) }.getOrNull()
        val stored = raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
        _reminders.value = ProgrammeReminderPolicy.prune(stored, clock())
    }

    fun isSet(channelContentId: String, startMs: Long): Boolean {
        val id = ProgrammeReminderPolicy.idOf(channelContentId, startMs)
        return _reminders.value.any { it.id == id }
    }

    /**
     * Sets or clears the reminder. Returns true when it is now set. On a phone, setting the first one asks for
     * notification permission (the in-app card still works if the viewer says no).
     */
    suspend fun toggle(reminder: ProgrammeReminder): Boolean {
        ensureLoaded()
        val now = clock()
        val next = gate.withLock {
            val updated = ProgrammeReminderPolicy.toggle(_reminders.value, reminder, now)
            _reminders.value = updated
            persist(updated)
            updated
        }
        val isSet = next.any { it.id == reminder.id }
        if (isSet && ProgrammeReminderPlatform.deliversOsNotifications) {
            val authorized = runCatching {
                EpisodeReleaseNotificationPlatform.notificationsAuthorized() || EpisodeReleaseNotificationPlatform.requestAuthorization()
            }.getOrDefault(false)
            _notificationsBlocked.value = !authorized
        }
        if (next.isEmpty()) _notificationsBlocked.value = false
        reschedule()
        return isSet
    }

    /** The app came to the foreground: drop the passed ones and hand the OS the current plan. */
    fun onAppOpened() {
        ensureLoaded()
        watchPreferences()
        reschedule()
    }

    fun onProfileChanged() {
        ensureLoaded()
        reschedule()
    }

    private fun watchPreferences() {
        if (prefsWatch != null) return
        prefsWatch = scope.launch {
            EpisodeReleaseNotificationsRepository.uiState
                .map { it.preferences }
                .distinctUntilChanged()
                .drop(1)
                .collect { reschedule() }
        }
    }

    fun reschedule() {
        if (!ProgrammeReminderPlatform.deliversOsNotifications) return
        scope.launch {
            runCatching {
                val now = clock()
                val prefs = EpisodeReleaseNotificationsRepository.uiState.value.preferences
                val list = gate.withLock {
                    val pruned = ProgrammeReminderPolicy.prune(_reminders.value, now)
                    if (pruned != _reminders.value) { _reminders.value = pruned; persist(pruned) }
                    pruned
                }
                val plan = ProgrammeReminderPolicy.plan(list, now, prefs.allPaused, prefs.quietHours, ::minuteOfDay)
                ProgrammeReminderPlatform.replaceScheduled(plan.map { word(it, prefs.privateNames) })
            }.onFailure { log.w { "reschedule failed: ${it::class.simpleName}" } }
        }
    }

    private suspend fun word(p: PlannedProgrammeReminder, privateNames: Boolean): ProgrammeReminderNotification {
        val r = p.reminder
        val minutes = ((r.startMs - p.fireAtMs) / 60_000L).toInt()
        val title = when {
            privateNames -> getString(Res.string.programme_reminder_private_title)
            minutes >= 1 -> getString(Res.string.programme_reminder_title_soon, r.title, minutes)
            else -> getString(Res.string.programme_reminder_title_now, r.title)
        }
        val body = if (privateNames) getString(Res.string.programme_reminder_private_body)
        else getString(Res.string.programme_reminder_body, r.channelName)
        return ProgrammeReminderNotification(r.id, title, body, p.fireAtMs, p.silent)
    }

    private fun persist(list: List<ProgrammeReminder>) {
        val profile = loadedProfile ?: ProfileRepository.activeProfileId
        runCatching { ProgrammeReminderPlatform.saveState(ProfileScopedKey.of(STATE_KEY, profile), json.encodeToString(serializer, list)) }
    }

    @OptIn(ExperimentalTime::class)
    private fun minuteOfDay(ms: Long): Int {
        val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
        return t.hour * 60 + t.minute
    }

    @OptIn(ExperimentalTime::class)
    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
}

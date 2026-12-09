@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.notifications

import com.nuvio.app.core.contracts.DayTwoGuideAccess
import com.nuvio.app.core.contracts.LiveChannelNames
import com.nuvio.app.core.contracts.LivePictureAccess
import com.nuvio.app.core.contracts.LivePlaybackAccess
import com.nuvio.app.core.contracts.PlaybackContext
import com.nuvio.app.core.contracts.PlaybackContextAccess
import com.nuvio.app.core.contracts.PlayingChannelsAccess
import com.nuvio.app.core.deeplink.buildLiveChannelDeepLinkUrl
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.day_two_body
import nuvio.composeapp.generated.resources.day_two_private_body
import nuvio.composeapp.generated.resources.day_two_private_title
import nuvio.composeapp.generated.resources.day_two_title
import org.jetbrains.compose.resources.getString

/**
 * The day-2 "what's on your channels" notification for a new phone install (DR-57): records what was watched on day
 * one, offers the "heads-up tomorrow" card once after the first watch, and plans the one notification. The decisions
 * are [DayTwoNudgePolicy], [DayTwoPromptPolicy] and [DayOneViewingLog]; this object only loads, saves and asks.
 *
 * Phones only: on a platform whose OS shows no Tuvora notifications (Apple TV, Desktop) the install is treated as
 * not new, so nothing is recorded, asked or planned.
 */
internal object DayTwoNudge {
    private const val STATE_KEY = "day_two_v1"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<DayTwoState?>(null)
    val state: StateFlow<DayTwoState?> = _state.asStateFlow()

    private val _promptVisible = MutableStateFlow(false)

    /** The "heads-up tomorrow" card is up. */
    val promptVisible: StateFlow<Boolean> = _promptVisible.asStateFlow()

    /**
     * Decides new vs existing install once, at startup, before anything creates user state; then, while the install
     * is in its first days, follows what Live TV shows. Call after the playback ports are registered.
     */
    fun start(existingInstall: () -> Boolean) {
        if (_state.value != null) return
        val stored = runCatching { ProgrammeReminderPlatform.loadState(STATE_KEY) }.getOrNull()
            ?.let { runCatching { json.decodeFromString(DayTwoState.serializer(), it) }.getOrNull() }
        val existing = !ProgrammeReminderPlatform.deliversOsNotifications || runCatching(existingInstall).getOrDefault(true)
        val begun = DayOneViewingLog.begin(stored, nowMs(), existing)
        _state.value = begun
        if (stored == null) save(begun)
        if (begun.isNewInstall && !begun.done) followLiveTv()
    }

    /**
     * Live TV publishes the channel on screen ([PlayingChannelsAccess]) and the shell publishes the surface
     * ([PlaybackContextAccess]); nothing in the player knows about this feature. Stops once day two is over.
     */
    private fun followLiveTv() {
        scope.launch {
            var lastContext = PlaybackContext.None
            combine(
                PlayingChannelsAccess.current().ids,
                LivePictureAccess.current().playing,
                PlaybackContextAccess.current().current,
            ) { ids, picturePlaying, context ->
                DayOneViewingLog.countedChannel(ids, picturePlaying) to context
            }
                .distinctUntilChanged()
                .takeWhile { _state.value?.let { it.isNewInstall && !it.done } == true }
                .collect { (channelId, context) ->
                    val openId = _state.value?.openId
                    when {
                        channelId != null && channelId != openId -> onLiveStarted(channelId, channelNameFor(channelId))
                        channelId == null && openId != null -> mutate { DayOneViewingLog.stopped(it, nowMs(), zone()) }
                    }
                    if (lastContext == PlaybackContext.LiveTv && context != PlaybackContext.LiveTv) onLeftLiveTv()
                    lastContext = context
                }
        }
    }

    private fun channelNameFor(channelId: String): String =
        LivePlaybackAccess.current().channelInfoFor(channelId)?.name
            ?.takeIf { LiveChannelNames.isKnown(it) }
            .orEmpty()

    /** A live channel started showing (a tune or a zap). */
    internal fun onLiveStarted(channelContentId: String, channelName: String) {
        mutate { DayOneViewingLog.started(it, channelContentId, channelName, nowMs(), zone()) }
    }

    /** The viewer left Live TV. Offers the card if this is the moment for it (DR-57 b), else plans with what was watched. */
    internal fun onLeftLiveTv() {
        val after = mutate { DayOneViewingLog.stopped(it, nowMs(), zone()) } ?: return
        if (!after.isNewInstall || after.done) return
        scope.launch {
            val context = EpisodeReleaseNotificationsRepository.dayTwoPromptContext()
            // Already allowed: plan now with what was just watched (the guide may also have arrived since the open).
            if (context.permissionGranted) EpisodeReleaseNotificationsRepository.refreshAfterDayTwoChange()
            val ask = DayTwoPromptPolicy.shouldAsk(
                isNewInstall = true,
                firstLaunchDate = DayOneViewingLog.dayOne(after, zone()),
                today = Clock.System.now().toLocalDateTime(zone()).date,
                liveWatchedMs = after.liveWatchedMs,
                alreadyAsked = after.asked,
                permissionGranted = context.permissionGranted,
                permissionCanBeRequested = context.permissionCanBeRequested,
                switchOn = after.enabled,
                allPaused = context.allPaused,
            )
            if (!ask) return@launch
            mutate { it.copy(asked = true) }
            _promptVisible.value = true
            AlertTelemetry.send(AlertTelemetry.dayTwo(AlertTelemetry.DayTwoStep.Asked))
        }
    }

    /** "Yes": ask the OS right now; a grant plans the notification. */
    fun accept() {
        _promptVisible.value = false
        AlertTelemetry.send(AlertTelemetry.dayTwo(AlertTelemetry.DayTwoStep.Accepted))
        EpisodeReleaseNotificationsRepository.requestPermissionForDayTwo()
    }

    /** "Not now": final; only the Settings switch turns it back on. */
    fun decline() {
        _promptVisible.value = false
        AlertTelemetry.send(AlertTelemetry.dayTwo(AlertTelemetry.DayTwoStep.Declined))
    }

    /** The notification was tapped (it carries its own marker in the link). */
    fun onNotificationOpened() {
        AlertTelemetry.send(AlertTelemetry.dayTwo(AlertTelemetry.DayTwoStep.Opened))
    }

    /** The Settings switch. */
    fun setEnabled(enabled: Boolean) {
        mutate { it.copy(enabled = enabled) }
        EpisodeReleaseNotificationsRepository.refreshAfterDayTwoChange()
    }

    /** True while the Settings switch means something: a new install whose day two has not passed. */
    fun settingVisible(): Boolean = _state.value?.let { it.isNewInstall && !it.done } == true

    /** App opened: day two over means done; an open on day two itself is the result this feature exists for. */
    fun onAppOpened() {
        val now = Clock.System.now()
        val current = _state.value ?: return
        if (!current.isNewInstall || current.done) return
        val dayOne = DayOneViewingLog.dayOne(current, zone()) ?: return
        val today = now.toLocalDateTime(zone()).date
        if (DayTwoNudgePolicy.isExpired(now, zone(), Instant.fromEpochMilliseconds(current.firstLaunchAtMs))) {
            mutate(DayOneViewingLog::finished)
            return
        }
        if (today == dayOne.plus(DatePeriod(days = 1)) && !current.returnReported) {
            mutate { it.copy(returnReported = true) }
            AlertTelemetry.send(AlertTelemetry.dayTwo(AlertTelemetry.DayTwoStep.ReturnedDayTwo, watched = current.liveWatchedMs > 0L))
        }
    }

    /**
     * The notification to schedule now, or null. Reads the stored guide for day two through the IPTV port; worded
     * here because iOS cannot run code when it fires.
     */
    suspend fun plannedRequest(
        now: Instant,
        zone: TimeZone,
        permissionGranted: Boolean,
        allPaused: Boolean,
        quietHours: QuietHours,
        openedDates: Set<LocalDate>,
        otherAlertDates: Set<LocalDate>,
        privateNames: Boolean,
    ): Pair<PlannedDayTwo, EpisodeReleaseNotificationRequest>? {
        val current = _state.value ?: return null
        if (!current.isNewInstall || current.done) return null
        val firstLaunch = Instant.fromEpochMilliseconds(current.firstLaunchAtMs)
        if (DayTwoNudgePolicy.isExpired(now, zone, firstLaunch)) {
            mutate(DayOneViewingLog::finished)
            return null
        }
        val channels = current.dayOneChannels()
        if (channels.isEmpty() || current.startMinute == null) return null

        val dayTwo = firstLaunch.toLocalDateTime(zone).date.plus(DatePeriod(days = 1))
        val fromMs = dayTwo.atStartOfDayIn(zone).toEpochMilliseconds()
        val toMs = dayTwo.plus(DatePeriod(days = 1)).atStartOfDayIn(zone).toEpochMilliseconds()
        val rows = runCatching {
            DayTwoGuideAccess.current().airings(channels.map { it.channelContentId }, fromMs, toMs)
        }.getOrDefault(emptyList())

        val plan = DayTwoNudgePolicy.plan(
            DayTwoInput(
                now = now,
                zone = zone,
                firstLaunchAt = firstLaunch,
                enabled = current.enabled,
                allPaused = allPaused,
                permissionGranted = permissionGranted,
                alreadySent = current.done,
                dayOneChannels = channels,
                dayOneStartMinute = current.startMinute,
                airings = rows.map { GuideAiring(it.channelContentId, it.title, it.startMs, it.endMs) },
                quietHours = quietHours,
                openedDates = openedDates,
                otherAlertDates = otherAlertDates,
            ),
        ) ?: return null

        val start = Instant.fromEpochMilliseconds(plan.airing.startMs).toLocalDateTime(zone)
        val time = AlertClock.hhmm(start.hour * 60 + start.minute)
        val title = if (privateNames) {
            getString(Res.string.day_two_private_title, time)
        } else {
            getString(Res.string.day_two_title, plan.airing.title.trim(), time)
        }
        val body = if (privateNames) {
            getString(Res.string.day_two_private_body)
        } else {
            getString(Res.string.day_two_body, plan.channel.channelName)
        }
        return plan to EpisodeReleaseNotificationRequest(
            requestId = REQUEST_ID,
            notificationTitle = title,
            notificationBody = body,
            releaseDateIso = plan.fireDate.toString(),
            deepLinkUrl = buildLiveChannelDeepLinkUrl(plan.channel.channelContentId),
            fireAtEpochMs = plan.fireAt.toEpochMilliseconds(),
            quietHours = quietHours,
            expiresAtEpochMs = plan.airing.startMs,
        )
    }

    const val REQUEST_ID = "day-two-whats-on"

    private fun mutate(change: (DayTwoState) -> DayTwoState): DayTwoState? {
        var result: DayTwoState? = null
        _state.update { current ->
            if (current == null) {
                null
            } else {
                change(current).also { result = it }
            }
        }
        val saved = result ?: return null
        if (saved != _lastSaved) save(saved)
        return saved
    }

    private var _lastSaved: DayTwoState? = null

    private fun save(state: DayTwoState) {
        _lastSaved = state
        runCatching { ProgrammeReminderPlatform.saveState(STATE_KEY, json.encodeToString(DayTwoState.serializer(), state)) }
    }

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    private fun zone(): TimeZone = TimeZone.currentSystemDefault()

    fun resetForTest(state: DayTwoState? = null) {
        _state.value = state
        _promptVisible.value = false
        _lastSaved = null
    }
}

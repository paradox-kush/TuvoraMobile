package com.nuvio.app.features.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.nuvio.app.core.ui.NuvioActionLabel
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioSheetActionButton
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.recordings.api.ConfirmationKind
import com.nuvio.app.features.recordings.api.ProgrammeRecordPolicy
import com.nuvio.app.features.recordings.api.RecordOffer
import com.nuvio.app.features.recordings.api.RecordUnavailable
import com.nuvio.app.features.recordings.api.RecordingChannel
import com.nuvio.app.features.recordings.api.RecordingRuleFactory
import com.nuvio.app.features.recordings.api.RepeatCadence
import com.nuvio.app.features.recordings.api.RecordingsPort
import com.nuvio.app.features.recordings.api.ScheduleConfirmation
import com.nuvio.app.features.recordings.api.SeriesOffer
import nuvio.composeapp.generated.resources.Res
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.compose_livetv_search_remind
import nuvio.composeapp.generated.resources.compose_livetv_search_reminder_set
import nuvio.composeapp.generated.resources.recordings_rule_saved
import nuvio.composeapp.generated.resources.recordings_action_more_rules
import nuvio.composeapp.generated.resources.recordings_action_series_new_only
import nuvio.composeapp.generated.resources.recordings_action_repeat_daily
import nuvio.composeapp.generated.resources.recordings_action_repeat_weekdays
import nuvio.composeapp.generated.resources.recordings_action_repeat_weekly
import nuvio.composeapp.generated.resources.recordings_action_keyword_channel
import nuvio.composeapp.generated.resources.recordings_action_keyword_any
import nuvio.composeapp.generated.resources.recordings_weekday_0
import nuvio.composeapp.generated.resources.recordings_weekday_1
import nuvio.composeapp.generated.resources.recordings_weekday_2
import nuvio.composeapp.generated.resources.recordings_weekday_3
import nuvio.composeapp.generated.resources.recordings_weekday_4
import nuvio.composeapp.generated.resources.recordings_weekday_5
import nuvio.composeapp.generated.resources.recordings_weekday_6
import nuvio.composeapp.generated.resources.recordings_action_allow_exact
import nuvio.composeapp.generated.resources.recordings_action_cancel
import nuvio.composeapp.generated.resources.recordings_action_record
import nuvio.composeapp.generated.resources.recordings_action_record_series
import nuvio.composeapp.generated.resources.recordings_series_guide_failed
import nuvio.composeapp.generated.resources.recordings_action_view
import nuvio.composeapp.generated.resources.recordings_already_saved
import nuvio.composeapp.generated.resources.recordings_confirm_already
import nuvio.composeapp.generated.resources.recordings_confirm_cannot
import nuvio.composeapp.generated.resources.recordings_confirm_clash
import nuvio.composeapp.generated.resources.recordings_confirm_space_tight
import nuvio.composeapp.generated.resources.recordings_confirm_late
import nuvio.composeapp.generated.resources.recordings_confirm_recording_now
import nuvio.composeapp.generated.resources.recordings_confirm_live_series_count
import nuvio.composeapp.generated.resources.recordings_confirm_live_set
import nuvio.composeapp.generated.resources.recordings_confirm_next_open
import nuvio.composeapp.generated.resources.recordings_confirm_series_nothing
import nuvio.composeapp.generated.resources.recordings_confirm_set
import nuvio.composeapp.generated.resources.recordings_prepare_failed
import nuvio.composeapp.generated.resources.recordings_series_active
import nuvio.composeapp.generated.resources.recordings_action_stop_series
import nuvio.composeapp.generated.resources.recordings_unavailable_bad_times
import nuvio.composeapp.generated.resources.recordings_unavailable_needs_catch_up
import nuvio.composeapp.generated.resources.recordings_unavailable_over
import nuvio.composeapp.generated.resources.recordings_working
import nuvio.composeapp.generated.resources.recordings_confirm_series_count
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The Record / Record series / Cancel recording part of the programme sheet. The decisions are
 * [ProgrammeRecordPolicy] and [ScheduleConfirmationPolicy]; the I/O is [ProgrammeRecordingController].
 */
@Composable
internal fun ProgrammeRecordSection(
    channel: LiveGuideChannel,
    programme: XtreamProgram,
    description: String,
    shownProgrammes: List<XtreamProgram>,
    nowMs: Long,
    port: RecordingsPort,
    controller: ProgrammeRecordingController,
    onViewRecordings: () -> Unit,
    /** DR-42: the Remind me toggle drawn beside Record (null = the sheet shows none). */
    remind: (@Composable (Modifier) -> Unit)? = null,
) {
    val colors = MaterialTheme.nuvio.colors
    val state by port.state.collectAsStateWithLifecycle()
    val prep by controller.prep.collectAsStateWithLifecycle()
    val work by controller.work.collectAsStateWithLifecycle()
    LaunchedEffect(channel.contentId, programme.startMs) { controller.open(channel) }

    // DR-42: Remind me beside the Record button when there is one, on its own in every other state of a future programme.
    val recordButtonShown = (prep as? RecordPrep.Ready)?.let {
        ProgrammeRecordPolicy.offer(it.channel, programme.startMs, programme.endMs, nowMs, port.capabilities, state) is RecordOffer.Record
    } == true
    val remindPlacement = ProgrammeSheetActions.remindPlacement(programme.startMs, nowMs, recordButtonShown)

    Column(verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        when (val p = prep) {
            RecordPrep.Preparing -> Unit
            RecordPrep.Failed -> Note(stringResource(Res.string.recordings_prepare_failed))
            is RecordPrep.Ready -> {
                val confirmed = work as? RecordWork.Confirmed
                if (confirmed != null) {
                    ConfirmationBlock(confirmed.confirmation, controller, onViewRecordings)
                    return@Column
                }
                if (work == RecordWork.RuleSaved) {
                    Note(stringResource(Res.string.recordings_rule_saved))
                    ViewButton(onViewRecordings, Modifier.fillMaxWidth())
                    return@Column
                }
                if (work == RecordWork.Working) {
                    Note(stringResource(Res.string.recordings_working))
                    return@Column
                }
                if (work == RecordWork.Failed) Note(stringResource(Res.string.recordings_prepare_failed))
                if (work == RecordWork.GuideUnreadable) Note(stringResource(Res.string.recordings_series_guide_failed))
                val offer = ProgrammeRecordPolicy.offer(p.channel, programme.startMs, programme.endMs, nowMs, port.capabilities, state)
                when (offer) {
                    is RecordOffer.Record -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
                            NuvioSheetActionButton(
                                icon = Icons.Filled.FiberManualRecord,
                                label = stringResource(Res.string.recordings_action_record),
                                background = colors.danger,
                                contentColor = Color.White,
                                onClick = { controller.record(p.channel, programme, description) },
                                modifier = Modifier.weight(1f),
                            )
                            if (remindPlacement == ProgrammeSheetActions.RemindPlacement.BESIDE_RECORD) remind?.invoke(Modifier.weight(1f))
                            if (ProgrammeRecordPolicy.seriesOffer(p.channel, programme.title, port.capabilities, state) == SeriesOffer.Record) {
                                NuvioSheetActionButton(
                                    icon = Icons.Filled.Schedule,
                                    label = stringResource(Res.string.recordings_action_record_series),
                                    background = Color.Transparent,
                                    contentColor = colors.textPrimary,
                                    border = colors.borderSubtle,
                                    onClick = { controller.recordSeries(p.channel, programme, shownProgrammes) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        StopSeriesOffer(ProgrammeRecordPolicy.seriesOffer(p.channel, programme.title, port.capabilities, state), controller)
                        MoreRules(p.channel, programme, shownProgrammes, ProgrammeRecordPolicy.seriesOffer(p.channel, programme.title, port.capabilities, state), controller)
                    }
                    is RecordOffer.Scheduled -> {
                        NuvioSheetActionButton(
                            icon = Icons.Filled.Close,
                            label = stringResource(Res.string.recordings_action_cancel),
                            background = Color.Transparent,
                            contentColor = colors.textPrimary,
                            border = colors.borderSubtle,
                            onClick = { controller.cancel(offer.scheduleId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        StopSeriesOffer(ProgrammeRecordPolicy.seriesOffer(p.channel, programme.title, port.capabilities, state), controller)
                        MoreRules(p.channel, programme, shownProgrammes, ProgrammeRecordPolicy.seriesOffer(p.channel, programme.title, port.capabilities, state), controller)
                    }
                    RecordOffer.AlreadySaved -> {
                        Note(stringResource(Res.string.recordings_already_saved))
                        ViewButton(onViewRecordings)
                    }
                    is RecordOffer.Unavailable -> Note(
                        stringResource(
                            when (offer.reason) {
                                RecordUnavailable.BAD_TIMES -> Res.string.recordings_unavailable_bad_times
                                RecordUnavailable.NEEDS_CATCH_UP -> Res.string.recordings_unavailable_needs_catch_up
                                RecordUnavailable.PROGRAMME_OVER -> Res.string.recordings_unavailable_over
                            },
                        ),
                    )
                }
            }
        }
        if (remindPlacement == ProgrammeSheetActions.RemindPlacement.STANDALONE) {
            remind?.invoke(Modifier.fillMaxWidth())
        }
    }
}

/**
 * DR-42: "Remind me" / "Reminder set" for a programme, the same toggle the guide search uses
 * ([com.nuvio.app.features.notifications.ProgrammeReminders.toggle]). Draws nothing once the programme has started.
 */
@Composable
internal fun ProgrammeRemindButton(
    channel: LiveGuideChannel,
    programme: XtreamProgram,
    nowMs: Long,
    modifier: Modifier = Modifier,
) {
    if (ProgrammeSheetActions.actions(programme.startMs, nowMs, canRecord = false).isEmpty()) return
    val colors = MaterialTheme.nuvio.colors
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val reminders by com.nuvio.app.features.notifications.ProgrammeReminders.reminders.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { com.nuvio.app.features.notifications.ProgrammeReminders.ensureLoaded() }
    val id = com.nuvio.app.features.notifications.ProgrammeReminderPolicy.idOf(channel.contentId, programme.startMs)
    val isSet = reminders.any { it.id == id }
    NuvioSheetActionButton(
        icon = Icons.Filled.Notifications,
        label = stringResource(if (isSet) Res.string.compose_livetv_search_reminder_set else Res.string.compose_livetv_search_remind),
        background = if (isSet) colors.overlaySelected else Color.Transparent,
        contentColor = colors.textPrimary,
        border = colors.borderSubtle,
        onClick = {
            scope.launch {
                com.nuvio.app.features.notifications.ProgrammeReminders.toggle(
                    com.nuvio.app.features.notifications.ProgrammeReminder(
                        channelContentId = channel.contentId, channelName = channel.name,
                        title = programme.title, startMs = programme.startMs, endMs = programme.endMs,
                    ),
                )
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun ConfirmationBlock(c: ScheduleConfirmation, controller: ProgrammeRecordingController, onViewRecordings: () -> Unit) {
    Note(
        when (c.kind) {
            ConfirmationKind.SET ->
                if (c.count > 1) pluralStringResource(Res.plurals.recordings_confirm_series_count, c.count, c.count)
                else stringResource(Res.string.recordings_confirm_set)
            ConfirmationKind.LIVE_SET ->
                if (c.count > 1) pluralStringResource(Res.plurals.recordings_confirm_live_series_count, c.count, c.count)
                else stringResource(Res.string.recordings_confirm_live_set)
            ConfirmationKind.RECORDING_NOW -> stringResource(Res.string.recordings_confirm_recording_now)
            ConfirmationKind.MAY_START_LATE -> stringResource(Res.string.recordings_confirm_late)
            ConfirmationKind.SAVES_ON_NEXT_OPEN -> stringResource(Res.string.recordings_confirm_next_open)
            ConfirmationKind.ALREADY_SCHEDULED -> stringResource(Res.string.recordings_confirm_already)
            ConfirmationKind.CANNOT_RECORD -> stringResource(Res.string.recordings_confirm_cannot)
            ConfirmationKind.SERIES_NOTHING_YET -> stringResource(Res.string.recordings_confirm_series_nothing)
        },
    )
    if (c.spaceTight) Note(stringResource(Res.string.recordings_confirm_space_tight), warn = true)
    if (c.clashTitles.isNotEmpty()) {
        Note(stringResource(Res.string.recordings_confirm_clash, c.clashTitles.joinToString(", ")), warn = true)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8)) {
        if (c.offerExactAlarmSettings) {
            NuvioSheetActionButton(
                icon = Icons.Filled.Schedule,
                label = stringResource(Res.string.recordings_action_allow_exact),
                background = MaterialTheme.nuvio.colors.accent,
                contentColor = MaterialTheme.nuvio.colors.onAccent,
                onClick = { controller.allowExactAlarms() },
                modifier = Modifier.weight(1f),
            )
        }
        ViewButton(onViewRecordings, Modifier.weight(1f))
    }
}

@Composable
private fun ViewButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.nuvio.colors
    NuvioSheetActionButton(
        icon = Icons.Filled.VideoLibrary,
        label = stringResource(Res.string.recordings_action_view),
        background = Color.Transparent,
        contentColor = colors.textPrimary,
        border = colors.borderSubtle,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
private fun Note(text: String, warn: Boolean = false) {
    val colors = MaterialTheme.nuvio.colors
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (warn) colors.danger else colors.textSecondary,
    )
}

/** Where a series rule is already on: the note, and the way to turn it off. */
@Composable
private fun StopSeriesOffer(offer: SeriesOffer, controller: ProgrammeRecordingController) {
    if (offer !is SeriesOffer.Active) return
    val colors = MaterialTheme.nuvio.colors
    Note(stringResource(Res.string.recordings_series_active))
    NuvioSheetActionButton(
        icon = Icons.Filled.Close,
        label = stringResource(Res.string.recordings_action_stop_series),
        background = Color.Transparent,
        contentColor = colors.textPrimary,
        border = colors.borderSubtle,
        onClick = { controller.stopSeries(offer.ruleId) },
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * "More ways to record", folded by default so the sheet keeps Record first: new episodes only (when the series is not
 * on yet), this time slot every day / weekday / week, and anything with this title on this channel or any channel.
 */
@Composable
private fun MoreRules(
    channel: RecordingChannel,
    programme: XtreamProgram,
    shown: List<XtreamProgram>,
    series: SeriesOffer,
    controller: ProgrammeRecordingController,
) {
    if (!controller.rulesAvailable) return
    val colors = MaterialTheme.nuvio.colors
    var open by rememberSaveable(programme.startMs) { mutableStateOf(false) }
    @Composable
    fun Choice(label: String, onClick: () -> Unit) = NuvioSheetActionButton(
        icon = Icons.Filled.Schedule,
        label = label,
        background = Color.Transparent,
        contentColor = colors.textPrimary,
        border = colors.borderSubtle,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    )
    if (!open) {
        NuvioActionLabel(
            text = stringResource(Res.string.recordings_action_more_rules),
            modifier = Modifier.padding(vertical = NuvioTokens.Space.s8),
            onClick = { open = true },
        )
        return
    }
    val time = liveClockLabel(programme.startMs)
    val weekday = remember(channel.key, programme.startMs) {
        RecordingRuleFactory.repeating(channel, programme.title, programme.startMs, programme.endMs, RepeatCadence.WEEKLY).weekday
    }
    if (series == SeriesOffer.Record) {
        Choice(stringResource(Res.string.recordings_action_series_new_only)) { controller.recordSeries(channel, programme, shown, onlyNew = true) }
    }
    Choice(stringResource(Res.string.recordings_action_repeat_daily, time)) { controller.recordSlot(channel, programme, RepeatCadence.DAILY) }
    Choice(stringResource(Res.string.recordings_action_repeat_weekdays, time)) { controller.recordSlot(channel, programme, RepeatCadence.WEEKDAYS) }
    Choice(stringResource(Res.string.recordings_action_repeat_weekly, stringResource(WEEKDAY_LABELS[weekday.coerceIn(0, 6)]), time)) {
        controller.recordSlot(channel, programme, RepeatCadence.WEEKLY)
    }
    Choice(stringResource(Res.string.recordings_action_keyword_channel)) { controller.recordKeyword(programme, channel) }
    Choice(stringResource(Res.string.recordings_action_keyword_any)) { controller.recordKeyword(programme, null) }
}

private val WEEKDAY_LABELS = listOf(
    Res.string.recordings_weekday_0, Res.string.recordings_weekday_1, Res.string.recordings_weekday_2,
    Res.string.recordings_weekday_3, Res.string.recordings_weekday_4, Res.string.recordings_weekday_5,
    Res.string.recordings_weekday_6,
)

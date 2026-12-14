package com.nuvio.app.features.recordings.internal.ui

import androidx.compose.runtime.Composable
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.features.livetv.liveClockLabel
import com.nuvio.app.features.livetv.liveDayLabel
import com.nuvio.app.features.recordings.api.RecordingProblem
import com.nuvio.app.features.recordings.api.RecordingRow
import com.nuvio.app.features.recordings.api.RecordingStatus
import com.nuvio.app.features.recordings.api.RepeatCadence
import com.nuvio.app.features.recordings.api.RuleEvaluation
import com.nuvio.app.features.recordings.api.RuleKind
import com.nuvio.app.features.recordings.api.RuleRow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.recordings_rule_new_only
import nuvio.composeapp.generated.resources.recordings_rule_series
import nuvio.composeapp.generated.resources.recordings_rule_keyword
import nuvio.composeapp.generated.resources.recordings_rule_weekdays
import nuvio.composeapp.generated.resources.recordings_rule_weekly
import nuvio.composeapp.generated.resources.recordings_rule_daily
import nuvio.composeapp.generated.resources.recordings_rule_any_channel
import nuvio.composeapp.generated.resources.recordings_rule_channels_more
import nuvio.composeapp.generated.resources.recordings_rule_guide_unreadable
import nuvio.composeapp.generated.resources.recordings_rule_upcoming
import nuvio.composeapp.generated.resources.recordings_rule_nothing_yet
import nuvio.composeapp.generated.resources.recordings_weekday_0
import nuvio.composeapp.generated.resources.recordings_weekday_1
import nuvio.composeapp.generated.resources.recordings_weekday_2
import nuvio.composeapp.generated.resources.recordings_weekday_3
import nuvio.composeapp.generated.resources.recordings_weekday_4
import nuvio.composeapp.generated.resources.recordings_weekday_5
import nuvio.composeapp.generated.resources.recordings_weekday_6
import nuvio.composeapp.generated.resources.recordings_problem_background_refused
import nuvio.composeapp.generated.resources.recordings_problem_cancelled
import nuvio.composeapp.generated.resources.recordings_problem_live_pending
import nuvio.composeapp.generated.resources.recordings_problem_missed
import nuvio.composeapp.generated.resources.recordings_problem_network
import nuvio.composeapp.generated.resources.recordings_problem_no_catch_up
import nuvio.composeapp.generated.resources.recordings_problem_no_space
import nuvio.composeapp.generated.resources.recordings_problem_no_space_cut_short
import nuvio.composeapp.generated.resources.recordings_problem_no_space_known
import nuvio.composeapp.generated.resources.recordings_problem_provider_refused
import nuvio.composeapp.generated.resources.recordings_problem_stalled
import nuvio.composeapp.generated.resources.recordings_problem_time_limit
import nuvio.composeapp.generated.resources.recordings_problem_unknown
import nuvio.composeapp.generated.resources.recordings_problem_unsupported_format
import nuvio.composeapp.generated.resources.recordings_status_cancelled
import nuvio.composeapp.generated.resources.recordings_status_done
import nuvio.composeapp.generated.resources.recordings_status_done_partial
import nuvio.composeapp.generated.resources.recordings_status_done_stopped
import nuvio.composeapp.generated.resources.recordings_status_failed
import nuvio.composeapp.generated.resources.recordings_status_recording
import nuvio.composeapp.generated.resources.recordings_status_retrying
import nuvio.composeapp.generated.resources.recordings_status_scheduled
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The plain-words explanation of why a recording did not happen. Exhaustive: a new problem fails the build here. */
internal fun recordingProblemRes(problem: RecordingProblem?): StringResource = when (problem) {
    RecordingProblem.NO_SPACE -> Res.string.recordings_problem_no_space
    RecordingProblem.NO_CATCH_UP -> Res.string.recordings_problem_no_catch_up
    RecordingProblem.PROVIDER_REFUSED -> Res.string.recordings_problem_provider_refused
    RecordingProblem.NETWORK -> Res.string.recordings_problem_network
    RecordingProblem.STALLED -> Res.string.recordings_problem_stalled
    RecordingProblem.MISSED -> Res.string.recordings_problem_missed
    RecordingProblem.CANCELLED_BY_USER -> Res.string.recordings_problem_cancelled
    RecordingProblem.UNSUPPORTED_FORMAT -> Res.string.recordings_problem_unsupported_format
    RecordingProblem.LIVE_CAPTURE_PENDING -> Res.string.recordings_problem_live_pending
    RecordingProblem.BACKGROUND_REFUSED -> Res.string.recordings_problem_background_refused
    RecordingProblem.TIME_LIMIT -> Res.string.recordings_problem_time_limit
    RecordingProblem.UNKNOWN, null -> Res.string.recordings_problem_unknown
}

/** Which sentence explains a row's problem. Pure, so the choice is tested without a screen. */
internal enum class ProblemTextKind { CUT_SHORT, NO_SPACE_KNOWN, GENERIC }

internal fun problemTextKind(status: RecordingStatus, problem: RecordingProblem?, needBytes: Long?, freeBytes: Long?): ProblemTextKind = when {
    problem == RecordingProblem.NO_SPACE && status == RecordingStatus.DONE -> ProblemTextKind.CUT_SHORT
    problem == RecordingProblem.NO_SPACE && needBytes != null && freeBytes != null -> ProblemTextKind.NO_SPACE_KNOWN
    else -> ProblemTextKind.GENERIC
}

/** Which line a DONE row shows. Pure. */
internal enum class DoneLineKind { SAVED, CUT_SHORT, STOPPED }

internal fun doneLineKind(problem: RecordingProblem?, stoppedByUser: Boolean): DoneLineKind =
    when {
        problem != null -> DoneLineKind.CUT_SHORT
        stoppedByUser -> DoneLineKind.STOPPED
        else -> DoneLineKind.SAVED
    }

/** A Failed or Cancelled row, or a Done row that was cut short, explains itself in full on the row and in the sheet. */
internal fun showsProblem(row: RecordingRow): Boolean =
    row.status == RecordingStatus.FAILED || row.status == RecordingStatus.CANCELLED ||
        (row.status == RecordingStatus.DONE && row.problem != null)

/** The full plain-words reason, with the need/free numbers when the size was known. */
@Composable
internal fun recordingProblemText(row: RecordingRow): String =
    when (problemTextKind(row.status, row.problem, row.problemNeedBytes, row.problemFreeBytes)) {
        ProblemTextKind.CUT_SHORT -> stringResource(Res.string.recordings_problem_no_space_cut_short)
        ProblemTextKind.NO_SPACE_KNOWN -> stringResource(
            Res.string.recordings_problem_no_space_known,
            formatRecordingBytes(row.problemNeedBytes ?: 0L), formatRecordingBytes(row.problemFreeBytes ?: 0L),
        )
        ProblemTextKind.GENERIC -> stringResource(recordingProblemRes(row.problem))
    }

/** "News · S01E02", or just the title. */
internal fun recordingHeadline(row: RecordingRow): String =
    if (row.episode.isNullOrBlank()) row.title else "${row.title} · ${row.episode}"

/** "Channel · Today 21:00–22:00". */
internal fun recordingWhen(row: RecordingRow): String =
    "${row.channelName} · ${liveDayLabel(row.programmeStartMs)} ${liveClockLabel(row.programmeStartMs)}–${liveClockLabel(row.programmeEndMs)}"

@Composable
internal fun recordingStatusLine(row: RecordingRow): String = when (row.status) {
    RecordingStatus.SCHEDULED ->
        stringResource(if (row.retryPending) Res.string.recordings_status_retrying else Res.string.recordings_status_scheduled)
    RecordingStatus.RECORDING -> stringResource(Res.string.recordings_status_recording, formatRecordingBytes(row.sizeBytes))
    // A DONE row that carries a problem was cut short (storage filled up, the stream was lost): say so.
    RecordingStatus.DONE -> stringResource(
        when (doneLineKind(row.problem, row.stoppedByUser)) {
            DoneLineKind.CUT_SHORT -> Res.string.recordings_status_done_partial
            DoneLineKind.STOPPED -> Res.string.recordings_status_done_stopped
            DoneLineKind.SAVED -> Res.string.recordings_status_done
        },
        formatRecordingBytes(row.sizeBytes),
    )
    RecordingStatus.FAILED -> stringResource(Res.string.recordings_status_failed)
    RecordingStatus.CANCELLED -> stringResource(Res.string.recordings_status_cancelled)
}

internal fun formatRecordingBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    val value = bytes.toDouble()
    return when {
        value >= gib -> "${((value / gib) * 10.0).toInt() / 10.0} ${localizedByteUnit("GB")}"
        value >= mib -> "${((value / mib) * 10.0).toInt() / 10.0} ${localizedByteUnit("MB")}"
        value >= kib -> "${((value / kib) * 10.0).toInt() / 10.0} ${localizedByteUnit("KB")}"
        else -> "$bytes ${localizedByteUnit("B")}"
    }
}

private val WEEKDAYS = listOf(
    Res.string.recordings_weekday_0, Res.string.recordings_weekday_1, Res.string.recordings_weekday_2,
    Res.string.recordings_weekday_3, Res.string.recordings_weekday_4, Res.string.recordings_weekday_5,
    Res.string.recordings_weekday_6,
)

/** What a rule records, in words: "Weekdays at 21:00", "Titles with “news”", "New episodes only". */
@Composable
internal fun ruleWhatLine(rule: RuleRow): String = when (rule.kind) {
    RuleKind.SERIES -> stringResource(if (rule.onlyNew) Res.string.recordings_rule_new_only else Res.string.recordings_rule_series)
    RuleKind.KEYWORD -> stringResource(Res.string.recordings_rule_keyword, rule.title)
    RuleKind.REPEATING -> {
        val time = rule.slotAtMs?.let(::liveClockLabel).orEmpty()
        when (rule.cadence) {
            RepeatCadence.WEEKDAYS -> stringResource(Res.string.recordings_rule_weekdays, time)
            RepeatCadence.WEEKLY -> stringResource(Res.string.recordings_rule_weekly, stringResource(WEEKDAYS[rule.weekday.coerceIn(0, 6)]), time)
            RepeatCadence.DAILY, null -> stringResource(Res.string.recordings_rule_daily, time)
        }
    }
}

/** Where it records: the channel, "Any channel", or "BBC One and 2 more". */
@Composable
internal fun ruleWhereLine(rule: RuleRow): String = when {
    rule.channelName == null -> stringResource(Res.string.recordings_rule_any_channel)
    rule.channelCount > 1 -> stringResource(Res.string.recordings_rule_channels_more, rule.channelName, rule.channelCount - 1)
    else -> rule.channelName
}

/** How the rule stands: a guide that could not be read is said as such, never "nothing found". */
@Composable
internal fun ruleStatusLine(rule: RuleRow): String = when {
    rule.evaluation == RuleEvaluation.GuideUnreadable -> stringResource(Res.string.recordings_rule_guide_unreadable)
    rule.upcoming > 0 -> pluralStringResource(Res.plurals.recordings_rule_upcoming, rule.upcoming, rule.upcoming)
    else -> stringResource(Res.string.recordings_rule_nothing_yet)
}

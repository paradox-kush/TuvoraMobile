@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.recordings.internal

import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * [RuleCalendar] over kotlinx-datetime. [zone] is read on every call, so a rule set at "21:00" follows the device
 * when it changes time zone or DST, as a wall-clock slot should.
 */
class KotlinxRuleCalendar(private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() }) : RuleCalendar {
    override fun localEpochDay(epochMs: Long): Long =
        Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone()).date.toEpochDays().toLong()

    override fun localMinuteOfDay(epochMs: Long): Int =
        Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone()).let { it.hour * 60 + it.minute }

    override fun instantOf(epochDay: Long, minuteOfDay: Int): Long {
        val date = LocalDate.fromEpochDays(epochDay)
        val time = LocalTime(minuteOfDay / 60, minuteOfDay % 60)
        return LocalDateTime(date, time).toInstant(zone()).toEpochMilliseconds()
    }
}

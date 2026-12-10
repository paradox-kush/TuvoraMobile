@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.notifications

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

class DayOneViewingLogTest {
    private val london = TimeZone.of("Europe/London")
    private val dayOne = LocalDate(2026, 12, 9)
    private val dayTwo = LocalDate(2026, 12, 10)

    private fun ms(date: LocalDate, hour: Int, minute: Int = 0): Long =
        LocalDateTime(date.year, date.monthNumber, date.dayOfMonth, hour, minute).toInstant(london).toEpochMilliseconds()

    private val fresh = DayOneViewingLog.begin(null, ms(dayOne, 19, 30), existingInstall = false)

    @Test
    fun `an install with user data is never eligible and a stored state is kept`() {
        val existing = DayOneViewingLog.begin(null, ms(dayOne, 19), existingInstall = true)
        assertFalse(existing.isNewInstall)
        assertTrue(existing.done)
        assertEquals(fresh, DayOneViewingLog.begin(fresh, ms(dayTwo, 9), existingInstall = true))
    }

    @Test
    fun `a zap closes the previous channel and totals add up`() {
        var s = DayOneViewingLog.started(fresh, "sky", "Sky", ms(dayOne, 19, 40), london)
        s = DayOneViewingLog.started(s, "bbc", "BBC", ms(dayOne, 20, 10), london)
        s = DayOneViewingLog.started(s, "sky", "Sky", ms(dayOne, 20, 15), london)
        s = DayOneViewingLog.stopped(s, ms(dayOne, 20, 45), london)
        assertEquals(60 * 60_000L, s.channels.first { it.id == "sky" }.watchedMs)
        assertEquals(5 * 60_000L, s.channels.first { it.id == "bbc" }.watchedMs)
        assertEquals("sky", s.channels.first().id)
        assertEquals(19 * 60 + 40, s.startMinute)
        assertNull(s.openId)
    }

    @Test
    fun `only day one counts and nothing is recorded after it`() {
        var s = DayOneViewingLog.started(fresh, "sky", "Sky", ms(dayOne, 23, 30), london)
        s = DayOneViewingLog.stopped(s, ms(dayTwo, 1, 0), london)
        assertEquals(30 * 60_000L, s.liveWatchedMs)

        val later = DayOneViewingLog.started(s, "bbc", "BBC", ms(dayTwo, 20, 0), london)
        assertNull(later.openId)
        assertEquals(s.channels, later.channels)
    }

    @Test
    fun `an old install records nothing`() {
        val existing = DayOneViewingLog.begin(null, ms(dayOne, 19), existingInstall = true)
        val s = DayOneViewingLog.started(existing, "sky", "Sky", ms(dayOne, 19, 40), london)
        assertNull(s.openId)
        assertTrue(s.channels.isEmpty())
    }

    @Test
    fun `a channel only counts while its picture is moving`() {
        // Device pass 12-09: a channel stuck on "Reconnecting" for over a minute counted as watched and the card asked.
        assertNull(DayOneViewingLog.countedChannel(setOf("sky"), picturePlaying = false))
        assertEquals("sky", DayOneViewingLog.countedChannel(setOf("sky"), picturePlaying = true))
        assertNull(DayOneViewingLog.countedChannel(emptySet(), picturePlaying = true))
        assertEquals("a", DayOneViewingLog.countedChannel(setOf("b", "a"), picturePlaying = true))
    }

    @Test
    fun `finishing drops the history for good`() {
        var s = DayOneViewingLog.started(fresh, "sky", "Sky", ms(dayOne, 19, 40), london)
        s = DayOneViewingLog.finished(DayOneViewingLog.stopped(s, ms(dayOne, 20), london))
        assertTrue(s.done)
        assertTrue(s.channels.isEmpty())
    }
}

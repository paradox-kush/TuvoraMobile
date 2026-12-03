package com.nuvio.app.features.notifications

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProgrammeReminderPolicyTest {
    private val min = 60_000L
    private val now = 1_800_000_000_000L
    private fun r(startMs: Long, channel: String = "live:1", title: String = "News") =
        ProgrammeReminder(channel, "Channel", title, startMs, startMs + 60 * min)

    private val noQuiet = QuietHours(enabled = false)
    private val atNoon: (Long) -> Int = { 12 * 60 }

    @Test
    fun `toggle adds a future airing and removes it again`() {
        val one = ProgrammeReminderPolicy.toggle(emptyList(), r(now + 60 * min), now)
        assertEquals(1, one.size)
        assertEquals(emptyList(), ProgrammeReminderPolicy.toggle(one, r(now + 60 * min), now))
    }

    @Test
    fun `an airing that already started cannot get a reminder`() {
        assertEquals(emptyList(), ProgrammeReminderPolicy.toggle(emptyList(), r(now - min), now))
    }

    @Test
    fun `it fires five minutes before the start`() {
        assertEquals(now + 55 * min, ProgrammeReminderPolicy.fireAtMs(now + 60 * min, now))
    }

    @Test
    fun `set inside the lead time it fires at the start and inside the last half minute not at all`() {
        assertEquals(now + 3 * min, ProgrammeReminderPolicy.fireAtMs(now + 3 * min, now))
        assertNull(ProgrammeReminderPolicy.fireAtMs(now + 10_000L, now))
    }

    @Test
    fun `pause everything schedules nothing`() {
        val plan = ProgrammeReminderPolicy.plan(listOf(r(now + 60 * min)), now, allPaused = true, quietHours = noQuiet, minuteOfDayAt = atNoon)
        assertEquals(emptyList(), plan)
    }

    @Test
    fun `quiet hours make a reminder silent but never move it`() {
        val quiet = QuietHours(enabled = true, startMinute = 22 * 60, endMinute = 8 * 60)
        val plan = ProgrammeReminderPolicy.plan(listOf(r(now + 60 * min)), now, allPaused = false, quietHours = quiet, minuteOfDayAt = { 23 * 60 })
        assertEquals(now + 55 * min, plan.single().fireAtMs)
        assertTrue(plan.single().silent)
        val day = ProgrammeReminderPolicy.plan(listOf(r(now + 60 * min)), now, allPaused = false, quietHours = quiet, minuteOfDayAt = atNoon)
        assertEquals(false, day.single().silent)
    }

    @Test
    fun `only the soonest reminders go to the OS`() {
        val many = (1..40).map { r(now + it * 60 * min, channel = "live:$it") }
        val plan = ProgrammeReminderPolicy.plan(many.reversed(), now, allPaused = false, quietHours = noQuiet, minuteOfDayAt = atNoon)
        assertEquals(ProgrammeReminderPolicy.MAX_SCHEDULED, plan.size)
        assertEquals(now + 55 * min, plan.first().fireAtMs)
        assertEquals(plan.map { it.fireAtMs }.sorted(), plan.map { it.fireAtMs })
    }

    @Test
    fun `prune drops reminders past their grace and keeps the order by start`() {
        val list = listOf(r(now + 30 * min), r(now - 10 * min), r(now - min))
        assertEquals(listOf(now - min, now + 30 * min), ProgrammeReminderPolicy.prune(list, now).map { it.startMs })
    }

    @Test
    fun `the in-app card shows from the lead time until the grace after the start`() {
        val list = listOf(r(now + 4 * min), r(now + 30 * min), r(now - min, channel = "live:2"))
        assertEquals(listOf(now - min, now + 4 * min), ProgrammeReminderPolicy.due(list, now).map { it.startMs })
        val closed = setOf(ProgrammeReminderPolicy.idOf("live:2", now - min))
        assertEquals(listOf(now + 4 * min), ProgrammeReminderPolicy.due(list, now, closed).map { it.startMs })
    }

    @Test
    fun `the host sleeps until the next card change and not at all with nothing pending`() {
        assertEquals(now + 25 * min, ProgrammeReminderPolicy.nextDueAtMs(listOf(r(now + 30 * min)), now))
        assertEquals(now + 6 * min, ProgrammeReminderPolicy.nextDueAtMs(listOf(r(now + 4 * min)), now))
        assertNull(ProgrammeReminderPolicy.nextDueAtMs(emptyList(), now))
    }

    @Test
    fun `minutes until rounds up and never says zero`() {
        assertEquals(3, ProgrammeReminderPolicy.minutesUntil(r(now + 2 * min + 1), now))
        assertEquals(1, ProgrammeReminderPolicy.minutesUntil(r(now), now))
    }
}

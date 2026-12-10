@file:OptIn(ExperimentalTime::class)

package com.nuvio.app.features.notifications

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

class DayTwoNudgePolicyTest {
    private val london = TimeZone.of("Europe/London")

    // Installed Wednesday 2026-12-09 at 19:30 London; watched from 19:40. Day two is Thursday 12-10.
    private val dayOne = LocalDate(2026, 12, 9)
    private val dayTwo = LocalDate(2026, 12, 10)
    private val installedAt = at(dayOne, 19, 30)
    private val nowDayOneLate = at(dayOne, 22, 0)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant =
        LocalDateTime(date.year, date.monthNumber, date.dayOfMonth, hour, minute).toInstant(london)

    private fun ms(date: LocalDate, hour: Int, minute: Int = 0) = at(date, hour, minute).toEpochMilliseconds()

    private val sky = DayOneChannel("ch-sky", "Sky Sports Main Event", watchedMs = 40 * 60_000L)
    private val bbc = DayOneChannel("ch-bbc", "BBC One", watchedMs = 5 * 60_000L)

    private fun airing(ch: String, title: String, date: LocalDate, h: Int, m: Int = 0, lengthMin: Int = 60) =
        GuideAiring(ch, title, ms(date, h, m), ms(date, h, m) + lengthMin * 60_000L)

    private fun input(
        now: Instant = nowDayOneLate,
        firstLaunchAt: Instant? = installedAt,
        enabled: Boolean = true,
        allPaused: Boolean = false,
        permissionGranted: Boolean = true,
        alreadySent: Boolean = false,
        channels: List<DayOneChannel> = listOf(sky, bbc),
        startMinute: Int? = 19 * 60 + 40,
        airings: List<GuideAiring> = listOf(airing("ch-sky", "Arsenal v Spurs", dayTwo, 20, 0)),
        quiet: QuietHours = QuietHours(),
        opened: Set<LocalDate> = setOf(dayOne),
        otherAlerts: Set<LocalDate> = emptySet(),
    ) = DayTwoInput(
        now = now, zone = london, firstLaunchAt = firstLaunchAt, enabled = enabled, allPaused = allPaused,
        permissionGranted = permissionGranted, alreadySent = alreadySent, dayOneChannels = channels,
        dayOneStartMinute = startMinute, airings = airings, quietHours = quiet, openedDates = opened,
        otherAlertDates = otherAlerts,
    )

    @Test
    fun `names a real programme on the most watched channel fifteen minutes before it starts`() {
        val plan = assertNotNull(DayTwoNudgePolicy.plan(input()))
        assertEquals("Arsenal v Spurs", plan.airing.title)
        assertEquals("Sky Sports Main Event", plan.channel.channelName)
        assertEquals(at(dayTwo, 19, 45), plan.fireAt)
        assertEquals(dayTwo, plan.fireDate)
    }

    @Test
    fun `an old install never gets one`() {
        assertNull(DayTwoNudgePolicy.plan(input(firstLaunchAt = null)))
    }

    @Test
    fun `sent at most once`() {
        assertNull(DayTwoNudgePolicy.plan(input(alreadySent = true)))
    }

    @Test
    fun `the switch and pause everything and a missing permission each stop it`() {
        assertNull(DayTwoNudgePolicy.plan(input(enabled = false)), "switch off")
        assertNull(DayTwoNudgePolicy.plan(input(allPaused = true)), "paused")
        assertNull(DayTwoNudgePolicy.plan(input(permissionGranted = false)), "no permission")
    }

    @Test
    fun `nothing watched or no guide entry means nothing is sent`() {
        assertNull(DayTwoNudgePolicy.plan(input(startMinute = null)), "never watched")
        assertNull(DayTwoNudgePolicy.plan(input(channels = emptyList())), "no channels")
        assertNull(DayTwoNudgePolicy.plan(input(airings = emptyList())), "no guide")
        assertNull(
            DayTwoNudgePolicy.plan(input(airings = listOf(airing("ch-sky", " ", dayTwo, 20)))),
            "blank title is not a real programme",
        )
    }

    @Test
    fun `a channel watched under a minute does not count`() {
        val zap = DayOneChannel("ch-zap", "Zapped", watchedMs = 20_000L)
        val result = DayTwoNudgePolicy.plan(
            input(channels = listOf(zap), airings = listOf(airing("ch-zap", "Film", dayTwo, 20))),
        )
        assertNull(result)
    }

    @Test
    fun `only programmes on day two near the day one viewing time`() {
        val tooEarly = airing("ch-sky", "Breakfast", dayTwo, 8)
        val tooLate = airing("ch-sky", "Late show", dayTwo, 23, 30)
        val dayThree = airing("ch-sky", "Friday match", LocalDate(2026, 12, 11), 20)
        assertNull(DayTwoNudgePolicy.plan(input(airings = listOf(tooEarly, tooLate, dayThree))))
    }

    @Test
    fun `picks the programme closest to the day one time on the top channel`() {
        val near = airing("ch-sky", "Near", dayTwo, 19, 30)
        val far = airing("ch-sky", "Far", dayTwo, 21, 30)
        val plan = assertNotNull(DayTwoNudgePolicy.plan(input(airings = listOf(far, near))))
        assertEquals("Near", plan.airing.title)
    }

    @Test
    fun `falls back to the next channel when the top one has nothing fitting`() {
        val plan = assertNotNull(
            DayTwoNudgePolicy.plan(input(airings = listOf(airing("ch-bbc", "The News", dayTwo, 20)))),
        )
        assertEquals("BBC One", plan.channel.channelName)
    }

    @Test
    fun `a heads-up inside quiet hours is skipped not delayed`() {
        val lateViewer = input(
            startMinute = 21 * 60 + 50,
            airings = listOf(airing("ch-sky", "Late match", dayTwo, 22, 30)),
        )
        assertNull(DayTwoNudgePolicy.plan(lateViewer))
    }

    @Test
    fun `never on a day the app was opened or another alert goes out`() {
        assertNull(DayTwoNudgePolicy.plan(input(opened = setOf(dayOne, dayTwo))), "opened on day two")
        assertNull(DayTwoNudgePolicy.plan(input(otherAlerts = setOf(dayTwo))), "another alert that day")
    }

    @Test
    fun `close to the start it fires now and never after the start`() {
        val nowAlmost = at(dayTwo, 19, 55)
        val plan = assertNotNull(DayTwoNudgePolicy.plan(input(now = nowAlmost, opened = setOf(dayOne))))
        assertTrue(plan.fireAt > nowAlmost)
        assertTrue(plan.fireAt.toEpochMilliseconds() <= plan.airing.startMs)

        val afterStart = at(dayTwo, 20, 5)
        assertNull(DayTwoNudgePolicy.plan(input(now = afterStart, opened = setOf(dayOne))))
    }

    @Test
    fun `expired once day two is over`() {
        assertFalse(DayTwoNudgePolicy.isExpired(at(dayTwo, 23, 59), london, installedAt))
        assertTrue(DayTwoNudgePolicy.isExpired(at(LocalDate(2026, 12, 11), 0, 1), london, installedAt))
        assertTrue(DayTwoNudgePolicy.isExpired(nowDayOneLate, london, null))
    }

    // The prompt after the first watch.

    private fun ask(
        isNewInstall: Boolean = true,
        today: LocalDate = dayOne,
        watchedMs: Long = 5 * 60_000L,
        alreadyAsked: Boolean = false,
        granted: Boolean = false,
        canRequest: Boolean = true,
        switchOn: Boolean = true,
        paused: Boolean = false,
    ) = DayTwoPromptPolicy.shouldAsk(
        isNewInstall = isNewInstall, firstLaunchDate = dayOne, today = today, liveWatchedMs = watchedMs,
        alreadyAsked = alreadyAsked, permissionGranted = granted, permissionCanBeRequested = canRequest,
        switchOn = switchOn, allPaused = paused,
    )

    @Test
    fun `asks a new install after a real live watch`() {
        assertTrue(ask())
        assertTrue(ask(today = dayTwo), "still day two")
    }

    @Test
    fun `asks once and only when a yes could do something`() {
        assertFalse(ask(alreadyAsked = true), "already asked")
        assertFalse(ask(granted = true), "already granted")
        assertFalse(ask(canRequest = false), "OS will not ask again")
        assertFalse(ask(switchOn = false), "switched off")
        assertFalse(ask(paused = true), "paused")
        assertFalse(ask(isNewInstall = false), "old install")
        assertFalse(ask(watchedMs = 10_000L), "barely watched")
        assertFalse(ask(today = LocalDate(2026, 12, 11)), "past day two")
    }
}

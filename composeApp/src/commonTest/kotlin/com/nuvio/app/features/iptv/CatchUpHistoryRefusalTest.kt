package com.nuvio.app.features.iptv

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regression: a panel that refuses `get_simple_data_table` (here: answers an error object, the
 * EpgTableMissingListingsException case behind ~38 devices' IllegalStateException) was asked again for EVERY newly
 * focused channel, because a failure stamps nothing. After three refusals the playlist is held for a cooldown:
 * Failed, with no request.
 */
class CatchUpHistoryRefusalTest {
    private var requests = 0
    private var now = 5_000_000L

    private inner class RefusingPanel : IptvTransport {
        override suspend fun getText(url: String, dnsProvider: String?): String = throw IllegalStateException("HTTP 503")
        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            if ("get_simple_data_table" in url) requests++
            onLine("""{"user_info":{"auth":0}}""")
        }
    }

    private fun account(id: String) = XtreamAccount(
        id = id, name = "P", baseUrl = "http://refusal-$id.test", username = "u", password = "p",
    )

    @BeforeTest
    fun setUp() {
        BoundedLoad.resetReportsForTests()
        CatchUpEpgRepository.refusals = GuideHistoryRefusalPolicy(clock = { now })
        IptvTransport.current = RefusingPanel()
    }

    @AfterTest
    fun tearDown() {
        IptvTransport.current = IptvTransport.Platform
        CatchUpEpgRepository.refusals = GuideHistoryRefusalPolicy(clock = { com.nuvio.app.features.trakt.TraktPlatformClock.nowEpochMs() })
    }

    @Test
    fun `a refusing panel is not asked again for the next focused channel`(): Unit = runBlocking {
        val acc = account("burst")
        for (channel in 1..3) {
            assertEquals(LoadStatus.Failed(timedOut = false), CatchUpEpgRepository.ensureHistory(acc, channel))
        }
        assertEquals(3, requests, "each of the first three channels asks")

        val held = CatchUpEpgRepository.ensureHistory(acc, 4)

        assertEquals(LoadStatus.Failed(timedOut = false), held, "a held fetch is Failed - never Idle or Empty")
        assertEquals(3, requests, "the fourth channel must not ask a panel that refused three times in a row")
    }

    @Test
    fun `the viewer's retry asks through the cooldown`(): Unit = runBlocking {
        val acc = account("retry")
        for (channel in 1..3) CatchUpEpgRepository.ensureHistory(acc, channel)

        CatchUpEpgRepository.ensureHistory(acc, 4, userRetry = true)

        assertEquals(4, requests, "Retry is the viewer's call and goes to the panel")
    }

    @Test
    fun `the playlist is asked again once the cooldown runs out`(): Unit = runBlocking {
        val acc = account("expiry")
        for (channel in 1..3) CatchUpEpgRepository.ensureHistory(acc, channel)
        now += GuideHistoryRefusalPolicy.COOLDOWN_MS

        CatchUpEpgRepository.ensureHistory(acc, 4)

        assertEquals(4, requests, "after ten minutes the panel gets another chance")
    }

    @Test
    fun `forget clears the playlist's refusals`(): Unit = runBlocking {
        val acc = account("forget")
        for (channel in 1..3) CatchUpEpgRepository.ensureHistory(acc, channel)

        CatchUpEpgRepository.forget(acc.id)
        CatchUpEpgRepository.ensureHistory(acc, 4)

        assertEquals(4, requests, "a playlist whose options changed starts clean")
    }

    @Test
    fun `another playlist is not held by this one's refusals`(): Unit = runBlocking {
        for (channel in 1..3) CatchUpEpgRepository.ensureHistory(account("held"), channel)

        CatchUpEpgRepository.ensureHistory(account("other"), 1)

        assertEquals(4, requests, "refusals are per playlist")
    }
}

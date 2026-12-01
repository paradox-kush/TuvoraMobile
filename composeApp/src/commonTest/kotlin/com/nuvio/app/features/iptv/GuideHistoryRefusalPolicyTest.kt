package com.nuvio.app.features.iptv

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A panel refusing `get_simple_data_table` was re-asked for every newly focused channel (PostHog: 10 `guide_history`
 * failures in ~4 s from one device). The refusal is remembered per playlist so the guide stops asking for a while.
 */
class GuideHistoryRefusalPolicyTest {
    private var now = 1_000_000L
    private val policy = GuideHistoryRefusalPolicy(clock = { now })

    private fun fail(playlist: String, times: Int) = repeat(times) { policy.recordFailure(playlist) }

    @Test
    fun `three consecutive failures stop the next fetch`() {
        fail("p", 2)
        assertTrue(policy.admit("p"), "two failures are not yet a refusal")
        policy.recordFailure("p")
        assertFalse(policy.admit("p"), "the third failure in a row opens the cooldown")
    }

    @Test
    fun `a success resets the count`() {
        fail("p", 2)
        policy.recordSuccess("p")
        fail("p", 2)
        assertTrue(policy.admit("p"), "failures before a success do not count toward the next run")
    }

    @Test
    fun `a success closes an open cooldown`() {
        fail("p", 3)
        policy.recordSuccess("p")
        assertTrue(policy.admit("p"), "a panel that answered is asked again")
    }

    @Test
    fun `the cooldown expires after ten minutes`() {
        fail("p", 3)
        now += GuideHistoryRefusalPolicy.COOLDOWN_MS - 1
        assertFalse(policy.admit("p"), "still inside the cooldown")
        now += 1
        assertTrue(policy.admit("p"), "the cooldown has run out")
    }

    @Test
    fun `a failure after the cooldown re-opens it at once`() {
        fail("p", 3)
        now += GuideHistoryRefusalPolicy.COOLDOWN_MS
        assertTrue(policy.admit("p"))
        policy.recordFailure("p")
        assertFalse(policy.admit("p"), "a panel still refusing goes straight back into the cooldown")
        now += GuideHistoryRefusalPolicy.COOLDOWN_MS - 1
        assertFalse(policy.admit("p"), "the new cooldown runs from the latest failure")
    }

    @Test
    fun `the viewer's retry asks through an open cooldown`() {
        fail("p", 3)
        assertTrue(policy.admit("p", userRetry = true), "Retry is the viewer's own choice")
        assertFalse(policy.admit("p"), "the bypass is one ask - automatic asks stay held")
    }

    @Test
    fun `a failed retry re-opens the cooldown from that moment`() {
        fail("p", 3)
        now += 5 * 60_000L
        assertTrue(policy.admit("p", userRetry = true))
        policy.recordFailure("p")
        now += GuideHistoryRefusalPolicy.COOLDOWN_MS - 1
        assertFalse(policy.admit("p"), "the cooldown restarted at the retry's failure")
    }

    @Test
    fun `refusals are remembered per playlist`() {
        fail("refusing", 3)
        assertFalse(policy.admit("refusing"))
        assertTrue(policy.admit("healthy"), "another playlist's panel is not held by this one's refusals")
        fail("healthy", 2)
        policy.recordSuccess("refusing")
        policy.recordFailure("healthy")
        assertFalse(policy.admit("healthy"), "each playlist counts its own run")
    }

    @Test
    fun `forget drops a playlist's refusals`() {
        fail("p", 3)
        policy.forget("p")
        assertTrue(policy.admit("p"), "a playlist whose options changed starts clean")
    }
}

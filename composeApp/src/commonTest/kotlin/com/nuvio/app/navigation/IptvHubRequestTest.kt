package com.nuvio.app.navigation

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IptvHubRequestTest {
    @AfterTest
    fun clear() = IptvHubRequest.consume()

    @Test
    fun `a request is fresh for 60 seconds`() {
        assertTrue(IptvHubRequestPolicy.isFresh(atMs = 1_000, nowMs = 1_000 + 60_000), "at the limit")
        assertFalse(IptvHubRequestPolicy.isFresh(atMs = 1_000, nowMs = 1_000 + 60_001), "past the limit")
    }

    @Test
    fun `a stale request is dropped and not honoured`() {
        IptvHubRequest.request("p1", atMs = 0)
        assertNull(IptvHubRequest.freshAccountId(nowMs = 120_000), "stale")
        assertNull(IptvHubRequest.request.value, "dropped")
    }

    @Test
    fun `a fresh request is honoured`() {
        IptvHubRequest.request("p1", atMs = 10_000)
        assertEquals("p1", IptvHubRequest.freshAccountId(nowMs = 20_000))
    }
}

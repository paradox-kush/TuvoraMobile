package com.nuvio.app.features.iptv

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * B322: a whole Xtream lineup is mapped (stream URLs, separator filtering) off the caller's dispatcher.
 * Two TV ANRs had Main inside that mapping; iOS's transport invokes the row callback on the caller's
 * dispatcher, so the client itself must hop.
 */
class XtreamLineupMapThreadTest {

    private class Recording : IptvTransport {
        var streamDispatcher: Any? = null
        override suspend fun getText(url: String, dnsProvider: String?): String =
            """{"user_info":{"auth":1,"status":"Active"},"server_info":{"url":"x"}}"""
        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            streamDispatcher = currentCoroutineContext()[ContinuationInterceptor]
            """[{"stream_id":1,"name":"One","category_id":"1"},{"stream_id":2,"name":"Two","category_id":"1"}]"""
                .lines().forEach(onLine)
        }
    }

    @BeforeTest fun setUp() = PlaylistServerFailover.installForTest(clock = { 5_000L })
    @AfterTest fun tearDown() {
        PlaylistServerFailover.resetForTest()
        IptvTransport.current = IptvTransport.Platform
    }

    @Test
    fun `liveChannels maps the lineup off the caller dispatcher`() = runTest(StandardTestDispatcher()) {
        val callerDispatcher = currentCoroutineContext()[ContinuationInterceptor]
        val fake = Recording()
        IptvTransport.current = fake
        val acc = XtreamAccount(id = "b322", name = "b322", baseUrl = "http://b322.test", username = "u", password = "p")

        val result = XtreamClient.liveChannels(acc, null)

        assertTrue(result.isSuccess, "the lineup loaded: $result")
        assertEquals(2, result.getOrThrow().size, "both rows mapped")
        assertNotEquals(callerDispatcher, fake.streamDispatcher, "rows were mapped on a different dispatcher than the caller's")
    }
}

package com.nuvio.app.core.network

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// A subclass named the way R8 names classes in a release build: its class name says nothing.
private class A : ClosedByteChannelException()

class TransportFailuresTest {
    @Test fun `ktor timeout types are timeouts`() {
        assertEquals(TransportFailureKind.TIMEOUT, TransportFailures.kindOf(ConnectTimeoutException("boom")))
        assertEquals(TransportFailureKind.TIMEOUT, TransportFailures.kindOf(SocketTimeoutException("boom")))
        assertEquals(TransportFailureKind.TIMEOUT, TransportFailures.kindOf(HttpRequestTimeoutException("https://example.invalid", 1L)))
    }

    @Test fun `a renamed closed-channel subclass is a lost connection`() =
        assertEquals(TransportFailureKind.CONNECTION_LOST, TransportFailures.kindOf(A()))

    @Test fun `a plain IOException or app error is not a recognised transport kind`() {
        assertNull(TransportFailures.kindOf(IOException("boom")))
        assertNull(TransportFailures.kindOf(IllegalStateException("timeout")))
    }

    @Test fun `the cause chain is walked`() {
        val wrapped = RuntimeException("x", IOException("y", ConnectTimeoutException("boom")))
        assertEquals(TransportFailureKind.TIMEOUT, TransportFailures.kindInChain(wrapped))
        assertTrue(TransportFailures.chainHas(wrapped, TransportFailureKind.TIMEOUT))
        assertFalse(TransportFailures.chainHas(wrapped, TransportFailureKind.TLS))
    }

    @Test fun `the cause chain is bounded`() {
        var e: Throwable = IOException("leaf")
        repeat(20) { e = RuntimeException("level", e) }
        assertEquals(8, TransportFailures.causeChain(e).size)
    }
}

class SupabaseOriginFailureTest {
    // R8 regression: the old rule searched simpleName + message for markers; "A" with no message matched nothing.
    @Test fun `a renamed dropped-connection type is an origin failure`() =
        assertTrue(SupabaseEndpointConfig.isOriginFailure(RuntimeException("x", A())))

    @Test fun `a timeout type whose message never says timeout is an origin failure`() =
        assertTrue(SupabaseEndpointConfig.isOriginFailure(RuntimeException("x", ConnectTimeoutException("boom"))))

    @Test fun `message markers still catch what a type cannot tell apart`() {
        assertTrue(SupabaseEndpointConfig.isOriginFailure(IOException("Connection reset")))
        assertTrue(SupabaseEndpointConfig.isOriginFailure(IOException("closed")))
    }

    @Test fun `an app error is not an origin failure`() {
        assertFalse(SupabaseEndpointConfig.isOriginFailure(IllegalStateException("profile_not_found")))
        assertFalse(SupabaseEndpointConfig.isOriginFailure(IOException("boom")))
    }
}

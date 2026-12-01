package com.nuvio.app.core.network

import com.nuvio.app.core.sources.AccountFailureKind
import com.nuvio.app.core.sources.AccountFailurePolicy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * R8 regression (JVM types). Each exception below is a subclass named the way R8 names classes in a release
 * build, with a message that carries none of the old markers. The old rules matched class NAMES (`endsWith
 * "SocketTimeoutException"`, `"ssl" in simpleName`), so every one of these was missed.
 */
class TransportFailuresJvmTest {
    private class a(message: String) : SocketTimeoutException(message)
    private class b(message: String) : SSLHandshakeException(message)
    private class c(message: String) : UnknownHostException(message)
    private class d : UnresolvedAddressException()

    @Test fun `a renamed socket timeout is a timeout account failure`() =
        assertEquals(AccountFailureKind.TIMEOUT, AccountFailurePolicy.classify(RuntimeException("x", a("boom"))))

    @Test fun `a renamed unresolved address is an unreachable account failure`() =
        assertEquals(AccountFailureKind.SERVER_UNREACHABLE, AccountFailurePolicy.classify(d(), online = true))

    @Test fun `jvm transport types map to their kinds`() {
        assertEquals(TransportFailureKind.TIMEOUT, TransportFailures.kindOf(a("boom")))
        assertEquals(TransportFailureKind.TLS, TransportFailures.kindOf(b("boom")))
        assertEquals(TransportFailureKind.UNREACHABLE, TransportFailures.kindOf(c("boom")))
        assertEquals(TransportFailureKind.UNREACHABLE, TransportFailures.kindOf(d()))
    }

    @Test fun `a renamed tls failure triggers the origin fallback`() =
        assertTrue(SupabaseEndpointConfig.isOriginFailure(RuntimeException("x", b("boom"))))

    @Test fun `a renamed unknown host triggers the origin fallback`() =
        assertTrue(SupabaseEndpointConfig.isOriginFailure(c("tuvora.example")))
}

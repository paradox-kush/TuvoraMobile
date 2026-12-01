package com.nuvio.app.core.sources

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

// Stand-ins for java.net's UnknownHostException / ConnectException: real IOException subclasses with names that
// mean nothing, as R8 leaves them in a release build. The policy must classify them by type, not by name.
private class Ua(m: String) : IOException(m)
private class Ub(m: String) : IOException(m)

class AccountFailurePolicyTest {
    private fun k(e: Throwable, online: Boolean? = null, configured: Boolean = true) =
        AccountFailurePolicy.classify(e, online, configured)

    @Test fun `unresolved host on an online device is not called offline`() =
        assertEquals(AccountFailureKind.SERVER_UNREACHABLE, k(Ua("Unable to resolve host \"x.supabase.co\""), online = true))

    @Test fun `unresolved host with no network is offline`() =
        assertEquals(AccountFailureKind.OFFLINE, k(Ua("Unable to resolve host"), online = false))

    @Test fun `unknown connectivity does not claim offline`() =
        assertEquals(AccountFailureKind.SERVER_UNREACHABLE, k(Ub("Connection refused"), online = null))

    @Test fun `missing config wins over any exception`() =
        assertEquals(AccountFailureKind.MISSING_CONFIG, k(Ua("Unable to resolve host \"\""), true, configured = false))

    @Test fun `timeout`() = assertEquals(AccountFailureKind.TIMEOUT, k(SocketTimeoutException("timeout")))

    @Test fun `wrapped cause is read`() =
        assertEquals(AccountFailureKind.SERVER_UNREACHABLE, k(RuntimeException("x", IOException("io", Ua("h"))), true))

    // R8 regression: the old rule matched class NAMES (or a message saying "timeout"). These carry neither.
    @Test fun `a renamed IOException with a bland message is still a transport failure`() =
        assertEquals(AccountFailureKind.SERVER_UNREACHABLE, k(RuntimeException("x", Ua("h")), online = true))

    @Test fun `a renamed IOException on an offline device is offline`() =
        assertEquals(AccountFailureKind.OFFLINE, k(Ub("h"), online = false))

    @Test fun `ktor timeout types are timeouts whatever their message says`() {
        assertEquals(AccountFailureKind.TIMEOUT, k(ConnectTimeoutException("boom")))
        assertEquals(AccountFailureKind.TIMEOUT, k(SocketTimeoutException("boom")))
        assertEquals(AccountFailureKind.TIMEOUT, k(RuntimeException("x", HttpRequestTimeoutException("https://example.invalid/rpc", 1L))))
    }

    @Test fun `a timeout wrapped in a transport failure is still a timeout`() =
        assertEquals(AccountFailureKind.TIMEOUT, k(IOException("io", ConnectTimeoutException("boom")), online = true))

    // supabase-kt rethrows a socket timeout as HttpRequestException(message) with no cause: only the message is left.
    @Test fun `a cause-less timeout message still classifies as timeout`() =
        assertEquals(AccountFailureKind.TIMEOUT, k(IOException("Socket timeout has expired [url=x]")))

    @Test fun `expired jwt and 401 mean sign in again`() {
        assertEquals(AccountFailureKind.SESSION_EXPIRED, k(RuntimeException("JWT expired")))
        assertEquals(AccountFailureKind.SESSION_EXPIRED, k(RuntimeException("HTTP 401 Unauthorized")))
        assertEquals(AccountFailureKind.SESSION_EXPIRED, k(RuntimeException("code 42501 permission denied")))
    }

    @Test fun `profile not found is its own class`() =
        assertEquals(AccountFailureKind.PROFILE_MISSING, k(RuntimeException("profile_not_found (22023) HTTP 400")))

    @Test fun `owner required`() = assertEquals(AccountFailureKind.NOT_OWNER, k(RuntimeException("owner_required")))

    @Test fun `rate limit`() {
        assertEquals(AccountFailureKind.RATE_LIMITED, k(RuntimeException("email rate limit exceeded")))
        assertEquals(AccountFailureKind.RATE_LIMITED, k(RuntimeException("HTTP 429")))
    }

    @Test fun `missing rpc is outdated server`() {
        assertEquals(AccountFailureKind.SERVER_OUTDATED, k(RuntimeException("PGRST202 Could not find the function")))
        assertEquals(AccountFailureKind.SERVER_OUTDATED, k(RuntimeException("HTTP 404")))
    }

    @Test fun `5xx is a server error`() = assertEquals(AccountFailureKind.SERVER_ERROR, k(RuntimeException("HTTP 503 Service Unavailable")))

    @Test fun `anonymous disabled`() =
        assertEquals(AccountFailureKind.ANONYMOUS_DISABLED, k(RuntimeException("Anonymous sign-ins are disabled")))

    @Test fun `unrecognised stays unknown`() = assertEquals(AccountFailureKind.UNKNOWN, k(IllegalStateException("boom")))
}

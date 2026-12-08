package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.internal.RefreshPolicy
import com.nuvio.app.features.assistant.connection.internal.SessionTokens
import com.nuvio.app.features.assistant.connection.internal.SiwcTokenEndpoint
import com.nuvio.app.features.assistant.connection.internal.TokenLease
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionTokensTest {
    private var now = TestJwt.NOW

    @Test
    fun theRefreshPolicyRefreshesAheadOfExpiryAndHonoursEarliestRefreshAt() {
        val c = credential(expiresAt = 10_000)
        assertFalse(RefreshPolicy.shouldRefresh(c, 9_000, marginSeconds = 300))
        assertTrue(RefreshPolicy.shouldRefresh(c, 9_700, marginSeconds = 300), "inside the margin")
        assertTrue(RefreshPolicy.shouldRefresh(c, 10_000, marginSeconds = 300), "expired")
        val held = c.copy(earliestRefreshAtEpochSeconds = 9_900)
        assertFalse(RefreshPolicy.shouldRefresh(held, 9_800, marginSeconds = 300), "not before earliest_refresh_at while still valid")
        assertTrue(RefreshPolicy.shouldRefresh(held, 9_900, marginSeconds = 300))
        assertTrue(RefreshPolicy.shouldRefresh(held.copy(earliestRefreshAtEpochSeconds = 20_000), 10_001, marginSeconds = 300), "expiry beats it")
    }

    @Test
    fun concurrentCallersShareOneRefreshAndTheNewestRotatedTokenIsStored() = runTest {
        val gate = CompletableDeferred<Unit>()
        var refreshCalls = 0
        var sentRefreshToken: String? = null
        val engine = MockEngine { request ->
            refreshCalls++
            sentRefreshToken = request.form()["refresh_token"]
            assertEquals("refresh_token", request.form()["grant_type"])
            assertEquals("oaiapp_test", request.form()["client_id"])
            assertEquals("https://api.openai.com/v1", request.form()["resource"])
            assertNull(request.form()["scope"], "scope is omitted on refresh")
            gate.await()
            json("""{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600}""")
        }
        val store = MemoryCredentialStore(credential(expiresAt = now + 10)) // inside the margin → refresh
        val tokens = SessionTokens(store, SiwcTokenEndpoint(HttpClient(engine)), { now })

        val leases = List(3) { async { tokens.lease() } }
        repeat(5) { yield() }
        gate.complete(Unit)
        val results = leases.awaitAll()

        assertEquals(1, refreshCalls, "single-flight: one refresh for three callers")
        assertEquals("refresh-1", sentRefreshToken)
        results.forEach { assertEquals("access-2", (it as TokenLease.Ready).accessToken) }
        assertEquals("refresh-2", store.value?.refreshToken, "the rotated refresh token is what is stored")
        assertEquals(now + 3600, store.value?.expiresAtEpochSeconds)
        assertEquals(1, store.saves)
    }

    @Test
    fun aRefreshWithoutANewRefreshTokenKeepsTheOldOne() = runTest {
        val engine = MockEngine { json("""{"access_token":"access-2","expires_in":3600}""") }
        val store = MemoryCredentialStore(credential(expiresAt = now - 1))
        SessionTokens(store, SiwcTokenEndpoint(HttpClient(engine)), { now }).lease()
        assertEquals("refresh-1", store.value?.refreshToken)
        assertEquals("access-2", store.value?.accessToken)
    }

    @Test
    fun aValidTokenIsServedWithoutAnyNetwork() = runTest {
        val engine = MockEngine { error("no call expected") }
        val tokens = SessionTokens(MemoryCredentialStore(credential(expiresAt = now + 3600)), SiwcTokenEndpoint(HttpClient(engine)), { now })
        assertEquals("access-1", (tokens.lease() as TokenLease.Ready).accessToken)
    }

    @Test
    fun aTerminalRefreshErrorClearsTheSession() = runTest {
        val engine = MockEngine { json("""{"error":"refresh_token_reused"}""", HttpStatusCode.BadRequest) }
        val store = MemoryCredentialStore(credential(expiresAt = now - 1))
        val lease = SessionTokens(store, SiwcTokenEndpoint(HttpClient(engine)), { now }).lease()
        assertEquals(TokenLease.Unavailable(ConnectionError.SignInExpired("refresh_token_reused")), lease)
        assertNull(store.value)
        assertEquals(1, store.clears)
    }

    @Test
    fun aTransientRefreshErrorKeepsTheStillValidTokenButNotAnExpiredOne() = runTest {
        val engine = MockEngine { json("", HttpStatusCode.ServiceUnavailable) }
        val early = MemoryCredentialStore(credential(expiresAt = now + 60))
        assertEquals("access-1", (SessionTokens(early, SiwcTokenEndpoint(HttpClient(engine)), { now }).lease() as TokenLease.Ready).accessToken)
        assertEquals(0, early.clears)

        val expired = MemoryCredentialStore(credential(expiresAt = now - 1))
        assertEquals(
            TokenLease.Unavailable(ConnectionError.ServerError(503)),
            SessionTokens(expired, SiwcTokenEndpoint(HttpClient(engine)), { now }).lease(),
        )
        assertEquals(0, expired.clears, "a 503 never deletes the session")
    }

    @Test
    fun afterA401OnlyTheFirstCallerRefreshes() = runTest {
        var refreshCalls = 0
        val engine = MockEngine {
            refreshCalls++
            json("""{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600}""")
        }
        val tokens = SessionTokens(MemoryCredentialStore(credential(expiresAt = now + 3600)), SiwcTokenEndpoint(HttpClient(engine)), { now })
        assertEquals("access-2", (tokens.afterUnauthorized("access-1") as TokenLease.Ready).accessToken)
        assertEquals("access-2", (tokens.afterUnauthorized("access-1") as TokenLease.Ready).accessToken, "already replaced")
        assertEquals(1, refreshCalls)
    }

    @Test
    fun noSessionMeansNotSignedIn() = runTest {
        val tokens = SessionTokens(MemoryCredentialStore(null), SiwcTokenEndpoint(HttpClient(MockEngine { error("none") })), { now })
        assertEquals(TokenLease.Unavailable(ConnectionError.NotSignedIn), tokens.lease())
    }

    @Test
    fun credentialsNeverPrintTheirTokens() {
        val text = credential(access = "SECRET-A", refresh = "SECRET-R").toString()
        assertFalse(text.contains("SECRET"), text)
    }
}

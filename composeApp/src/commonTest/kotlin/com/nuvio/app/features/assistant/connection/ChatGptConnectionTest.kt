package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.api.BrowserLauncher
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.ConnectionResult
import com.nuvio.app.features.assistant.connection.api.ConnectionStatus
import com.nuvio.app.features.assistant.connection.api.ConnectMethod
import com.nuvio.app.features.assistant.connection.api.HandoverOutcome
import com.nuvio.app.features.assistant.connection.api.HandoverTransport
import com.nuvio.app.features.assistant.connection.api.LoopbackCallback
import com.nuvio.app.features.assistant.connection.api.LoopbackListener
import com.nuvio.app.features.assistant.connection.api.SignInOutcome
import com.nuvio.app.features.assistant.connection.api.SignOutOutcome
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.internal.ConnectionPlatform
import com.nuvio.app.features.assistant.connection.internal.DefaultChatGptConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class ChatGptConnectionTest {
    private val now = TestJwt.NOW

    /** Plays the browser + OpenAI: reads state/nonce off the URL and answers the loopback with [callback]. */
    private class Rig(val callback: (Map<String, String>) -> Map<String, String>?) : BrowserLauncher, LoopbackListener {
        var openedUrl: String? = null
        var disposed = false
        var bound = false
        var ready = false
        var readyBeforeOpen: Boolean? = null
        private val result = CompletableDeferred<Map<String, String>>()

        val urlParams: Map<String, String>
            get() = openedUrl!!.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }

        override fun open(url: String): Boolean {
            check(bound) { "the listener must be bound before the browser opens" }
            readyBeforeOpen = ready
            openedUrl = url
            callback(urlParams)?.let { result.complete(it) }
            return true
        }

        override fun bind(): Result<LoopbackCallback> {
            bound = true
            return Result.success(object : LoopbackCallback {
                override suspend fun await(): Map<String, String> = if (result.isCompleted) result.await() else awaitCancellation()
                override suspend fun ready() { ready = true }
                override fun dispose() { disposed = true }
            })
        }
    }

    private class Auth(var idToken: (nonce: String) -> String = { TestJwt.idToken(it) }) {
        var exchangeForm: Map<String, String> = emptyMap()
        var revokeForms = mutableListOf<Map<String, String>>()
        var revokeStatus = HttpStatusCode.OK
        var scope = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
        var nonce = ""
    }

    private fun engine(auth: Auth) = MockEngine { req ->
        when (req.url.toString()) {
            "https://auth.openai.com/api/accounts/oauth/token" -> {
                auth.exchangeForm = req.form()
                json("""{"access_token":"access-1","refresh_token":"refresh-1","id_token":"${auth.idToken(auth.nonce)}","expires_in":3600,"scope":"${auth.scope}","token_type":"Bearer"}""")
            }
            "https://auth.openai.com/.well-known/openid-configuration" -> json(TestJwt.DISCOVERY)
            "https://auth.openai.com/jwks" -> json(TestJwt.JWKS)
            "https://auth.openai.com/revoke" -> {
                auth.revokeForms += req.form()
                json("", auth.revokeStatus)
            }
            else -> error("unexpected ${req.url}")
        }
    }

    private fun connection(
        rig: Rig,
        auth: Auth,
        store: MemoryCredentialStore = MemoryCredentialStore(),
        install: MemoryInstallStore = MemoryInstallStore(),
        connected: MutableList<ConnectMethod> = mutableListOf(),
    ) = DefaultChatGptConnection(
        ConnectionPlatform(HttpClient(engine(auth)), store, install, FakeCrypto(), FakeJws, rig, rig) { now },
        signInWait = 1.minutes,
        revokeBackoffMillis = listOf(1, 1),
        onConnected = { connected += it },
    )

    private fun okCallback(auth: Auth, clientId: String? = "oaiapp_test"): (Map<String, String>) -> Map<String, String> = { p ->
        auth.nonce = p.getValue("nonce")
        buildMap {
            put("state", p.getValue("state"))
            put("code", "code-1")
            clientId?.let { put("client_id", it) }
        }
    }

    @Test
    fun aFirstSignInRegistersStoresAndRemembersTheIssuedClient() = runTest {
        val auth = Auth()
        val rig = Rig(okCallback(auth))
        val store = MemoryCredentialStore()
        val install = MemoryInstallStore()
        val outcome = connection(rig, auth, store, install).signIn()

        assertEquals(SignInOutcome.SignedIn("viewer@example.test", newRegistration = true), outcome)
        assertEquals("dynamic_agent_client", rig.urlParams["client_id"])
        assertTrue(rig.disposed, "the listener is closed after the callback")
        assertEquals("authorization_code", auth.exchangeForm["grant_type"])
        assertEquals("oaiapp_test", auth.exchangeForm["client_id"], "the code is exchanged with the ISSUED client id")
        assertEquals("http://127.0.0.1:1455/auth/callback", auth.exchangeForm["redirect_uri"])
        assertEquals("https://api.openai.com/v1", auth.exchangeForm["resource"])
        assertEquals(64, auth.exchangeForm["code_verifier"]?.length)
        val saved = store.value!!
        assertEquals("refresh-1", saved.refreshToken)
        assertEquals(now + 3600, saved.expiresAtEpochSeconds)
        assertEquals(install.value!!.extAgentHostId, saved.extAgentHostId)
        assertEquals("oaiapp_test", install.value!!.issuedClientId)
        assertEquals(ConnectionStatus.SignedIn("viewer@example.test", "oaiapp_"), connection(rig, auth, store, install).status())
    }

    @Test
    fun aLaterSignInReusesTheClientAndTheHostId() = runTest {
        val auth = Auth()
        val rig = Rig(okCallback(auth, clientId = null))
        val install = MemoryInstallStore(SiwcInstallRecord("urn:uuid:11111111-1111-4111-8111-111111111111", "oaiapp_test"))
        val outcome = connection(rig, auth, install = install).signIn()
        assertEquals(SignInOutcome.SignedIn("viewer@example.test", newRegistration = false), outcome)
        assertEquals("oaiapp_test", rig.urlParams["client_id"])
        assertEquals("urn%3Auuid%3A11111111-1111-4111-8111-111111111111", rig.urlParams["ext_agent_host_id"])
    }

    @Test
    fun aForgedStateIsNeverExchanged() = runTest {
        val auth = Auth()
        val rig = Rig { mapOf("state" to "attacker", "code" to "code-x", "client_id" to "oaiapp_x") }
        val store = MemoryCredentialStore()
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.StateMismatch), connection(rig, auth, store).signIn())
        assertTrue(auth.exchangeForm.isEmpty(), "no token request")
        assertNull(store.value)
    }

    @Test
    fun aBadNonceIsRejectedAndNothingIsStored() = runTest {
        val auth = Auth(idToken = { TestJwt.idToken(nonce = "replayed") })
        val store = MemoryCredentialStore()
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.NonceMismatch), connection(Rig(okCallback(auth)), auth, store).signIn())
        assertNull(store.value)
    }

    @Test
    fun aGrantWithoutThePlanScopeCannotUseThePlan() = runTest {
        val auth = Auth().apply { scope = "openid profile email offline_access" }
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.PlanScopeMissing), connection(Rig(okCallback(auth)), auth).signIn())
    }

    @Test
    fun noCallbackWithinTheWaitTimesOutAndClosesTheListener() = runTest {
        val auth = Auth()
        val rig = Rig { null }
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.TimedOut), connection(rig, auth).signIn())
        assertTrue(rig.disposed)
    }

    @Test
    fun aBusyPortFailsBeforeTheBrowserOpens() = runTest {
        val auth = Auth()
        val rig = object : BrowserLauncher {
            var opened = false
            override fun open(url: String): Boolean { opened = true; return true }
        }
        val c = DefaultChatGptConnection(
            ConnectionPlatform(HttpClient(engine(auth)), MemoryCredentialStore(), MemoryInstallStore(), FakeCrypto(), FakeJws, rig,
                { Result.failure(IllegalStateException("in use")) }) { now },
            signInWait = 1.minutes,
        )
        assertEquals(SignInOutcome.Failed(ConnectionError.SignIn.PortInUse), c.signIn())
        assertFalse(rig.opened)
    }

    @Test
    fun aStoreThatCannotHoldTheTokensFailsAndGivesTheGrantBack() = runTest {
        val auth = Auth()
        val store = MemoryCredentialStore(failSaves = true)
        assertEquals(SignInOutcome.Failed(ConnectionError.SecureStorageUnavailable), connection(Rig(okCallback(auth)), auth, store).signIn())
        assertEquals("refresh-1", auth.revokeForms.single()["token"])
    }

    @Test
    fun signOutRevokesTheRefreshTokenAndDeletesTheSession() = runTest {
        val auth = Auth()
        val store = MemoryCredentialStore(credential())
        val install = MemoryInstallStore(SiwcInstallRecord("urn:uuid:x", "oaiapp_test"))
        assertEquals(SignOutOutcome(revoked = true), connection(Rig { null }, auth, store, install).signOut())
        assertEquals(mapOf("token" to "refresh-1", "token_type_hint" to "refresh_token", "client_id" to "oaiapp_test"), auth.revokeForms.single())
        assertNull(store.value)
        assertEquals("oaiapp_test", install.value?.issuedClientId, "the client id survives sign-out")
    }

    @Test
    fun signOutRetriesA5xxThenDeletesAnyway() = runTest {
        val auth = Auth().apply { revokeStatus = HttpStatusCode.BadGateway }
        val store = MemoryCredentialStore(credential())
        assertEquals(SignOutOutcome(revoked = false), connection(Rig { null }, auth, store).signOut())
        assertEquals(3, auth.revokeForms.size)
        assertNull(store.value)
    }

    @Test
    fun handOverDeletesTheSenderCopyOnlyOnceTheReceiverConfirms() = runTest {
        val auth = Auth()
        val store = MemoryCredentialStore(credential())
        var sent: ChatGptHandoverRecord? = null
        val refusing = object : HandoverTransport { override suspend fun send(record: ChatGptHandoverRecord) = false }
        assertEquals(HandoverOutcome.TransportFailed, connection(Rig { null }, auth, store).handOver(refusing))
        assertEquals("refresh-1", store.value?.refreshToken, "kept when the TV never confirmed")

        val accepting = object : HandoverTransport {
            override suspend fun send(record: ChatGptHandoverRecord): Boolean { sent = record; return true }
        }
        assertEquals(HandoverOutcome.Sent, connection(Rig { null }, auth, store).handOver(accepting))
        assertNull(store.value, "sender copy deleted")
        assertEquals("refresh-1", sent?.refreshToken)
        assertFalse(sent.toString().contains("refresh-1"))
        assertEquals(HandoverOutcome.NotSignedIn, connection(Rig { null }, auth, store).handOver(accepting))
    }

    @Test
    fun theReceiverStoresTheRecordUnderItsOwnHostId() = runTest {
        val auth = Auth()
        val tvStore = MemoryCredentialStore()
        val tvInstall = MemoryInstallStore(SiwcInstallRecord("urn:uuid:tv"))
        val record = ChatGptHandoverRecord(clientId = "oaiapp_test", accessToken = "access-1", refreshToken = "refresh-1", expiresAtEpochSeconds = now + 3600)
        assertEquals(ConnectionResult.Ok(Unit), connection(Rig { null }, auth, tvStore, tvInstall).acceptHandover(record))
        assertEquals("urn:uuid:tv", tvStore.value?.extAgentHostId)
        assertEquals("oaiapp_test", tvInstall.value?.issuedClientId)

        val unusable = record.copy(refreshToken = null)
        assertEquals(ConnectionResult.Err(ConnectionError.NotSignedIn), connection(Rig { null }, auth, MemoryCredentialStore(), tvInstall).acceptHandover(unusable))
    }

    // assistant_connected (12-10): reported once per stored connection, never for a failed attempt.
    @Test
    fun aSuccessfulSignInReportsOneSignInConnection() = runTest {
        val auth = Auth()
        val connected = mutableListOf<ConnectMethod>()
        val outcome = connection(Rig(okCallback(auth)), auth, connected = connected).signIn()
        assertTrue(outcome is SignInOutcome.SignedIn, "$outcome")
        assertEquals(listOf(ConnectMethod.SignIn), connected)
    }

    @Test
    fun aSignInWhoseTokensCannotBeStoredReportsNoConnection() = runTest {
        val auth = Auth()
        val connected = mutableListOf<ConnectMethod>()
        connection(Rig(okCallback(auth)), auth, MemoryCredentialStore(failSaves = true), connected = connected).signIn()
        assertEquals(emptyList(), connected)
    }

    @Test
    fun aRefusedCallbackReportsNoConnection() = runTest {
        val auth = Auth()
        val connected = mutableListOf<ConnectMethod>()
        val outcome = connection(Rig { null }, auth, connected = connected).signIn()
        assertTrue(outcome is SignInOutcome.Failed, "$outcome")
        assertEquals(emptyList(), connected)
    }

    @Test
    fun takingARecordFromAPhoneReportsATvPairingConnectionAndAnUnusableOneNothing() = runTest {
        val auth = Auth()
        val connected = mutableListOf<ConnectMethod>()
        val record = ChatGptHandoverRecord(clientId = "oaiapp_test", accessToken = "access-1", refreshToken = "refresh-1", expiresAtEpochSeconds = now + 3600)
        connection(Rig { null }, auth, MemoryCredentialStore(), MemoryInstallStore(SiwcInstallRecord("urn:uuid:tv")), connected).acceptHandover(record.copy(refreshToken = null))
        assertEquals(emptyList(), connected)
        connection(Rig { null }, auth, MemoryCredentialStore(), MemoryInstallStore(SiwcInstallRecord("urn:uuid:tv")), connected).acceptHandover(record)
        assertEquals(listOf(ConnectMethod.TvPairing), connected)
    }

    @Test
    fun aReporterThatThrowsNeverBreaksTheSignIn() = runTest {
        val auth = Auth()
        val rig = Rig(okCallback(auth))
        val c = DefaultChatGptConnection(
            ConnectionPlatform(HttpClient(engine(auth)), MemoryCredentialStore(), MemoryInstallStore(), FakeCrypto(), FakeJws, rig, rig) { now },
            signInWait = 1.minutes,
            onConnected = { error("telemetry down") },
        )
        assertTrue(c.signIn() is SignInOutcome.SignedIn)
    }

    /** TUVORA-ANDROID-PHONE-2: the browser must not take the foreground before the keep-alive is in place. */
    @Test
    fun theBrowserOpensOnlyOnceTheListenerIsReady() = runTest {
        val auth = Auth()
        val rig = Rig(okCallback(auth))
        connection(rig, auth).signIn()
        assertEquals(true, rig.readyBeforeOpen, "ready() is awaited before the browser opens")
    }
}

package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.internal.HandoverAcceptance
import com.nuvio.app.features.assistant.connection.internal.IdTokenValidator
import com.nuvio.app.features.assistant.connection.internal.Jwk
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The TV's check of a handed-over record (PAIRING_CONTRACT §3): a normal sign-in's checks, minus the signer's nonce. */
class HandoverAcceptanceTest {
    private val now = TestJwt.NOW
    private val planScopes = listOf("openid", "offline_access", "chatgpt.tokens.use.direct")

    private fun acceptance(discoveryUp: Boolean = true) = HandoverAcceptance(
        HttpClient(
            MockEngine { req ->
                when (req.url.toString()) {
                    "https://auth.openai.com/.well-known/openid-configuration" ->
                        if (discoveryUp) json(TestJwt.DISCOVERY) else json("", HttpStatusCode.ServiceUnavailable)
                    "https://auth.openai.com/jwks" -> json(TestJwt.JWKS)
                    else -> error("unexpected ${req.url}")
                }
            },
        ),
        FakeJws,
    ) { now }

    /** The signer's nonce is in the token; the TV never knew it and must not need it. */
    private fun record(
        idToken: String? = TestJwt.idToken(nonce = "the-signers-own-nonce"),
        scopes: List<String> = planScopes,
        refresh: String? = "refresh-1",
        clientId: String = "oaiapp_test",
        access: String = "access-1",
    ) = ChatGptHandoverRecord(
        clientId = clientId,
        accessToken = access,
        refreshToken = refresh,
        idToken = idToken,
        expiresAtEpochSeconds = now + 3600,
        scopes = scopes,
    )

    @Test
    fun aGoodRecordIsAcceptedWithTheVerifiedEmail() = runTest {
        assertEquals(HandoverAcceptance.Verdict.Accepted("viewer@example.test"), acceptance().check(record()))
    }

    @Test
    fun aForgedSignatureIsRefused() = runTest {
        val forged = TestJwt.make(
            """{"iss":"${TestJwt.ISSUER}","aud":"oaiapp_test","exp":${now + 60},"sub":"user-1"}""",
            signature = "bad",
        )
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.SignatureInvalid("signature")),
            acceptance().check(record(idToken = forged)),
        )
    }

    @Test
    fun aTokenForAnotherClientIsRefused() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.AudienceMismatch),
            acceptance().check(record(idToken = TestJwt.idToken(nonce = "n", aud = "oaiapp_other"))),
        )
    }

    @Test
    fun anExpiredTokenIsRefused() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.IdTokenExpired),
            acceptance().check(record(idToken = TestJwt.idToken(nonce = "n", exp = now - 3600))),
        )
    }

    @Test
    fun anotherIssuerIsRefused() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.IssuerMismatch),
            acceptance().check(record(idToken = TestJwt.idToken(nonce = "n", iss = "https://evil.example.test"))),
        )
    }

    @Test
    fun noIdTokenIsRefused() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.MissingIdToken),
            acceptance().check(record(idToken = null)),
        )
    }

    @Test
    fun withoutThePlanScopeTheRecordIsRefused() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.PlanScopeMissing),
            acceptance().check(record(scopes = listOf("openid"))),
        )
    }

    @Test
    fun anAccessTokenForAnotherResourceIsRefused() = runTest {
        val access = TestJwt.make("""{"aud":"https://elsewhere.example.test","client_id":"oaiapp_test"}""")
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.AudienceMismatch),
            acceptance().check(record(access = access)),
        )
    }

    @Test
    fun noRefreshTokenOrTheDynamicClientIsRefusedBeforeAnyNetworkCall() = runTest {
        val offline = acceptance(discoveryUp = false)
        assertEquals(HandoverAcceptance.Verdict.Refused(ConnectionError.NotSignedIn), offline.check(record(refresh = null)))
        assertEquals(HandoverAcceptance.Verdict.Refused(ConnectionError.NotSignedIn), offline.check(record(clientId = "dynamic_agent_client")))
    }

    @Test
    fun discoveryDownRefusesInsteadOfTrustingTheRecord() = runTest {
        assertEquals(
            HandoverAcceptance.Verdict.Refused(ConnectionError.SignIn.SignatureInvalid("discovery")),
            acceptance(discoveryUp = false).check(record()),
        )
    }

    @Test
    fun theNormalSignInStillRequiresItsNonce() {
        val validator = IdTokenValidator(FakeJws)
        val keys = Jwk.parseSet(Json.parseToJsonElement(TestJwt.JWKS))
        val token = TestJwt.idToken(nonce = "OTHER")
        assertEquals(ConnectionError.SignIn.NonceMismatch, validator.validate(token, "N1", "oaiapp_test", TestJwt.ISSUER, keys, now).second)
        assertNull(validator.validateHandedOver(token, "oaiapp_test", TestJwt.ISSUER, keys, now).second)
    }
}

package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.internal.AuthorizeAttempt
import com.nuvio.app.features.assistant.connection.internal.Base64Url
import com.nuvio.app.features.assistant.connection.internal.CallbackValidator
import com.nuvio.app.features.assistant.connection.internal.CallbackVerdict
import com.nuvio.app.features.assistant.connection.internal.SiwcAuthorize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SiwcAuthorizeTest {
    private val host = "urn:uuid:00000000-0000-4000-8000-000000000001"

    private fun query(url: String): Map<String, String> =
        url.substringAfter('?').split('&').associate { kv ->
            val (k, v) = kv.split('=', limit = 2)
            k to v
        }

    @Test
    fun firstSignInUsesTheDynamicClientAndTheAgentNameHint() {
        val attempt = SiwcAuthorize.create(FakeCrypto(), issuedClientId = null, extAgentHostId = host)
        assertTrue(attempt.url.startsWith("https://auth.openai.com/api/accounts/authorize?"), attempt.url)
        val q = query(attempt.url)
        assertEquals("code", q["response_type"])
        assertEquals("dynamic_agent_client", q["client_id"])
        assertEquals("Tuvora", q["agent_name_hint"])
        assertEquals("http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback", q["redirect_uri"])
        assertEquals("openid%20profile%20email%20offline_access%20resource.invoke%20chatgpt.tokens.use.direct", q["scope"])
        assertEquals("https%3A%2F%2Fapi.openai.com%2Fv1", q["resource"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals("urn%3Auuid%3A00000000-0000-4000-8000-000000000001", q["ext_agent_host_id"])
        assertEquals(attempt.state, q["state"])
        assertEquals(attempt.nonce, q["nonce"])
        assertEquals("dynamic_agent_client", attempt.requestedClientId)
    }

    @Test
    fun laterSignInsReuseTheIssuedClientAndSendNoNameHint() {
        val attempt = SiwcAuthorize.create(FakeCrypto(), issuedClientId = "oaiapp_abc", extAgentHostId = host)
        val q = query(attempt.url)
        assertEquals("oaiapp_abc", q["client_id"])
        assertNull(q["agent_name_hint"], "the name hint is for registration only")
    }

    @Test
    fun theChallengeIsTheS256OfTheVerifierAndSecretsAreFreshAndUrlSafe() {
        val crypto = FakeCrypto()
        val attempt = SiwcAuthorize.create(crypto, null, host)
        assertEquals(listOf(attempt.codeVerifier), crypto.hashed, "SHA-256 is taken over the verifier string")
        assertEquals(64, attempt.codeVerifier.length, "48 bytes of entropy → 64 base64url chars (43..128 allowed)")
        val q = query(attempt.url)
        assertEquals(Base64Url.encode(crypto.sha256(attempt.codeVerifier.encodeToByteArray())), q["code_challenge"])
        assertFalse(attempt.url.contains(attempt.codeVerifier), "the verifier never leaves the device in the URL")
        assertNotEquals(attempt.state, attempt.nonce)
        val urlSafe = Regex("^[A-Za-z0-9_-]+$")
        listOf(attempt.codeVerifier, attempt.state, attempt.nonce).forEach { assertTrue(urlSafe.matches(it), it) }
        assertEquals("AuthorizeAttempt(<redacted>)", attempt.toString())
    }

    @Test
    fun aHostIdIsAVersion4UrnUuid() {
        val id = SiwcAuthorize.newHostId(FakeCrypto())
        assertTrue(Regex("^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(id), id)
    }

    @Test
    fun base64UrlRoundTripsAndRejectsGarbage() {
        val bytes = ByteArray(256) { it.toByte() }
        for (n in 0..5) {
            val slice = bytes.copyOfRange(0, n)
            assertTrue(slice.contentEquals(Base64Url.decode(Base64Url.encode(slice))), "length $n")
        }
        assertTrue(byteArrayOf(-5, -1).contentEquals(Base64Url.decode("-_8")))
        assertNull(Base64Url.decode("a*b"))
    }

    // ---- callback validation ----

    private val attempt = AuthorizeAttempt("u", "verifier", state = "STATE-1", nonce = "NONCE-1", requestedClientId = "dynamic_agent_client")

    @Test
    fun aWrongOrMissingStateIsRejectedBeforeAnythingElseIsBelieved() {
        assertEquals(
            CallbackVerdict.Rejected(ConnectionError.SignIn.StateMismatch),
            CallbackValidator.validate(mapOf("state" to "STATE-2", "code" to "c", "client_id" to "oaiapp_x"), attempt, null),
        )
        assertEquals(
            CallbackVerdict.Rejected(ConnectionError.SignIn.StateMismatch),
            CallbackValidator.validate(mapOf("error" to "access_denied"), attempt, null),
            "an error with no state is not ours either",
        )
    }

    @Test
    fun anErrorWithOurStateIsADenial() {
        assertEquals(
            CallbackVerdict.Rejected(ConnectionError.SignIn.Denied("access_denied")),
            CallbackValidator.validate(mapOf("state" to "STATE-1", "error" to "access_denied"), attempt, null),
        )
    }

    @Test
    fun theFirstCallbackRegistersTheIssuedClient() {
        val v = CallbackValidator.validate(mapOf("state" to "STATE-1", "code" to "c", "client_id" to "oaiapp_new"), attempt, null)
        assertEquals(CallbackVerdict.Accepted("c", "oaiapp_new", newRegistration = true), v)
    }

    @Test
    fun aLaterCallbackWithoutClientIdUsesTheSavedOne() {
        val v = CallbackValidator.validate(mapOf("state" to "STATE-1", "code" to "c"), attempt, "oaiapp_saved")
        assertEquals(CallbackVerdict.Accepted("c", "oaiapp_saved", newRegistration = false), v)
    }

    @Test
    fun noCodeOrOnlyTheDynamicClientIsRejected() {
        assertEquals(
            CallbackVerdict.Rejected(ConnectionError.SignIn.MissingCode),
            CallbackValidator.validate(mapOf("state" to "STATE-1"), attempt, "oaiapp_saved"),
        )
        assertEquals(
            CallbackVerdict.Rejected(ConnectionError.SignIn.NoIssuedClientId),
            CallbackValidator.validate(mapOf("state" to "STATE-1", "code" to "c", "client_id" to "dynamic_agent_client"), attempt, null),
        )
    }

    @Test
    fun percentEncodingMatchesPythonQuoteWithNothingSafe() {
        assertEquals("a%20b%2Fc~d.e_f-g%3D%26%C3%A9", SiwcAuthorize.percentEncode("a b/c~d.e_f-g=&é"))
    }
}

package com.nuvio.app.features.assistant.connection.internal

import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.ConnectionError

/** Every endpoint, scope and parameter below was verified live by the Phase 0 probe (probe.py, 2026-12-04). */
internal object Siwc {
    const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
    const val TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
    /** Fallback when discovery does not name a `revocation_endpoint` (this one returned 200 in the probe). */
    const val REVOKE = "https://auth.openai.com/api/accounts/oauth/revoke"
    const val DISCOVERY = "https://auth.openai.com/.well-known/openid-configuration"
    const val API = "https://api.openai.com/v1"
    const val RESOURCE = "https://api.openai.com/v1"
    const val SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val PORT = 1455
    const val CALLBACK_PATH = "/auth/callback"
    const val REDIRECT_URI = "http://127.0.0.1:$PORT$CALLBACK_PATH"
    const val DYNAMIC_CLIENT = "dynamic_agent_client"
    const val AGENT_NAME = "Tuvora"
}

/** One sign-in attempt's secrets; held in memory only for the attempt. */
internal class AuthorizeAttempt(
    val url: String,
    val codeVerifier: String,
    val state: String,
    val nonce: String,
    /** The client id the URL was built with (`dynamic_agent_client` on a first sign-in). */
    val requestedClientId: String,
) {
    override fun toString() = "AuthorizeAttempt(<redacted>)"
}

internal object SiwcAuthorize {
    /**
     * Builds the authorize URL exactly as probe.py does: first sign-in → `client_id=dynamic_agent_client` plus
     * `agent_name_hint=Tuvora`; later sign-ins → the issued `oaiapp_…` id and no name hint. 48 bytes of verifier
     * entropy (64 chars), 24 bytes each of state and nonce.
     */
    fun create(crypto: AuthCrypto, issuedClientId: String?, extAgentHostId: String): AuthorizeAttempt {
        val verifier = Base64Url.encode(crypto.secureRandomBytes(48))
        val challenge = Base64Url.encode(crypto.sha256(verifier.encodeToByteArray()))
        val state = Base64Url.encode(crypto.secureRandomBytes(24))
        val nonce = Base64Url.encode(crypto.secureRandomBytes(24))
        val clientId = issuedClientId?.takeIf { it.isNotBlank() && it != Siwc.DYNAMIC_CLIENT } ?: Siwc.DYNAMIC_CLIENT
        val params = buildList {
            add("response_type" to "code")
            add("client_id" to clientId)
            add("redirect_uri" to Siwc.REDIRECT_URI)
            add("scope" to Siwc.SCOPE)
            add("resource" to Siwc.RESOURCE)
            add("code_challenge" to challenge)
            add("code_challenge_method" to "S256")
            add("state" to state)
            add("nonce" to nonce)
            add("ext_agent_host_id" to extAgentHostId)
            if (clientId == Siwc.DYNAMIC_CLIENT) add("agent_name_hint" to Siwc.AGENT_NAME)
        }
        val url = Siwc.AUTHORIZE + "?" + params.joinToString("&") { (k, v) -> "${percentEncode(k)}=${percentEncode(v)}" }
        return AuthorizeAttempt(url, verifier, state, nonce, clientId)
    }

    /** RFC 3986 unreserved set kept, everything else %XX (Python's `quote` with safe="" for these values). */
    fun percentEncode(value: String): String = buildString {
        for (b in value.encodeToByteArray()) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                append(ch)
            } else {
                append('%').append(HEX[c shr 4]).append(HEX[c and 0x0f])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"

    fun newHostId(crypto: AuthCrypto): String {
        val b = crypto.secureRandomBytes(16)
        b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte() // version 4
        b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte() // IETF variant
        val hex = b.joinToString("") { ((it.toInt() and 0xff) + 0x100).toString(16).substring(1) }
        return "urn:uuid:${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}

/** The loopback callback, judged. */
internal sealed interface CallbackVerdict {
    data class Accepted(val code: String, val clientId: String, val newRegistration: Boolean) : CallbackVerdict {
        override fun toString() = "Accepted(code=<redacted>, clientId=${clientId.take(7)}…, new=$newRegistration)"
    }

    data class Rejected(val error: ConnectionError.SignIn) : CallbackVerdict
}

internal object CallbackValidator {
    /**
     * State first: a callback that is not ours is rejected before anything in it (even `error=`) is believed.
     * The issued client id comes from the callback's `client_id` (first sign-in) or the one we already hold.
     */
    fun validate(query: Map<String, String>, attempt: AuthorizeAttempt, savedClientId: String?): CallbackVerdict {
        val state = query["state"]
        if (state == null || !constantTimeEquals(state, attempt.state)) {
            return CallbackVerdict.Rejected(ConnectionError.SignIn.StateMismatch)
        }
        query["error"]?.let { return CallbackVerdict.Rejected(ConnectionError.SignIn.Denied(it)) }
        val code = query["code"]?.takeIf { it.isNotBlank() }
            ?: return CallbackVerdict.Rejected(ConnectionError.SignIn.MissingCode)
        val fromCallback = query["client_id"]?.takeIf { it.isNotBlank() && it != Siwc.DYNAMIC_CLIENT }
        val saved = savedClientId?.takeIf { it.isNotBlank() && it != Siwc.DYNAMIC_CLIENT }
        val issued = fromCallback ?: saved
            ?: return CallbackVerdict.Rejected(ConnectionError.SignIn.NoIssuedClientId)
        return CallbackVerdict.Accepted(code, issued, newRegistration = fromCallback != null && saved == null)
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        var diff = x.size xor y.size
        for (i in 0 until maxOf(x.size, y.size)) {
            diff = diff or ((x.getOrElse(i) { 0 }.toInt()) xor (y.getOrElse(i) { 0 }.toInt()))
        }
        return diff == 0
    }
}

internal object Base64Url {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun encode(bytes: ByteArray): String = buildString((bytes.size * 4 + 2) / 3) {
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xff
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xff else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xff else -1
            append(ALPHABET[b0 ushr 2])
            append(ALPHABET[((b0 and 0x03) shl 4) or (if (b1 < 0) 0 else b1 ushr 4)])
            if (b1 >= 0) append(ALPHABET[((b1 and 0x0f) shl 2) or (if (b2 < 0) 0 else b2 ushr 6)])
            if (b2 >= 0) append(ALPHABET[b2 and 0x3f])
            i += 3
        }
    }

    /** Decodes base64url with or without padding (also accepts `+` and `/`). Null when malformed. */
    fun decode(text: String): ByteArray? {
        val clean = text.trimEnd('=')
        val out = ArrayList<Byte>(clean.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (ch in clean) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '-', '+' -> 62
                '_', '/' -> 63
                else -> return null
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer shr bits) and 0xff).toByte())
            }
        }
        if (clean.length % 4 == 1) return null
        return out.toByteArray()
    }
}

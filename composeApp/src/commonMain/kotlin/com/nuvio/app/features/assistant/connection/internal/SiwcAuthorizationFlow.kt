package com.nuvio.app.features.assistant.connection.internal

import kotlin.time.Duration.Companion.seconds
import com.nuvio.app.features.assistant.connection.api.ChatGptCredential
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

internal sealed interface AuthorizationResult {
    /** A validated grant. Holds live tokens: [toString] is redacted; the caller stores, hands over or revokes it. */
    class Granted(
        val credential: ChatGptCredential,
        val newRegistration: Boolean,
        val revocationEndpoint: String,
    ) : AuthorizationResult {
        override fun toString() = "Granted(<redacted>)"
    }

    data class Failed(val error: ConnectionError) : AuthorizationResult
}

/**
 * One whole browser authorization, from the authorize URL to a validated [ChatGptCredential], and NOTHING stored:
 * PKCE, state and nonce, the loopback wait, the code exchange, the id-token and access-token checks and the plan
 * scope. The same flow serves the device's own sign-in and the separate authorization made "for the TV"
 * (PAIRING_CONTRACT §1 step 3), so the two can never validate differently.
 */
internal class SiwcAuthorizationFlow(
    private val platform: ConnectionPlatform,
    private val endpoint: SiwcTokenEndpoint,
    private val idTokens: IdTokenValidator,
    private val signInWait: Duration,
) {
    /** [onClientIssued] runs as soon as the callback is accepted (before the exchange), with the issued client id. */
    suspend fun run(install: SiwcInstallRecord, onClientIssued: suspend (String) -> Unit = {}): AuthorizationResult {
        val attempt = SiwcAuthorize.create(platform.crypto, install.issuedClientId, install.extAgentHostId)
        // Bind BEFORE the browser opens, so a fast redirect can never miss us.
        val callback = platform.loopback.bind().getOrElse { return fail(ConnectionError.SignIn.PortInUse) }
        val query = try {
            // Let the listener settle first (Android: its keep-alive goes foreground before the browser backgrounds
            // the app). Bounded: a listener that never reports ready must not block sign-in.
            withTimeoutOrNull(LISTENER_READY_WAIT) { callback.ready() }
            if (!platform.browser.open(attempt.url)) return fail(ConnectionError.SignIn.BrowserUnavailable)
            withTimeoutOrNull(signInWait) { callback.await() } ?: return fail(ConnectionError.SignIn.TimedOut)
        } finally {
            callback.dispose()
        }
        val accepted = when (val verdict = CallbackValidator.validate(query, attempt, install.issuedClientId)) {
            is CallbackVerdict.Rejected -> return fail(verdict.error)
            is CallbackVerdict.Accepted -> verdict
        }
        onClientIssued(accepted.clientId)

        val grant = when (val call = endpoint.exchangeCode(accepted.clientId, accepted.code, attempt.codeVerifier)) {
            is TokenCall.Granted -> call.grant
            is TokenCall.Refused -> {
                val err = if (call.body.code == "invalid_client") ConnectionError.ClientMisconfigured(call.body.code)
                else ConnectionError.SignIn.TokenExchangeFailed(call.status, call.body.code)
                return AuthorizationResult.Failed(err)
            }
        }
        val oidc = endpoint.discovery() ?: return fail(ConnectionError.SignIn.SignatureInvalid("discovery"))
        val revocation = oidc.revocationEndpoint ?: Siwc.REVOKE
        val keys = endpoint.jwks(oidc.jwksUri)?.takeIf { it.isNotEmpty() }
            ?: return fail(ConnectionError.SignIn.SignatureInvalid("jwks"))
        val now = platform.nowEpochSeconds()
        val (facts, idError) = idTokens.validate(grant.idToken, attempt.nonce, accepted.clientId, oidc.issuer, keys, now)
        if (idError != null || facts == null) return fail(idError ?: ConnectionError.SignIn.MissingIdToken)
        if (!idTokens.accessTokenAudienceOk(grant.accessToken, accepted.clientId)) return fail(ConnectionError.SignIn.AudienceMismatch)
        val scopes = grant.scope?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
        if (Siwc.PLAN_SCOPE !in scopes) return fail(ConnectionError.SignIn.PlanScopeMissing)

        return AuthorizationResult.Granted(
            credential = ChatGptCredential(
                clientId = accepted.clientId,
                extAgentHostId = install.extAgentHostId,
                accessToken = grant.accessToken,
                refreshToken = grant.refreshToken,
                idToken = grant.idToken,
                expiresAtEpochSeconds = now + (grant.expiresInSeconds ?: RefreshPolicy.DEFAULT_EXPIRES_IN),
                earliestRefreshAtEpochSeconds = grant.earliestRefreshAtEpochSeconds,
                scopes = scopes,
                email = facts.email,
                subject = facts.subject,
                issuer = facts.issuer,
            ),
            newRegistration = accepted.newRegistration,
            revocationEndpoint = revocation,
        )
    }

    /** Gives a grant back (bounded by the endpoint's own limit). Best effort: the outcome is not needed. */
    suspend fun revoke(granted: AuthorizationResult.Granted) {
        granted.credential.refreshToken?.let { endpoint.revoke(granted.revocationEndpoint, granted.credential.clientId, it) }
    }

    private fun fail(error: ConnectionError) = AuthorizationResult.Failed(error)

    companion object {
        fun create(platform: ConnectionPlatform, signInWait: Duration): SiwcAuthorizationFlow {
            val endpoint = SiwcTokenEndpoint(platform.http)
            return SiwcAuthorizationFlow(platform, endpoint, IdTokenValidator(platform.jws), signInWait)
        }
    }
}

/** How long sign-in waits for the loopback listener to be ready before opening the browser anyway. */
internal val LISTENER_READY_WAIT = 3.seconds

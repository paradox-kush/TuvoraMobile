package com.nuvio.app.features.assistant.connection.internal

import com.nuvio.app.features.assistant.connection.api.AssistantStreamEvent
import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.BrowserLauncher
import com.nuvio.app.features.assistant.connection.api.ChatGptConnection
import com.nuvio.app.features.assistant.connection.api.ChatGptCredential
import com.nuvio.app.features.assistant.connection.api.ChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ChatGptModel
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.ConnectionResult
import com.nuvio.app.features.assistant.connection.api.ConnectionStatus
import com.nuvio.app.features.assistant.connection.api.HandoverOutcome
import com.nuvio.app.features.assistant.connection.api.HandoverTransport
import com.nuvio.app.features.assistant.connection.api.JwsSignatureVerifier
import com.nuvio.app.features.assistant.connection.api.LoopbackListener
import com.nuvio.app.features.assistant.connection.api.ResponsesRequest
import com.nuvio.app.features.assistant.connection.api.SecureStorageUnavailableException
import com.nuvio.app.features.assistant.connection.api.SignInOutcome
import com.nuvio.app.features.assistant.connection.api.SignOutOutcome
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.api.SiwcInstallStore
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/** Everything the shared connection needs from the platform. */
internal class ConnectionPlatform(
    val http: HttpClient,
    val credentials: ChatGptCredentialStore,
    val install: SiwcInstallStore,
    val crypto: AuthCrypto,
    val jws: JwsSignatureVerifier,
    val browser: BrowserLauncher,
    val loopback: LoopbackListener,
    val nowEpochSeconds: () -> Long,
)

/**
 * The shared ChatGPT connection: sign-in policy, single-flight refresh, the Responses client and hand-over.
 * Platform-neutral — the same file serves NuvioDesktop, NuvioMobile (Android, iOS) and :tvosCore.
 */
internal class DefaultChatGptConnection(
    private val platform: ConnectionPlatform,
    /**
     * How long sign-in waits for the browser callback (DR-53, `AssistantDeadlines.connectWaitMs`): each platform
     * passes its own surface (phone 3 min, desktop 5 min). Required here so no platform inherits another's deadline.
     */
    private val signInWait: Duration,
    stallMillis: Long = ResponsesClient.DEFAULT_STALL_MILLIS,
    private val revokeBackoffMillis: List<Long> = listOf(1_000, 3_000),
) : ChatGptConnection {
    private val endpoint = SiwcTokenEndpoint(platform.http)
    private val tokens = SessionTokens(platform.credentials, endpoint, platform.nowEpochSeconds)
    private val responses = ResponsesClient(platform.http, tokens, stallMillis)
    private val idTokens = IdTokenValidator(platform.jws)

    override suspend fun status(): ConnectionStatus = tokens.current()?.let {
        ConnectionStatus.SignedIn(it.email, it.clientId.take(7))
    } ?: ConnectionStatus.SignedOut

    override suspend fun signIn(): SignInOutcome {
        val install = installRecord()
        val attempt = SiwcAuthorize.create(platform.crypto, install.issuedClientId, install.extAgentHostId)
        // Bind BEFORE the browser opens, so a fast redirect can never miss us.
        val callback = platform.loopback.bind().getOrElse { return fail(ConnectionError.SignIn.PortInUse) }
        val query = try {
            if (!platform.browser.open(attempt.url)) return fail(ConnectionError.SignIn.BrowserUnavailable)
            withTimeoutOrNull(signInWait) { callback.await() } ?: return fail(ConnectionError.SignIn.TimedOut)
        } finally {
            callback.dispose()
        }
        val accepted = when (val verdict = CallbackValidator.validate(query, attempt, install.issuedClientId)) {
            is CallbackVerdict.Rejected -> return fail(verdict.error)
            is CallbackVerdict.Accepted -> verdict
        }
        // Keep the issued client id even if a later step fails: the next attempt then needs no new registration.
        if (install.issuedClientId != accepted.clientId) platform.install.write(install.copy(issuedClientId = accepted.clientId))

        val grant = when (val call = endpoint.exchangeCode(accepted.clientId, accepted.code, attempt.codeVerifier)) {
            is TokenCall.Granted -> call.grant
            is TokenCall.Refused -> {
                val err = if (call.body.code == "invalid_client") ConnectionError.ClientMisconfigured(call.body.code)
                else ConnectionError.SignIn.TokenExchangeFailed(call.status, call.body.code)
                return SignInOutcome.Failed(err)
            }
        }
        val oidc = endpoint.discovery() ?: return fail(ConnectionError.SignIn.SignatureInvalid("discovery"))
        val keys = endpoint.jwks(oidc.jwksUri)?.takeIf { it.isNotEmpty() }
            ?: return fail(ConnectionError.SignIn.SignatureInvalid("jwks"))
        val now = platform.nowEpochSeconds()
        val (facts, idError) = idTokens.validate(grant.idToken, attempt.nonce, accepted.clientId, oidc.issuer, keys, now)
        if (idError != null || facts == null) return fail(idError ?: ConnectionError.SignIn.MissingIdToken)
        if (!idTokens.accessTokenAudienceOk(grant.accessToken, accepted.clientId)) return fail(ConnectionError.SignIn.AudienceMismatch)
        val scopes = grant.scope?.split(' ')?.filter { it.isNotBlank() }.orEmpty()
        if (Siwc.PLAN_SCOPE !in scopes) return fail(ConnectionError.SignIn.PlanScopeMissing)

        val credential = ChatGptCredential(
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
        )
        return try {
            tokens.install(credential)
            SignInOutcome.SignedIn(facts.email, accepted.newRegistration)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecureStorageUnavailableException) {
            // Nothing stored anywhere; give the grant back rather than leave a live token we cannot keep.
            grant.refreshToken?.let { endpoint.revoke(oidc.revocationEndpoint ?: Siwc.REVOKE, accepted.clientId, it) }
            SignInOutcome.Failed(ConnectionError.SecureStorageUnavailable)
        }
    }

    override suspend fun signOut(): SignOutOutcome = tokens.exclusive { current ->
        val refresh = current?.refreshToken
        var revoked = current == null
        if (current != null && refresh != null) {
            val revokeUrl = endpoint.discovery()?.revocationEndpoint ?: Siwc.REVOKE
            for (attempt in 0..revokeBackoffMillis.size) {
                val status = endpoint.revoke(revokeUrl, current.clientId, refresh)
                if (status == 200) { revoked = true; break }
                // Only network errors and 5xx are worth another try (OpenAI's revoke guidance).
                if (status != null && status < 500) break
                revokeBackoffMillis.getOrNull(attempt)?.let { delay(it) }
            }
        }
        tokens.clearLocked()
        SignOutOutcome(revoked)
    }

    override suspend fun listModels(): ConnectionResult<List<ChatGptModel>> = responses.listModels()

    override fun respond(request: ResponsesRequest): Flow<AssistantStreamEvent> = responses.stream(request)

    override suspend fun handOver(transport: HandoverTransport): HandoverOutcome = tokens.exclusive { current ->
        // Under the refresh lock: no rotation can happen between "copy the record" and "delete ours".
        val c = current ?: return@exclusive HandoverOutcome.NotSignedIn
        val delivered = try {
            transport.send(CredentialHandover.toRecord(c))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!delivered) return@exclusive HandoverOutcome.TransportFailed
        tokens.clearLocked() // sender copy deleted (design A, verified in the probe)
        HandoverOutcome.Sent
    }

    override suspend fun acceptHandover(record: ChatGptHandoverRecord): ConnectionResult<Unit> {
        val install = installRecord()
        val credential = CredentialHandover.fromRecord(record, install.extAgentHostId)
            ?: return ConnectionResult.Err(ConnectionError.NotSignedIn)
        return try {
            tokens.install(credential)
            if (install.issuedClientId == null) platform.install.write(install.copy(issuedClientId = record.clientId))
            ConnectionResult.Ok(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecureStorageUnavailableException) {
            ConnectionResult.Err(ConnectionError.SecureStorageUnavailable)
        }
    }

    private suspend fun installRecord(): SiwcInstallRecord =
        platform.install.read() ?: SiwcInstallRecord(SiwcAuthorize.newHostId(platform.crypto)).also { platform.install.write(it) }

    private fun fail(error: ConnectionError): SignInOutcome = SignInOutcome.Failed(error)
}

/** Credential record ⇄ hand-over record. The receiver always keeps its OWN host id. */
internal object CredentialHandover {
    fun toRecord(c: ChatGptCredential) = ChatGptHandoverRecord(
        clientId = c.clientId,
        accessToken = c.accessToken,
        refreshToken = c.refreshToken,
        idToken = c.idToken,
        expiresAtEpochSeconds = c.expiresAtEpochSeconds,
        scopes = c.scopes,
        email = c.email,
        subject = c.subject,
        issuer = c.issuer,
    )

    /** Null for a record this build cannot use (unknown version, no refresh token, a dynamic client id). */
    fun fromRecord(r: ChatGptHandoverRecord, receiverHostId: String): ChatGptCredential? {
        if (r.version != 1 || r.refreshToken.isNullOrBlank() || r.clientId.isBlank() || r.clientId == Siwc.DYNAMIC_CLIENT) return null
        return ChatGptCredential(
            clientId = r.clientId,
            extAgentHostId = receiverHostId,
            accessToken = r.accessToken,
            refreshToken = r.refreshToken,
            idToken = r.idToken,
            expiresAtEpochSeconds = r.expiresAtEpochSeconds,
            scopes = r.scopes,
            email = r.email,
            subject = r.subject,
            issuer = r.issuer,
        )
    }
}

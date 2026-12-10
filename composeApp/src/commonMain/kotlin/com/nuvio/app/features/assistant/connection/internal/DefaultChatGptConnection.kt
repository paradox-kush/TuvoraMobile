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
import com.nuvio.app.features.assistant.connection.api.ConnectMethod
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
    /**
     * Called once each time a connection is stored (`assistant_connected`, `AssistantConnectedTelemetry`): after a
     * sign-in's tokens are kept, or after a record a phone signed in for this TV is taken. Never for a failed attempt.
     * The platform's own connection passes its reporter; a signer-only run (Connect a TV) passes nothing.
     */
    private val onConnected: (ConnectMethod) -> Unit = {},
) : ChatGptConnection {
    private val endpoint = SiwcTokenEndpoint(platform.http)
    private val tokens = SessionTokens(platform.credentials, endpoint, platform.nowEpochSeconds)
    private val responses = ResponsesClient(platform.http, tokens, stallMillis)
    private val idTokens = IdTokenValidator(platform.jws)

    override suspend fun status(): ConnectionStatus = tokens.current()?.let {
        ConnectionStatus.SignedIn(it.email, it.clientId.take(7))
    } ?: ConnectionStatus.SignedOut

    private val flow = SiwcAuthorizationFlow(platform, endpoint, idTokens, signInWait)

    override suspend fun signIn(): SignInOutcome {
        val install = installRecord()
        // Keep the issued client id even if a later step fails: the next attempt then needs no new registration.
        val granted = when (
            val result = flow.run(install) { issued -> if (install.issuedClientId != issued) platform.install.write(install.copy(issuedClientId = issued)) }
        ) {
            is AuthorizationResult.Failed -> return SignInOutcome.Failed(result.error)
            is AuthorizationResult.Granted -> result
        }
        return try {
            tokens.install(granted.credential)
            reportConnected(ConnectMethod.SignIn)
            SignInOutcome.SignedIn(granted.credential.email, granted.newRegistration)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecureStorageUnavailableException) {
            // Nothing stored anywhere; give the grant back rather than leave a live token we cannot keep.
            flow.revoke(granted)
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
            reportConnected(ConnectMethod.TvPairing)
            ConnectionResult.Ok(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecureStorageUnavailableException) {
            ConnectionResult.Err(ConnectionError.SecureStorageUnavailable)
        }
    }

    /** Telemetry never breaks a connection that was just stored. */
    private fun reportConnected(method: ConnectMethod) {
        runCatching { onConnected(method) }
    }

    private suspend fun installRecord(): SiwcInstallRecord =
        platform.install.read() ?: SiwcInstallRecord(SiwcAuthorize.newHostId(platform.crypto)).also { platform.install.write(it) }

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

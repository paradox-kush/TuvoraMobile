package com.nuvio.app.core.auth

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.ServerConfiguration
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.MOBILE_SYNC_PLATFORM
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.functions.functions
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.ktor.client.statement.bodyAsText
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed interface DeviceLinkAuthState {
    data object Idle : DeviceLinkAuthState
    data object Starting : DeviceLinkAuthState
    data class Waiting(
        val code: String,
        val verificationUrl: String,
        val isCompleting: Boolean = false,
    ) : DeviceLinkAuthState
    data class Failed(val reason: DeviceLinkAuthFailure) : DeviceLinkAuthState
}

enum class DeviceLinkAuthFailure {
    Start,
    Expired,
    Complete,
}

object DeviceLinkAuthRepository {
    private const val maxConsecutivePollFailures = 3
    private const val maxPollAttempts = 120
    /** How long "Login approved. Finishing sign in…" may last before the screen shows the failure. */
    internal val completionDeadline: Duration = 30.seconds
    // Tuvora serves the approval page (nuvio-web /link -> /tv-login); upstream uses nuvio.tv/link.
    internal const val officialLinkUrl = "https://tuvora.co/link"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("DeviceLinkAuthRepository")
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<DeviceLinkAuthState>(DeviceLinkAuthState.Idle)
    val state: StateFlow<DeviceLinkAuthState> = _state.asStateFlow()
    private var activeJob: Job? = null

    @OptIn(ExperimentalUuidApi::class)
    fun start() {
        if (deviceLinkKeepsRunningSession(_state.value, sessionJobActive = activeJob?.isActive == true)) return

        activeJob?.cancel()
        activeJob = scope.launch {
            _state.value = DeviceLinkAuthState.Starting
            val configuration = ServerConfigurationRepository.active.value
            val nonce = Uuid.random().toString()
            try {
                val session = startSession(
                    configuration = configuration,
                    nonce = nonce,
                    deviceName = currentDeviceClientMetadata().deviceName,
                )
                _state.value = DeviceLinkAuthState.Waiting(
                    code = formatDeviceLinkCode(session.userCode),
                    verificationUrl = session.verificationUriComplete,
                )
                pollAndComplete(session, nonce)
            } catch (error: CancellationException) {
                throw error
            } catch (error: DeviceLinkAuthException) {
                log.w(error) { "Device link sign-in stopped" }
                _state.value = DeviceLinkAuthState.Failed(error.reason)
            } catch (error: Throwable) {
                log.w(error) { "Device link sign-in failed" }
                _state.value = DeviceLinkAuthState.Failed(DeviceLinkAuthFailure.Start)
            }
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        _state.value = DeviceLinkAuthState.Idle
    }

    private suspend fun startSession(
        configuration: ServerConfiguration,
        nonce: String,
        deviceName: String,
    ): DeviceLinkStartResponse {
        val params = deviceLinkStartParams(nonce, configuration.deviceLinkUrl(), deviceName)
        return SupabaseProvider.client.postgrest
            .rpc("start_device_login_session", params)
            .decodeList<DeviceLinkStartResponse>()
            .firstOrNull()
            ?.takeIf {
                it.deviceCode.isNotBlank() &&
                    it.userCode.isNotBlank() &&
                    it.verificationUriComplete.isNotBlank()
            }
            ?: throw DeviceLinkAuthException(DeviceLinkAuthFailure.Start)
    }

    private suspend fun pollAndComplete(session: DeviceLinkStartResponse, nonce: String) {
        var pollAttempts = 0
        var consecutiveFailures = 0
        val intervalMillis = session.pollIntervalSeconds.coerceIn(2, 10) * 1_000L

        while (currentCoroutineContext().isActive && pollAttempts < maxPollAttempts) {
            delay(intervalMillis)
            pollAttempts += 1
            val poll = try {
                val params = buildJsonObject {
                    put("p_code", session.deviceCode)
                    put("p_device_nonce", nonce)
                }
                SupabaseProvider.client.postgrest
                    .rpc("poll_tv_login_session", params)
                    .decodeList<DeviceLinkPollResponse>()
                    .firstOrNull()
                    ?: throw DeviceLinkAuthException(DeviceLinkAuthFailure.Complete)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                consecutiveFailures += 1
                if (consecutiveFailures >= maxConsecutivePollFailures) throw error
                continue
            }
            consecutiveFailures = 0

            when (poll.status.trim().lowercase()) {
                "pending" -> Unit
                "approved" -> {
                    _state.value = DeviceLinkAuthState.Waiting(
                        code = formatDeviceLinkCode(session.userCode),
                        verificationUrl = session.verificationUriComplete,
                        isCompleting = true,
                    )
                    val failure = completeDeviceLinkWithin(
                        deadline = completionDeadline,
                        workScope = scope,
                        onFailure = { error -> log.w(error) { "Device link sign-in could not finish" } },
                    ) {
                        completeSession(session.deviceCode, nonce)
                    }
                    if (failure != null) throw DeviceLinkAuthException(failure)
                    // Signed in: AuthRepository's state has moved and the screen leaves on that. The
                    // job ends here, so a later start() (after a sign-out) gets a fresh code
                    // (deviceLinkKeepsRunningSession) instead of this finished one.
                    return
                }
                else -> throw DeviceLinkAuthException(DeviceLinkAuthFailure.Expired)
            }
        }

        throw DeviceLinkAuthException(DeviceLinkAuthFailure.Expired)
    }

    private suspend fun completeSession(deviceCode: String, nonce: String) {
        try {
            val payload = buildJsonObject {
                put("code", deviceCode)
                put("device_nonce", nonce)
            }
            val response = SupabaseProvider.client.functions.invoke("tv-logins-exchange", payload)
            val result = json.decodeFromString<DeviceLinkExchangeResponse>(response.bodyAsText())
            val user = result.user ?: SupabaseProvider.client.auth.retrieveUser(result.accessToken)
            val expiresIn = requireNotNull(result.expiresIn?.takeIf { it > 0L })
            SupabaseProvider.client.auth.importSession(
                UserSession(
                    accessToken = result.accessToken,
                    refreshToken = result.refreshToken,
                    expiresIn = expiresIn,
                    tokenType = result.tokenType?.takeIf { it.isNotBlank() } ?: "bearer",
                    user = user,
                ),
            )
            // The device may be on a local "continue without account" identity (Apple TV Settings >
            // Account > Sign in, DR-44; the phone's Settings sign-in). That marker makes AuthRepository
            // ignore every Supabase session, so the import alone never reached the app: the screen sat
            // on "Finishing sign in…" and the next launch was still local. Adopt the account explicitly.
            // An imported session that cannot be adopted (no user, or rejected on validation) must end
            // as a failure: the screen only leaves on an account, so returning quietly would hang it.
            if (!AuthRepository.adoptSignedInAccount()) {
                throw DeviceLinkAuthException(DeviceLinkAuthFailure.Complete)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw DeviceLinkAuthException(DeviceLinkAuthFailure.Complete, error)
        }
    }

    private fun ServerConfiguration.deviceLinkUrl(): String =
        if (isCustom) "${backendUrl.trimEnd('/')}/link" else officialLinkUrl
}

/**
 * Whether [DeviceLinkAuthRepository.start] keeps the current session rather than starting a new code:
 * only while that session's work is still running. A Starting/Waiting left behind by work that ended
 * (or was never cancelled after success) must not block a fresh start, or reopening the screen shows
 * the dead code forever.
 */
internal fun deviceLinkKeepsRunningSession(state: DeviceLinkAuthState, sessionJobActive: Boolean): Boolean =
    sessionJobActive && (state is DeviceLinkAuthState.Starting || state is DeviceLinkAuthState.Waiting)

/**
 * Runs the approved session's exchange + import within [deadline] (bounded-load rule): null when it
 * signed in, [DeviceLinkAuthFailure.Complete] when it failed or ran out of time. The work runs in
 * [workScope] and is awaited, so the deadline ends the wait even if the work ignores cancellation.
 * Cancellation of the caller is rethrown, never reported as a failure.
 */
internal suspend fun completeDeviceLinkWithin(
    deadline: Duration,
    workScope: CoroutineScope,
    onFailure: (Throwable) -> Unit = {},
    work: suspend () -> Unit,
): DeviceLinkAuthFailure? {
    val running = workScope.async { work() }
    return try {
        withTimeout(deadline) { running.await() }
        null
    } catch (timeout: TimeoutCancellationException) {
        running.cancel()
        onFailure(timeout)
        DeviceLinkAuthFailure.Complete
    } catch (cancelled: CancellationException) {
        running.cancel()
        // The caller left (Refresh QR, screen gone): not a failure. Anything else cancelled only the
        // work (an engine tearing its call down) and must still end the wait as a failure.
        currentCoroutineContext().ensureActive()
        onFailure(cancelled)
        DeviceLinkAuthFailure.Complete
    } catch (error: Throwable) {
        onFailure(error)
        DeviceLinkAuthFailure.Complete
    }
}

internal fun formatDeviceLinkCode(value: String): String {
    val normalized = value.uppercase().filter { it.isLetterOrDigit() }.take(6)
    return if (normalized.length <= 3) normalized else "${normalized.take(3)}-${normalized.drop(3)}"
}

@Serializable
private data class DeviceLinkStartResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri_complete") val verificationUriComplete: String,
    @SerialName("poll_interval_seconds") val pollIntervalSeconds: Int = 3,
)

@Serializable
private data class DeviceLinkPollResponse(
    val status: String,
)

@Serializable
private data class DeviceLinkExchangeResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("token_type") val tokenType: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val user: UserInfo? = null,
)

private class DeviceLinkAuthException(
    val reason: DeviceLinkAuthFailure,
    cause: Throwable? = null,
) : Exception(reason.name, cause)

/** start_device_login_session arguments. The device type is this build's platform token ("tvos" on Apple TV). */
internal fun deviceLinkStartParams(nonce: String, redirectBaseUrl: String, deviceName: String): JsonObject =
    buildJsonObject {
        put("p_device_nonce", nonce)
        put("p_redirect_base_url", redirectBaseUrl)
        put("p_device_name", deviceName)
        put("p_device_type", MOBILE_SYNC_PLATFORM)
    }

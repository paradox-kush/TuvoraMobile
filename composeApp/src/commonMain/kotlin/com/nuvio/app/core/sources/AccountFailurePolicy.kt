package com.nuvio.app.core.sources

import com.nuvio.app.core.network.TransportFailureKind
import com.nuvio.app.core.network.TransportFailures
import kotlinx.io.IOException

/**
 * Why an account-backend call (QR sign-in start, device setup RPCs) failed, in terms the user can act on.
 * Pure: no Android, no network. Transport failures are read by `is` checks along the cause chain (never by
 * class name: R8 renames classes in release builds), server answers by message, so it unit-tests without
 * the network. B220 ("No internet connection" on a box that was online) and B188 ("Could not
 * reach your account" for every failure) both came from collapsing these classes into one string.
 */
enum class AccountFailureKind {
    /** The device itself has no network (ConnectivityManager says so). */
    OFFLINE,
    /** The network is up but the Tuvora server could not be reached (DNS, refused, TLS, no route). */
    SERVER_UNREACHABLE,
    TIMEOUT,
    /** Session lapsed or was rejected (401/403, JWT expired): the user must sign in again. */
    SESSION_EXPIRED,
    /** The active profile has no row server-side yet (profile_not_found). */
    PROFILE_MISSING,
    /** The signed-in session is not the account owner (owner_required). */
    NOT_OWNER,
    RATE_LIMITED,
    /** The backend is missing a function/migration this build needs (404 / PGRST202). */
    SERVER_OUTDATED,
    SERVER_ERROR,
    /** This build has no backend URL/key baked in. */
    MISSING_CONFIG,
    /** Backend refuses anonymous sign-in, which QR sign-in needs for its first step. */
    ANONYMOUS_DISABLED,
    UNKNOWN,
}

object AccountFailurePolicy {
    /**
     * @param online `true`/`false` from the connectivity service, `null` when unknown.
     * @param configured whether the build carries a backend URL and key.
     */
    fun classify(error: Throwable, online: Boolean? = null, configured: Boolean = true): AccountFailureKind {
        if (!configured) return AccountFailureKind.MISSING_CONFIG
        val chain = TransportFailures.causeChain(error)
        val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
        // Types by `is` check, never by class name: R8 renames Ktor/kotlinx/java classes in release builds.
        val timeoutType = TransportFailures.chainHas(error, TransportFailureKind.TIMEOUT)
        val transportType = TransportFailures.kindInChain(error) != null || chain.any { it is IOException }

        return when {
            "profile_not_found" in text -> AccountFailureKind.PROFILE_MISSING
            "owner_required" in text -> AccountFailureKind.NOT_OWNER
            "anonymous sign-ins are disabled" in text || "anonymous_provider_disabled" in text ->
                AccountFailureKind.ANONYMOUS_DISABLED
            "rate limit" in text || "too many requests" in text || "over_request_rate_limit" in text ||
                Regex("""\b429\b""").containsMatchIn(text) -> AccountFailureKind.RATE_LIMITED
            "jwt expired" in text || "invalid jwt" in text || "pgrst301" in text || "42501" in text ||
                "not authenticated" in text || "invalid refresh token" in text ||
                "refresh_token_not_found" in text || "session_not_found" in text ||
                Regex("""\b(401|403)\b""").containsMatchIn(text) || "unauthorized" in text ->
                AccountFailureKind.SESSION_EXPIRED
            "pgrst202" in text || "could not find the function" in text ||
                Regex("""\b404\b""").containsMatchIn(text) -> AccountFailureKind.SERVER_OUTDATED
            // The message half stays as a fallback the types cannot replace: supabase-kt rethrows every
            // transport failure except HttpRequestTimeoutException as its own HttpRequestException(message)
            // WITHOUT the cause, so a Ktor socket/connect timeout reaches here as "...timeout has expired...".
            timeoutType || "timed out" in text || "timeout" in text -> AccountFailureKind.TIMEOUT
            Regex("""\b5\d\d\b""").containsMatchIn(text) && "http" in text -> AccountFailureKind.SERVER_ERROR
            // Any IOException (kotlinx.io = java.io on the JVM; Darwin's engine failure; supabase-kt's
            // HttpRequestException) is a transport failure; the platform hook adds non-IOException types
            // such as java.nio's UnresolvedAddressException (Ktor CIO).
            transportType ||
                "unable to resolve host" in text || "connection refused" in text || "connect failed" in text ->
                if (online == false) AccountFailureKind.OFFLINE else AccountFailureKind.SERVER_UNREACHABLE
            "400" in text -> AccountFailureKind.SERVER_ERROR
            else -> AccountFailureKind.UNKNOWN
        }
    }
}

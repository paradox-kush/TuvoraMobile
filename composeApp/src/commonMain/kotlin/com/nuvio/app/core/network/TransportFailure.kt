package com.nuvio.app.core.network

import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.TimeoutCancellationException

/** What kind of transport failure an exception is, independent of the platform that threw it. */
enum class TransportFailureKind {
    TIMEOUT,
    /** TLS handshake / certificate failure. */
    TLS,
    /** Host not found, or the connection was refused / had no route. */
    UNREACHABLE,
    /** An open connection was closed or reset under the request. */
    CONNECTION_LOST,
}

/**
 * Classifies transport failures by `is` checks against the real types. Never by class NAME: Android
 * release builds run R8, which renames Ktor, kotlinx and app classes, so a `simpleName` match silently
 * stops matching (the old `AccountFailurePolicy.hasType` only worked because timeout messages happen to
 * say "timeout"). Platform-only types (java.net / javax.net.ssl on the JVM, NSURLError on Apple) go
 * through [platformTransportFailureKind].
 */
object TransportFailures {
    /** This one throwable, without walking its causes. Null when it is not a recognised transport failure. */
    fun kindOf(error: Throwable): TransportFailureKind? = when (error) {
        // Ktor's own timeout types exist on every platform (on the JVM SocketTimeoutException IS java.net's).
        is HttpRequestTimeoutException, is ConnectTimeoutException, is SocketTimeoutException,
        is TimeoutCancellationException -> TransportFailureKind.TIMEOUT
        else -> platformTransportFailureKind(error) ?: when (error) {
            is ClosedByteChannelException -> TransportFailureKind.CONNECTION_LOST
            else -> null
        }
    }

    /** The first recognised kind along the cause chain (bounded, cycle-safe), outermost first. */
    fun kindInChain(error: Throwable): TransportFailureKind? =
        causeChain(error).firstNotNullOfOrNull(::kindOf)

    /** True when any throwable along the cause chain is of [kind]. */
    fun chainHas(error: Throwable, kind: TransportFailureKind): Boolean =
        causeChain(error).any { kindOf(it) == kind }

    fun causeChain(error: Throwable): List<Throwable> =
        generateSequence(error) { it.cause?.takeIf { c -> c !== it } }.take(MAX_CHAIN).toList()

    private const val MAX_CHAIN = 8
}

/**
 * The platform's own transport exception types, by `is` check. Null when the platform has nothing more
 * specific than the common pass in [TransportFailures.kindOf].
 */
internal expect fun platformTransportFailureKind(error: Throwable): TransportFailureKind?

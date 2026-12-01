package com.nuvio.app.core.network

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorClientCertificateRejected
import platform.Foundation.NSURLErrorClientCertificateRequired
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorServerCertificateHasBadDate
import platform.Foundation.NSURLErrorServerCertificateHasUnknownRoot
import platform.Foundation.NSURLErrorServerCertificateNotYetValid
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import platform.Foundation.NSURLErrorTimedOut

/**
 * Ktor's Darwin engine wraps the NSURLSession failure: read its NSURLError code (iPhone, iPad and, through
 * tvosCore, Apple TV). NSURLErrorNotConnectedToInternet is deliberately NOT mapped: the device is offline,
 * not the server unreachable; callers that care already know connectivity.
 */
internal actual fun platformTransportFailureKind(error: Throwable): TransportFailureKind? = when (error) {
    is DarwinHttpRequestException -> {
        val ns = error.origin
        if (ns.domain != NSURLErrorDomain) null else when (ns.code) {
            NSURLErrorTimedOut -> TransportFailureKind.TIMEOUT
            NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorCannotConnectToHost ->
                TransportFailureKind.UNREACHABLE
            NSURLErrorNetworkConnectionLost -> TransportFailureKind.CONNECTION_LOST
            in TLS_CODES -> TransportFailureKind.TLS
            else -> null
        }
    }
    else -> null
}

private val TLS_CODES: Set<Long> = setOf(
    NSURLErrorSecureConnectionFailed,
    NSURLErrorServerCertificateHasBadDate,
    NSURLErrorServerCertificateUntrusted,
    NSURLErrorServerCertificateHasUnknownRoot,
    NSURLErrorServerCertificateNotYetValid,
    NSURLErrorClientCertificateRejected,
    NSURLErrorClientCertificateRequired,
)

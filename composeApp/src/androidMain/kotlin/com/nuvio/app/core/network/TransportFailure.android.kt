package com.nuvio.app.core.network

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.ClosedChannelException
import java.nio.channels.UnresolvedAddressException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/**
 * java.net / javax.net.ssl types by `is` check (OkHttp throws these). A bare `SocketException` is left
 * out on purpose: it covers both "connection reset" and unrelated socket errors, so callers that care read
 * the message for those.
 */
internal actual fun platformTransportFailureKind(error: Throwable): TransportFailureKind? = when (error) {
    is SocketTimeoutException -> TransportFailureKind.TIMEOUT
    is SSLException, is CertificateException, is CertPathValidatorException -> TransportFailureKind.TLS
    is UnknownHostException, is UnresolvedAddressException, is ConnectException, is NoRouteToHostException,
    is PortUnreachableException -> TransportFailureKind.UNREACHABLE
    is ClosedChannelException -> TransportFailureKind.CONNECTION_LOST
    else -> null
}

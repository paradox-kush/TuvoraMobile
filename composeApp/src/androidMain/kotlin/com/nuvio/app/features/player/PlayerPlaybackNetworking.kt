package com.nuvio.app.features.player

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.nuvio.app.core.diagnostics.SentryNetworkBreadcrumbInterceptor
import com.nuvio.app.core.network.IPv4FirstDns
import com.nuvio.app.core.contracts.PlaybackTrustHosts
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.features.streams.PlaybackTlsClass
import com.nuvio.app.features.streams.PlaybackTlsPolicy
import io.ktor.http.Url
import okhttp3.Call
import com.nuvio.app.core.network.NetworkErrorInterceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

internal object PlayerPlaybackNetworking {
    internal const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val DEFAULT_STREAM_HEADERS = mapOf(
        "User-Agent" to DEFAULT_USER_AGENT,
    )

    /** Certificate checks off. Reachable ONLY through [PanelFallbackCallFactory], for hosts [PlaybackTlsPolicy] calls PermissivePanel. */
    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val permissiveHostnameVerifier = HostnameVerifier { _, _ -> true }

    internal const val FALLBACK_USER_AGENT = UserAgentFallbackPolicy.FALLBACK_USER_AGENT
    internal val UA_REJECTION_CODES = UserAgentFallbackPolicy.REJECTION_CODES
    private const val FALLBACK_UA_HOSTS_MAX = 64

    /**
     * Hosts that rejected a browser (Mozilla) User-Agent with 428/403 and accepted
     * [FALLBACK_USER_AGENT]. Kept in memory only (never persisted) so later range/segment
     * requests and libmpv loads skip the failing browser-UA attempt. Bounded in size.
     */
    private val fallbackUaHosts: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private object FallbackUserAgentTag

    internal val userAgentFallbackInterceptor: Interceptor = UserAgentFallbackInterceptor()

    private val permissiveSslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
    }

    private fun baseClientBuilder(): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .dns(IPv4FirstDns())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(userAgentFallbackInterceptor)
            .addInterceptor(NetworkErrorInterceptor())
            .addInterceptor(SentryNetworkBreadcrumbInterceptor())

    /** Normal system validation and hostname verification: what every host gets unless the policy says otherwise. */
    private val strictPlaybackHttpClient: OkHttpClient by lazy { baseClientBuilder().build() }

    /**
     * Shared playback pool for side clients (upstream: AutoSync container-index range reads).
     * Fork TLS policy: this is the STRICT client; certificate checks are relaxed only through
     * [PanelFallbackCallFactory] for hosts [PlaybackTlsPolicy] classifies PermissivePanel, never here.
     */
    internal val playbackHttpClient: OkHttpClient get() = strictPlaybackHttpClient

    private val permissivePlaybackHttpClient: OkHttpClient by lazy {
        strictPlaybackHttpClient.newBuilder()
            .sslSocketFactory(permissiveSslContext.socketFactory, trustAllManager)
            .hostnameVerifier(permissiveHostnameVerifier)
            .build()
    }

    /**
     * The device's default network changed ([PlaybackNetworkSwitchPolicy]). Every playback client is a
     * `newBuilder()` of [strictPlaybackHttpClient], so they all share its connection pool and dispatcher: one
     * flush covers the player, the permissive panel client and the live pause capture.
     */
    internal val connectionPool: PlaybackConnectionPool = object : PlaybackConnectionPool {
        override fun releaseIdle() {
            strictPlaybackHttpClient.connectionPool.evictAll()
        }

        // Media3 maps the aborted read to a load error and its retry re-opens at the same byte, on the new
        // network. Loopback reads (the live pause relay) are not on any network and are left alone.
        override fun cancelInFlight() {
            strictPlaybackHttpClient.dispatcher.runningCalls()
                .filterNot { isLoopbackHost(it.request().url.host.trim('[', ']')) }
                .forEach { it.cancel() }
        }
    }

    /** The class of [host] for the live app: panel hosts of the user's IPTV providers, minus any media-server host. */
    internal fun tlsClassOf(host: String): PlaybackTlsClass = PlaybackTlsPolicy.classify(
        host = host,
        isPanelHost = PlaybackTrustHosts::isPanelHost,
        isMediaServerHost = ::isMediaServerHost,
    )

    /** A host of one of the user's signed-in media servers (Jellyfin / Emby / Plex / Silo). */
    private fun isMediaServerHost(candidate: String): Boolean = runCatching {
        ServerRepository.uiState.value.connections.any { connection ->
            runCatching { Url(connection.address).host }.getOrNull()?.let(PlaybackTlsPolicy::normalize) == candidate
        }
    }.getOrDefault(false)

    /** The source-level decision for libmpv, which has no interceptor: [url]'s host, its headers, the single-use flag. */
    internal fun userAgentFallbackAllowedFor(url: String, headers: Map<String, String>, singleUseLink: Boolean): Boolean {
        if (singleUseLink) return false
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return userAgentFallbackAllowed(host, headers)
    }

    /**
     * Fork guard on upstream's 403/428 second-agent retry ([UserAgentFallbackPolicy]): never for an IPTV panel or
     * stream host, a media server, a request carrying credentials, or a playlist-DNS stream (`Host` header). Single-use
     * links never reach it: [playerCallFactory] removes the interceptor from their client.
     */
    private fun userAgentFallbackAllowed(host: String, headers: Map<String, String>): Boolean =
        UserAgentFallbackPolicy.allowed(
            host = host,
            singleUseLink = false,
            playlistDnsInUse = UserAgentFallbackPolicy.playlistDnsInUse(headers),
            carriesCredentials = UserAgentFallbackPolicy.carriesCredentials(headers),
            isPanelHost = PlaybackTrustHosts::isPanelHost,
            isMediaServerHost = ::isMediaServerHost,
        )

    private fun playbackCallFactory(configure: OkHttpClient.Builder.() -> Unit = {}): Call.Factory =
        PanelFallbackCallFactory(
            strict = strictPlaybackHttpClient.newBuilder().apply(configure).build(),
            permissive = permissivePlaybackHttpClient.newBuilder().apply(configure).build(),
            classify = ::tlsClassOf,
        )

    private fun loopbackConfigure(): OkHttpClient.Builder.() -> Unit = {
        addInterceptor { chain ->
            val request = chain.request()
            val requestChain = if (isLoopbackHost(request.url.host)) {
                chain.withReadTimeout(65, TimeUnit.SECONDS)
            } else {
                chain
            }
            requestChain.proceed(request)
        }
    }

    /**
     * The one place that decides how a playback request is sent: retry policy, the loopback long read timeout and
     * the same-host Authorization re-injection. The player and the live pause capture both go through it, so a
     * capture never behaves differently from the player it replaces.
     */
    private fun playerCallFactory(
        requestHeaders: Map<String, String>,
        loopback: Boolean,
        retryConnectionFailures: Boolean,
        /** Lower-case names, beyond Cookie/Authorization, that must not leave the original host (B259 origin-bound set). */
        extraOriginBoundNames: Set<String> = emptySet(),
    ): Call.Factory {
        val authorization = requestHeaders.headerValue("Authorization")
        val scopedNames = PlaybackCredentialScope.CREDENTIAL_HEADERS + extraOriginBoundNames
        val carriesCredentials = requestHeaders.keys.any { it.lowercase() in scopedNames }
        return playbackCallFactory {
            if (!retryConnectionFailures) retryOnConnectionFailure(false)
            // A single-use link never gets upstream's second-agent retry: the first open spent the token.
            if (!UserAgentFallbackPolicy.allowed(
                    host = null,
                    singleUseLink = !retryConnectionFailures,
                    playlistDnsInUse = false,
                    carriesCredentials = false,
                    isPanelHost = { false },
                    isMediaServerHost = { false },
                )
            ) {
                interceptors().removeAll { it is UserAgentFallbackInterceptor }
            }
            if (loopback) loopbackConfigure()(this)
            // Innermost application interceptor: sees the final answer after redirects and decompression.
            addInterceptor(PlaybackResponseSniffer)
            if (carriesCredentials) {
                addNetworkInterceptor { chain ->
                    val request = chain.request()
                    // Credentials ride only to a credential-safe hop of the original request (same host, no
                    // https -> http downgrade: PlaybackCredentialScope). OkHttp itself drops only Authorization on
                    // a cross-host redirect and forwards a Cookie set as a default header to ANY redirect target,
                    // so both are stripped here on an unsafe hop, with every other origin-bound header the caller
                    // named (B259: a Stalker portal's Referer/Origin too; its mac cookie and token must never reach
                    // the CDN its portal redirects to). On a safe hop a dropped Authorization is re-injected, as before.
                    val safeHop = PlaybackCredentialScope.isCredentialSafe(
                        chain.call().request().url.toString(), request.url.toString(),
                    )
                    val scoped = when {
                        !safeHop -> request.newBuilder().also { b -> request.headers.names().filter { it.lowercase() in scopedNames }.forEach { b.removeHeader(it) } }.build()
                        authorization != null && request.header("Authorization") == null ->
                            request.newBuilder().header("Authorization", authorization).build()
                        else -> request
                    }
                    chain.proceed(scoped)
                }
            }
        }
    }

    /**
     * The stream's call stack and the default request headers it is opened with: [defaultHeaders] plus the
     * origin-bound ones, whose names the hop interceptor strips on any hop that is not credential-safe. Split out so
     * a host test drives exactly what the Media3 data source uses.
     */
    internal fun streamRequestSetup(
        defaultHeaders: Map<String, String>,
        originBoundHeaders: Map<String, String>,
        useLongReadTimeout: Boolean,
        retryConnectionFailures: Boolean,
    ): Pair<Call.Factory, Map<String, String>> {
        val bound = sanitizeHeaders(originBoundHeaders)
        val requestHeaders = sanitizeHeaders(defaultHeaders + bound)
        val client = playerCallFactory(
            requestHeaders,
            loopback = useLongReadTimeout,
            retryConnectionFailures = retryConnectionFailures,
            extraOriginBoundNames = bound.keys.map { it.lowercase() }.toSet(),
        )
        return client to requestHeaders
    }

    fun createHttpDataSourceFactory(
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
        /** False for a single-use link (LiveLinkReconnectPolicy): a silent OkHttp re-send would re-open a spent URL. */
        retryConnectionFailures: Boolean = true,
        /**
         * B259: credentials bound to the stream's origin (a Stalker portal's Cookie / Bearer / Referer / Origin). Sent on
         * the first request and on every credential-safe redirect hop; the interceptor strips all of them on a hop that
         * leaves the host or downgrades https -> http.
         */
        originBoundHeaders: Map<String, String> = emptyMap(),
    ): DataSource.Factory {
        val (client, requestHeaders) = streamRequestSetup(defaultHeaders, originBoundHeaders, useLongReadTimeout, retryConnectionFailures)

        return OkHttpDataSource.Factory(client).apply {
            setDefaultRequestProperties(requestHeaders)
            if (requestHeaders.headerValue("User-Agent") == null) {
                setUserAgent(DEFAULT_USER_AGENT)
            }
        }
    }

    /**
     * The playback stack for the live pause capture (same DNS, TLS policy, timeouts and Sentry breadcrumbs as the
     * player). [retryConnectionFailures] false for a single-use link: a silent OkHttp re-send would re-open a spent URL.
     */
    fun captureCallFactory(url: String, headers: Map<String, String>, retryConnectionFailures: Boolean): Call.Factory =
        playerCallFactory(
            sanitizeHeaders(headers),
            loopback = runCatching { isLoopbackHost(java.net.URI(url).host.orEmpty().trim('[', ']')) }.getOrDefault(false),
            retryConnectionFailures = retryConnectionFailures,
        )

    /** The request headers the player would send for [headers]: sanitised, with the default User-Agent when none is set. */
    fun captureHeaders(headers: Map<String, String>): Map<String, String> = withDefaultUserAgent(headers)

    fun createDataSourceFactory(
        context: Context,
        defaultHeaders: Map<String, String> = emptyMap(),
        useLongReadTimeout: Boolean = false,
    ): DataSource.Factory {
        return DefaultDataSource.Factory(
            context,
            createHttpDataSourceFactory(defaultHeaders, useLongReadTimeout),
        )
    }

    fun openConnection(
        url: String,
        headers: Map<String, String>,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        range: String? = null,
    ): HttpURLConnection {
        val mergedHeaders = withDefaultUserAgent(headers)
        val initialHost = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
        if (initialHost == null || !userAgentFallbackAllowed(initialHost, mergedHeaders)) {
            return newConnection(url, mergedHeaders, method, connectTimeoutMs, readTimeoutMs, range)
        }
        val startedFromCache = initialHost != null &&
            initialHost in fallbackUaHosts &&
            isBrowserUserAgent(mergedHeaders.headerValue("User-Agent"))
        val firstHeaders = if (startedFromCache) withFallbackUserAgent(mergedHeaders) else mergedHeaders
        val connection = newConnection(url, firstHeaders, method, connectTimeoutMs, readTimeoutMs, range)
        val responseCode = runCatching { connection.responseCode }.getOrNull()
        if (startedFromCache) {
            if (responseCode !in UA_REJECTION_CODES) return connection
            fallbackUaHosts.remove(initialHost)
            connection.disconnect()
            return newConnection(url, mergedHeaders, method, connectTimeoutMs, readTimeoutMs, range)
        }
        val rejected = responseCode in UA_REJECTION_CODES &&
            isBrowserUserAgent(mergedHeaders.headerValue("User-Agent"))
        if (!rejected) return connection
        val rejectedHost = runCatching { connection.url?.host?.lowercase(Locale.ROOT) }.getOrNull() ?: initialHost
        connection.disconnect()
        val retryConnection = newConnection(
            url = url,
            mergedHeaders = withFallbackUserAgent(mergedHeaders),
            method = method,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            range = range,
        )
        val retryCode = runCatching { retryConnection.responseCode }.getOrNull()
        if (retryCode != null && retryCode in 200..299 && rejectedHost != null) {
            rememberFallbackUserAgentHostName(rejectedHost)
        }
        return retryConnection
    }

    private fun newConnection(
        url: String,
        mergedHeaders: Map<String, String>,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        range: String?,
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = method
            setRequestProperty("User-Agent", mergedHeaders.headerValue("User-Agent") ?: DEFAULT_USER_AGENT)
            mergedHeaders.forEach { (key, value) ->
                if (key.equals("Range", ignoreCase = true)) return@forEach
                if (key.equals("User-Agent", ignoreCase = true)) return@forEach
                setRequestProperty(key, value)
            }
            range?.let { setRequestProperty("Range", it) }
        }
    }

    internal fun isBrowserUserAgent(userAgent: String?): Boolean =
        UserAgentFallbackPolicy.isBrowserUserAgent(userAgent)

    internal fun effectiveUserAgent(headers: Map<String, String>): String =
        headers.headerValue("User-Agent")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_USER_AGENT

    internal fun withFallbackUserAgent(headers: Map<String, String>): Map<String, String> {
        val updated = LinkedHashMap<String, String>(headers.size + 1)
        headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) {
                updated[key] = value
            }
        }
        updated["User-Agent"] = FALLBACK_USER_AGENT
        return updated
    }

    internal fun shouldRetryWithFallbackUserAgent(
        httpStatus: Int?,
        headers: Map<String, String>,
        alreadyRetried: Boolean,
    ): Boolean = UserAgentFallbackPolicy.shouldRetry(httpStatus, effectiveUserAgent(headers), alreadyRetried)

    internal fun resolvePlaybackHeadersForUrl(
        url: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        if (!isFallbackUserAgentHost(url)) return headers
        if (!isBrowserUserAgent(effectiveUserAgent(headers))) return headers
        return withFallbackUserAgent(headers)
    }

    internal fun isFallbackUserAgentHost(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return false
        return host in fallbackUaHosts
    }

    internal fun rememberFallbackUserAgentHost(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
        rememberFallbackUserAgentHostName(host)
    }

    internal fun forgetFallbackUserAgentHost(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return
        fallbackUaHosts.remove(host)
    }

    private fun rememberFallbackUserAgentHostName(host: String) {
        if (isLoopbackHost(host)) return
        if (fallbackUaHosts.size >= FALLBACK_UA_HOSTS_MAX) fallbackUaHosts.clear()
        fallbackUaHosts.add(host)
    }

    internal fun clearFallbackUserAgentHostsForTest() {
        fallbackUaHosts.clear()
    }

    private fun withFallbackUserAgent(request: Request): Request =
        request.newBuilder()
            .header("User-Agent", FALLBACK_USER_AGENT)
            .tag(FallbackUserAgentTag::class.java, FallbackUserAgentTag)
            .build()

    internal class UserAgentFallbackInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val requestHeaders = request.headers.names().associateWith { request.header(it).orEmpty() }
            if (!userAgentFallbackAllowed(request.url.host, requestHeaders)) return chain.proceed(request)
            val initialUa = request.header("User-Agent")
            val initialHost = request.url.host.lowercase(Locale.ROOT)
            if (isBrowserUserAgent(initialUa) && initialHost in fallbackUaHosts) {
                val cachedResponse = chain.proceed(withFallbackUserAgent(request))
                if (cachedResponse.code !in UA_REJECTION_CODES) {
                    return cachedResponse
                }
                fallbackUaHosts.remove(initialHost)
                cachedResponse.close()
                return chain.proceed(request)
            }

            val response = chain.proceed(request)
            val sentUa = initialUa ?: response.networkResponse?.request?.header("User-Agent")
            if (response.code !in UA_REJECTION_CODES || !isBrowserUserAgent(sentUa)) {
                return response
            }

            val rejectedHost = response.request.url.host.lowercase(Locale.ROOT)
            response.close()
            val retry = chain.proceed(withFallbackUserAgent(request))
            if (retry.isSuccessful) {
                rememberFallbackUserAgentHostName(rejectedHost)
            }
            return retry
        }
    }

    private fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapNotNull { (rawKey, rawValue) ->
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isBlank() || value.isBlank() || key.equals("Range", ignoreCase = true)) {
                null
            } else {
                key to value
            }
        }.toMap()

    private fun isLoopbackHost(host: String): Boolean = when (host.lowercase(Locale.ROOT)) {
        "127.0.0.1", "localhost", "::1", "[::1]" -> true
        else -> false
    }

    private fun withDefaultUserAgent(headers: Map<String, String>): Map<String, String> {
        val sanitized = sanitizeHeaders(headers)
        if (sanitized.headerValue("User-Agent") != null) return sanitized
        return DEFAULT_STREAM_HEADERS + sanitized
    }

    private fun Map<String, String>.headerValue(name: String): String? =
        entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value
}

/**
 * Notes what each playback response looks like in [PlaybackResponseLedger] (classes only: the Content-Type and the
 * shape of its first [PlaybackResponseLedger.HEAD_BYTES] bytes). It peeks, never consumes: the player reads the same
 * bytes. No extra request is ever made. A redirect hop is not an answer; a failed peek notes nothing and the player
 * meets the same failure on its own read.
 */
internal object PlaybackResponseSniffer : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.code in 300..399) return response
        val head = try {
            response.peekBody(PlaybackResponseLedger.HEAD_BYTES).bytes()
        } catch (_: java.io.IOException) {
            return response
        }
        PlaybackResponseLedger.shared.note(System.currentTimeMillis(), response.header("Content-Type"), head)
        return response
    }
}

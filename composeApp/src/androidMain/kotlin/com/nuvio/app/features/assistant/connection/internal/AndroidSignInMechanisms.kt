package com.nuvio.app.features.assistant.connection.internal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.BrowserLauncher
import com.nuvio.app.features.assistant.connection.api.JwsSignatureVerifier
import com.nuvio.app.features.assistant.connection.api.LoopbackCallback
import com.nuvio.app.features.assistant.connection.api.LoopbackListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec

internal object AndroidAuthCrypto : AuthCrypto {
    private val random = SecureRandom()
    override fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)
    override fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
}

/** RS256 through the platform's own `Signature` (SHA256withRSA, available on every API level). */
internal object AndroidJwsVerifier : JwsSignatureVerifier {
    override fun verifyRs256(signingInput: ByteArray, signature: ByteArray, modulus: ByteArray, exponent: ByteArray): Boolean = try {
        val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(BigInteger(1, modulus), BigInteger(1, exponent)))
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(signingInput)
            verify(signature)
        }
    } catch (_: Exception) {
        false
    }
}

/**
 * Opens the authorize URL in a Custom Tab (`androidx.browser`: the user's own browser, a tab that belongs to our task,
 * never an embedded web view). `CustomTabsIntent.launchUrl(Context, Uri)` is the documented launch call
 * (developer.android.com/reference/androidx/browser/customtabs/CustomTabsIntent). From the visible [activity] when
 * there is one; else from the application context with NEW_TASK. When no browser can handle it, falls back to nothing:
 * false means "BrowserUnavailable".
 */
internal class CustomTabBrowserLauncher(
    private val appContext: Context,
    private val activity: () -> Activity?,
) : BrowserLauncher {
    override fun open(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val uri = Uri.parse(url)
        return try {
            val host = activity()
            val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
            if (host != null) {
                tab.launchUrl(host, uri)
            } else {
                tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                tab.launchUrl(appContext, uri)
            }
            true
        } catch (_: Exception) { // ActivityNotFoundException: no browser installed or enabled
            false
        }
    }
}

/** Keeps the process alive while the person is in the browser (a `shortService` foreground service). */
internal interface SignInKeepAlive {
    fun start()
    fun stop()
    /** Suspends until the keep-alive holds the process (or there is nothing to wait for). Callers bound it. */
    suspend fun awaitStarted() {}
}

/**
 * The redirect target `http://127.0.0.1:1455/auth/callback` on a plain [ServerSocket] bound to loopback only.
 * [keepAlive] starts when the socket is bound and stops on dispose, so the process (and this socket) survives while
 * the browser is in front. The HTTP answers come from the shared [LoopbackHttp], so Android and iOS behave alike.
 */
internal class AndroidLoopbackListener(
    private val keepAlive: SignInKeepAlive,
    private val port: Int = Siwc.PORT,
    private val path: String = Siwc.CALLBACK_PATH,
) : LoopbackListener {
    override fun bind(): Result<LoopbackCallback> = runCatching {
        val server = ServerSocket()
        try {
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8)
        } catch (e: Exception) {
            runCatching { server.close() }
            throw e
        }
        keepAlive.start()
        Bound(server, path, keepAlive)
    }

    private class Bound(private val server: ServerSocket, private val path: String, private val keepAlive: SignInKeepAlive) : LoopbackCallback {
        private val result = CompletableDeferred<Map<String, String>>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        init {
            scope.launch {
                while (isActive && !server.isClosed && !result.isCompleted) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching { socket.use { handle(it) } }
                }
            }
        }

        private fun handle(socket: Socket) {
            socket.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
            val requestLine = reader.readLine().orEmpty()
            var headerBytes = requestLine.length
            while (true) {
                val header = reader.readLine() ?: break
                headerBytes += header.length
                if (header.isEmpty() || headerBytes > 16_384) break
            }
            val decision = LoopbackHttp.decide(requestLine, path)
            socket.getOutputStream().apply { write(LoopbackHttp.responseBytes(decision)); flush() }
            if (decision is LoopbackHttp.Decision.Callback) result.complete(decision.query)
        }

        override suspend fun await(): Map<String, String> = result.await()

        override suspend fun ready() = keepAlive.awaitStarted()

        override fun dispose() {
            runCatching { server.close() }
            result.cancel()
            scope.cancel()
            keepAlive.stop()
        }
    }
}

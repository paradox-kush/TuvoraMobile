package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.connection.Rs256Vector
import com.nuvio.app.features.assistant.connection.internal.AndroidAuthCrypto
import com.nuvio.app.features.assistant.connection.internal.AndroidJwsVerifier
import com.nuvio.app.features.assistant.connection.internal.AndroidLoopbackListener
import com.nuvio.app.features.assistant.connection.internal.SignInKeepAlive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidSignInMechanismsTest {
    private fun verify(message: String = Rs256Vector.MESSAGE, signature: ByteArray = Rs256Vector.hex(Rs256Vector.SIGNATURE_HEX)) =
        AndroidJwsVerifier.verifyRs256(
            message.encodeToByteArray(), signature, Rs256Vector.hex(Rs256Vector.MODULUS_HEX), Rs256Vector.hex(Rs256Vector.EXPONENT_HEX),
        )

    @Test
    fun `RS256 accepts the OpenSSL vector and refuses a changed message or signature`() {
        assertTrue(verify())
        assertFalse(verify(message = "header.payloaD"))
        assertFalse(verify(signature = Rs256Vector.hex(Rs256Vector.SIGNATURE_HEX).also { it[5] = (it[5].toInt() xor 1).toByte() }))
    }

    @Test
    fun `SHA-256 of abc is the standard digest`() {
        assertContentEquals(
            Rs256Vector.hex("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
            AndroidAuthCrypto.sha256("abc".encodeToByteArray()),
        )
    }

    private class Keep : SignInKeepAlive {
        var started = 0
        var stopped = 0
        override fun start() { started++ }
        override fun stop() { stopped++ }
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    @Test
    fun `the loopback answers 404 to favicon then returns the callback query and stops the keep alive on dispose`() = runBlocking {
        val port = freePort()
        val keep = Keep()
        val callback = AndroidLoopbackListener(keep, port).bind().getOrThrow()
        assertEquals(1, keep.started, "the service starts when the socket is bound")

        val miss = URL("http://127.0.0.1:$port/favicon.ico").openConnection() as HttpURLConnection
        assertEquals(404, miss.responseCode)

        val hit = URL("http://127.0.0.1:$port/auth/callback?code=abc&state=xyz").openConnection() as HttpURLConnection
        assertEquals(200, hit.responseCode)
        assertTrue(hit.inputStream.readBytes().decodeToString().contains("return to Tuvora"))

        val query = withTimeout(5_000) { callback.await() }
        assertEquals(mapOf("code" to "abc", "state" to "xyz"), query)
        callback.dispose()
        assertEquals(1, keep.stopped)
    }

    @Test
    fun `a taken port is a failed bind and never starts the service`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { taken ->
            val keep = Keep()
            assertTrue(AndroidLoopbackListener(keep, taken.localPort).bind().isFailure)
            assertEquals(0, keep.started)
        }
    }
}

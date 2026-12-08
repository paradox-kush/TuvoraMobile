package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.ApplePairingCrypto
import com.nuvio.app.features.assistant.api.ApplePairingCryptoBridge
import com.nuvio.app.features.assistant.api.StoredCard
import com.nuvio.app.features.assistant.api.StoredCardKind
import com.nuvio.app.features.assistant.api.StoredChat
import com.nuvio.app.features.assistant.api.StoredTurn
import com.nuvio.app.features.assistant.api.toByteArray
import com.nuvio.app.features.assistant.api.toNSData
import com.nuvio.app.features.assistant.connection.Rs256Vector
import com.nuvio.app.features.assistant.connection.internal.AppleBrowserSession
import com.nuvio.app.features.assistant.connection.internal.AppleLoopbackServer
import com.nuvio.app.features.assistant.connection.internal.IosAuthCrypto
import com.nuvio.app.features.assistant.connection.internal.IosBrowserLauncher
import com.nuvio.app.features.assistant.connection.internal.IosJwsVerifier
import com.nuvio.app.features.assistant.connection.internal.IosLoopbackListener
import com.nuvio.app.features.assistant.internal.FileBackedChatHistoryStore
import com.nuvio.app.features.assistant.internal.IosPrivateTextFiles
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What can run in the bare Kotlin/Native test binary on the simulator: the Kotlin halves (RS256 with Security.framework,
 * SHA-256, the file store, the loopback wiring, the NSData marshalling). The CryptoKit bridge is Swift and is checked
 * by ApplePairingCryptoTests.swift in iosAppTests (the golden vector); the Keychain needs an app host (see
 * MdbListPlatformPersistenceTest).
 */
class IosAssistantMechanismsTest {
    @Test
    fun rs256AcceptsTheOpenSslVectorAndRefusesChanges() {
        val modulus = Rs256Vector.hex(Rs256Vector.MODULUS_HEX)
        val exponent = Rs256Vector.hex(Rs256Vector.EXPONENT_HEX)
        val signature = Rs256Vector.hex(Rs256Vector.SIGNATURE_HEX)
        assertTrue(IosJwsVerifier.verifyRs256(Rs256Vector.MESSAGE.encodeToByteArray(), signature, modulus, exponent))
        assertFalse(IosJwsVerifier.verifyRs256("header.payloaD".encodeToByteArray(), signature, modulus, exponent))
        val bad = signature.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }
        assertFalse(IosJwsVerifier.verifyRs256(Rs256Vector.MESSAGE.encodeToByteArray(), bad, modulus, exponent))
    }

    @Test
    fun sha256OfAbcIsTheStandardDigestAndRandomIsFresh() {
        assertContentEquals(
            Rs256Vector.hex("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
            IosAuthCrypto.sha256("abc".encodeToByteArray()),
        )
        assertEquals(48, IosAuthCrypto.secureRandomBytes(48).size)
        assertFalse(IosAuthCrypto.secureRandomBytes(32).contentEquals(IosAuthCrypto.secureRandomBytes(32)))
    }

    @Test
    fun nsDataRoundTripsBytesIncludingEmpty() {
        val bytes = ByteArray(300) { it.toByte() }
        assertContentEquals(bytes, bytes.toNSData().toByteArray())
        assertEquals(0, ByteArray(0).toNSData().toByteArray().size)
    }

    private class RecordingBridge : ApplePairingCryptoBridge {
        var lastPeer: ByteArray? = null
        override fun generatePrivateScalar(): NSData = ByteArray(32) { 7 }.toNSData()
        override fun publicPoint(privateScalar: NSData): NSData? = (byteArrayOf(0x04) + ByteArray(64) { 1 }).toNSData()
        override fun agree(privateScalar: NSData, peerPublicPoint: NSData): NSData? {
            lastPeer = peerPublicPoint.toByteArray()
            return ByteArray(32) { 9 }.toNSData()
        }
        override fun hmacSha256(key: NSData, data: NSData): NSData = ByteArray(32) { 3 }.toNSData()
        override fun aesGcmSeal(key: NSData, nonce: NSData, aad: NSData, plaintext: NSData): NSData? = plaintext
        override fun aesGcmOpen(key: NSData, nonce: NSData, aad: NSData, sealed: NSData): NSData? = null
    }

    @Test
    fun theCryptoAdapterRefusesAMalformedPeerPointBeforeSwiftAndPassesAGoodOne() {
        val bridge = RecordingBridge()
        val crypto = ApplePairingCrypto(bridge) { ByteArray(it) }
        val pair = crypto.generateKeyPair()
        assertEquals(65, pair.publicKey.size)
        assertNull(crypto.agree(pair, ByteArray(10)))
        assertNull(crypto.agree(pair, ByteArray(65)))
        assertNull(bridge.lastPeer, "a bad point never reaches the bridge")
        assertEquals(32, crypto.agree(pair, pair.publicKey)!!.size)
        assertContentEquals(pair.publicKey, bridge.lastPeer)
        assertNull(crypto.aesGcmOpen(ByteArray(32), ByteArray(12), ByteArray(0), ByteArray(20)), "a failed open is null")
    }

    private class FakeBrowser : AppleBrowserSession {
        var opened: String? = null
        var closed = 0
        override fun open(url: String): Boolean { opened = url; return true }
        override fun close() { closed++ }
    }

    private class FakeServer(val bound: Boolean = true) : AppleLoopbackServer {
        var handler: ((String) -> String)? = null
        var stopped = 0
        override fun start(port: Int, onRequest: (String) -> String): Boolean { handler = onRequest; return bound }
        override fun stop() { stopped++ }
    }

    @Test
    fun theLoopbackListenerCompletesOnTheCallbackAndDismissesTheBrowserOnDispose() = runTest {
        val server = FakeServer()
        val browser = FakeBrowser()
        val callback = IosLoopbackListener({ server }, { browser }).bind().getOrThrow()
        val miss = server.handler!!("GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        assertTrue(miss.startsWith("HTTP/1.1 404"))
        val hit = server.handler!!("GET /auth/callback?code=c&state=s HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        assertTrue(hit.startsWith("HTTP/1.1 200 OK"))
        assertEquals(mapOf("code" to "c", "state" to "s"), callback.await())
        callback.dispose()
        assertEquals(1, server.stopped)
        assertEquals(1, browser.closed)
    }

    @Test
    fun aTakenPortIsAFailedBindAndOnlyASecureUrlOpens() {
        assertTrue(IosLoopbackListener({ FakeServer(bound = false) }, { null }).bind().isFailure)
        assertTrue(IosLoopbackListener({ null }, { null }).bind().isFailure, "no Swift door registered")
        val browser = FakeBrowser()
        val launcher = IosBrowserLauncher { browser }
        assertFalse(launcher.open("http://auth.example/x"))
        assertTrue(launcher.open("https://auth.example/x"))
        assertEquals("https://auth.example/x", browser.opened)
        assertFalse(IosBrowserLauncher { null }.open("https://auth.example/x"), "no Swift door registered")
    }

    @Test
    fun theHistoryStoreWritesAndReadsFilesOnIos() = runTest {
        val dir = NSTemporaryDirectory() + "assistant-" + NSUUID().UUIDString
        val store = FileBackedChatHistoryStore(IosPrivateTextFiles(dir))
        val chat = StoredChat("a", "p1", "t", 1, 2, 3, listOf(StoredTurn("hi", "yo", StoredCard(StoredCardKind.ANSWER))))
        store.replaceAll("p1", listOf(chat)).getOrThrow()
        assertEquals(listOf(chat), store.load("p1").getOrThrow())
        store.deleteAll("p1").getOrThrow()
        assertEquals(emptyList(), store.load("p1").getOrThrow())
    }
}

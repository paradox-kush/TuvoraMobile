package com.nuvio.app.features.assistant.api

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/**
 * The CryptoKit half of [PairingCrypto], written in Swift (`ApplePairingCryptoImpl.swift`) because CryptoKit is a
 * Swift-only framework and AES-GCM has no public CommonCrypto form: `P256.KeyAgreement`, `HMAC<SHA256>`, `AES.GCM`
 * (all iOS/tvOS 13+, developer.apple.com/documentation/cryptokit). Nothing here is Kotlin math. Values cross as
 * [NSData] (raw bytes); a failure is `null`, never a thrown error. The same Swift file can serve tvOS: this interface
 * compiles into :tvosCore.
 */
interface ApplePairingCryptoBridge {
    /** A fresh P-256 private key's 32-byte big-endian scalar. */
    fun generatePrivateScalar(): NSData

    /** The 65-byte uncompressed (X9.63) public point for [privateScalar], or null when it is not a valid scalar. */
    fun publicPoint(privateScalar: NSData): NSData?

    /** ECDH: the 32-byte shared secret (x coordinate), or null when [peerPublicPoint] is not a valid point. */
    fun agree(privateScalar: NSData, peerPublicPoint: NSData): NSData?

    fun hmacSha256(key: NSData, data: NSData): NSData

    /** Ciphertext followed by the 16-byte tag, or null on failure. */
    fun aesGcmSeal(key: NSData, nonce: NSData, aad: NSData, plaintext: NSData): NSData?

    /** The plaintext, or null when the tag does not verify. [sealed] is ciphertext followed by the tag. */
    fun aesGcmOpen(key: NSData, nonce: NSData, aad: NSData, sealed: NSData): NSData?
}

/**
 * [PairingCrypto] over [ApplePairingCryptoBridge]. The private key handle is its raw scalar (a [ByteArray], memory
 * only, never stored or logged); randomness for nonces comes from `SecRandomCopyBytes` via the shared auth crypto.
 */
internal class ApplePairingCrypto(
    private val bridge: ApplePairingCryptoBridge,
    private val random: (Int) -> ByteArray,
) : PairingCrypto {
    override fun generateKeyPair(): PairingKeyPair = importKeyPair(bridge.generatePrivateScalar().toByteArray())

    override fun importKeyPair(privateScalar: ByteArray): PairingKeyPair {
        val point = bridge.publicPoint(privateScalar.toNSData())?.toByteArray()
        require(point != null && point.size == 65 && point[0] == 0x04.toByte()) { "not a P-256 scalar" }
        return PairingKeyPair(point, privateScalar.copyOf())
    }

    override fun agree(own: PairingKeyPair, peerPublicKey: ByteArray): ByteArray? {
        if (peerPublicKey.size != 65 || peerPublicKey[0] != 0x04.toByte()) return null
        return bridge.agree((own.handle as ByteArray).toNSData(), peerPublicKey.toNSData())?.toByteArray()?.takeIf { it.size == 32 }
    }

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = bridge.hmacSha256(key.toNSData(), data.toNSData()).toByteArray()

    override fun aesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        bridge.aesGcmSeal(key.toNSData(), nonce.toNSData(), aad.toNSData(), plaintext.toNSData())?.toByteArray()
            ?: error("AES-GCM seal failed")

    override fun aesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
        bridge.aesGcmOpen(key.toNSData(), nonce.toNSData(), aad.toNSData(), sealed.toNSData())?.toByteArray()

    override fun randomBytes(size: Int): ByteArray = random(size)
}

@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }
}

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val len = length.toInt()
    if (len == 0) return ByteArray(0)
    val src = bytes ?: return ByteArray(0)
    val out = ByteArray(len)
    out.usePinned { memcpy(it.addressOf(0), src, len.convert()) }
    return out
}

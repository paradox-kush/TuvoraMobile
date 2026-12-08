package com.nuvio.app.features.assistant.api

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [PairingCrypto] from the JCA (`java.security` + `javax.crypto`), which is what Android provides: `KeyPairGenerator`
 * EC and `KeyAgreement` ECDH (API 11+), `Cipher` AES/GCM/NoPadding (API 10+), `Mac` HmacSHA256 (API 1+) — checked
 * against developer.android.com/reference/java/security/KeyPairGenerator, javax/crypto/KeyAgreement,
 * javax/crypto/Cipher and javax/crypto/Mac (algorithm tables), 2026-12-06. Nothing is hand-rolled: the only
 * arithmetic here is the on-curve check of PUBLIC peer input, in front of the provider.
 *
 * [importKeyPair] is for golden vectors only and is not supported here: the JCA cannot derive a public point from
 * a scalar. The androidHostTest subclass supplies it (the same split the Android TV lane uses).
 */
open class AndroidPairingCrypto : PairingCrypto {
    private val random = SecureRandom()

    override fun generateKeyPair(): PairingKeyPair {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
        return PairingKeyPair(uncompressed((pair.public as ECPublicKey).w), pair.private)
    }

    override fun importKeyPair(privateScalar: ByteArray): PairingKeyPair =
        throw UnsupportedOperationException("importKeyPair is for golden vectors only (see the androidHostTest subclass)")

    override fun agree(own: PairingKeyPair, peerPublicKey: ByteArray): ByteArray? {
        val point = decodePoint(peerPublicKey) ?: return null
        return try {
            val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve))
            KeyAgreement.getInstance("ECDH").run {
                init(own.handle as PrivateKey)
                doPhase(peer, true)
                generateSecret()
            }.takeIf { it.size == 32 }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    /** HMAC pads a short key with zero bytes, so an empty key is the same as 32 zero bytes (SecretKeySpec refuses empty). */
    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256")) }.doFinal(data)

    override fun aesGcmSeal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(plaintext)
        }

    override fun aesGcmOpen(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = try {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(aad)
            doFinal(sealed)
        }
    } catch (_: AEADBadTagException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    }

    override fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    protected companion object {
        val curve: ECParameterSpec = AlgorithmParameters.getInstance("EC")
            .apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)

        fun uncompressed(w: ECPoint): ByteArray = byteArrayOf(0x04) + fixed32(w.affineX) + fixed32(w.affineY)

        fun fixed32(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            return when {
                raw.size == 32 -> raw
                raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size) // leading sign byte
                else -> ByteArray(32 - raw.size) + raw
            }
        }

        /** The peer's point, only when it is a well-formed uncompressed point ON the curve (public data check). */
        fun decodePoint(bytes: ByteArray): ECPoint? {
            if (bytes.size != 65 || bytes[0] != 0x04.toByte()) return null
            val x = BigInteger(1, bytes.copyOfRange(1, 33))
            val y = BigInteger(1, bytes.copyOfRange(33, 65))
            val p = (curve.curve.field as java.security.spec.ECFieldFp).p
            if (x >= p || y >= p) return null
            val lhs = y.multiply(y).mod(p)
            val rhs = x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(curve.curve.b).mod(p)
            return if (lhs == rhs) ECPoint(x, y) else null
        }
    }
}

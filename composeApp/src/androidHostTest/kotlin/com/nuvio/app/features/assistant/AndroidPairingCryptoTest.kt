package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.AndroidPairingCrypto
import com.nuvio.app.features.assistant.api.PairingKeyPair
import com.nuvio.app.features.assistant.pairing.PairingCryptoConformance
import java.math.BigInteger
import java.security.KeyFactory
import java.security.spec.ECPrivateKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The golden-vector check for the REAL JCA primitives (the JVM here is the same `java.security` / `javax.crypto` API
 * surface Android exposes). Only [importKeyPair] is test code: the public point of a fixed scalar by plain
 * BigInteger double-and-add on secp256r1, then checked against the vector's own public key by the conformance run.
 */
class AndroidPairingCryptoTest {
    private class WithImport : AndroidPairingCrypto() {
        override fun importKeyPair(privateScalar: ByteArray): PairingKeyPair {
            val d = BigInteger(1, privateScalar)
            val key = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(d, curve))
            val (x, y) = multiplyBase(d)
            return PairingKeyPair(byteArrayOf(0x04) + fixed32(x) + fixed32(y), key)
        }

        private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
        private val a = p - BigInteger.valueOf(3)
        private val gx = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
        private val gy = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)

        private fun add(p1: Pair<BigInteger, BigInteger>?, p2: Pair<BigInteger, BigInteger>?): Pair<BigInteger, BigInteger>? {
            if (p1 == null) return p2
            if (p2 == null) return p1
            val (x1, y1) = p1
            val (x2, y2) = p2
            val lambda = if (x1 == x2) {
                if ((y1 + y2).mod(p) == BigInteger.ZERO) return null
                (BigInteger.valueOf(3) * x1 * x1 + a) * (BigInteger.TWO * y1).modInverse(p)
            } else (y2 - y1) * (x2 - x1).modInverse(p)
            val l = lambda.mod(p)
            val x3 = (l * l - x1 - x2).mod(p)
            return x3 to (l * (x1 - x3) - y1).mod(p)
        }

        private fun multiplyBase(k: BigInteger): Pair<BigInteger, BigInteger> {
            var result: Pair<BigInteger, BigInteger>? = null
            var addend: Pair<BigInteger, BigInteger>? = gx to gy
            for (i in 0 until k.bitLength()) {
                if (k.testBit(i)) result = add(result, addend)
                addend = add(addend, addend)
            }
            return result!!
        }
    }

    private val crypto = WithImport()

    @Test
    fun `the JCA primitives reproduce the pairing golden vector`() {
        PairingCryptoConformance.checkAll(crypto)
    }

    @Test
    fun `a generated key pair has an uncompressed 65 byte point and two fresh pairs agree`() {
        val a = crypto.generateKeyPair()
        val b = crypto.generateKeyPair()
        assertEquals(65, a.publicKey.size)
        assertEquals(0x04.toByte(), a.publicKey[0])
        val ab = crypto.agree(a, b.publicKey)
        assertNotNull(ab)
        assertContentEquals(ab, crypto.agree(b, a.publicKey))
    }

    @Test
    fun `a malformed or short peer point is refused and never throws`() {
        val a = crypto.generateKeyPair()
        assertNull(crypto.agree(a, ByteArray(65)))
        assertNull(crypto.agree(a, ByteArray(10)))
        assertNull(crypto.agree(a, byteArrayOf(0x02) + ByteArray(64)))
    }

    @Test
    fun `an empty HMAC key equals 32 zero bytes and AES GCM refuses a wrong tag`() {
        assertContentEquals(crypto.hmacSha256(ByteArray(32), byteArrayOf(1)), crypto.hmacSha256(ByteArray(0), byteArrayOf(1)))
        val key = crypto.randomBytes(32)
        val nonce = crypto.randomBytes(12)
        val sealed = crypto.aesGcmSeal(key, nonce, byteArrayOf(9), "hi".encodeToByteArray())
        assertEquals("hi", crypto.aesGcmOpen(key, nonce, byteArrayOf(9), sealed)!!.decodeToString())
        sealed[sealed.size - 1] = (sealed[sealed.size - 1].toInt() xor 1).toByte()
        assertNull(crypto.aesGcmOpen(key, nonce, byteArrayOf(9), sealed))
    }
}

package com.nuvio.app.features.assistant.connection.internal

/**
 * PKCS#1 `RSAPublicKey ::= SEQUENCE { modulus INTEGER, publicExponent INTEGER }` (RFC 8017 A.1.1) in DER, from the
 * unsigned big-endian bytes a JWKS gives. Apple's `SecKeyCreateWithData` takes exactly this form for an RSA public
 * key; Android and the JVM build the key from numbers instead. Pure, so it is tested on both runners.
 */
internal object RsaPublicKeyDer {
    fun encode(modulus: ByteArray, exponent: ByteArray): ByteArray {
        val body = integer(modulus) + integer(exponent)
        return byteArrayOf(0x30) + length(body.size) + body
    }

    private fun integer(unsigned: ByteArray): ByteArray {
        var start = 0
        while (start < unsigned.size - 1 && unsigned[start] == 0.toByte()) start++
        var value = unsigned.copyOfRange(start, unsigned.size)
        if (value.isEmpty()) value = byteArrayOf(0)
        if (value[0].toInt() and 0x80 != 0) value = byteArrayOf(0) + value // keep it positive
        return byteArrayOf(0x02) + length(value.size) + value
    }

    private fun length(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }
}

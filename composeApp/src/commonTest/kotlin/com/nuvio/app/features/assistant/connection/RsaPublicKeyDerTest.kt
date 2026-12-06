package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.internal.RsaPublicKeyDer
import kotlin.test.Test
import kotlin.test.assertContentEquals

class RsaPublicKeyDerTest {
    @Test
    fun `a small key encodes to the known DER bytes`() {
        // modulus 0x00C5 (high bit set after trimming => a 0 pad), exponent 0x010001.
        val der = RsaPublicKeyDer.encode(byteArrayOf(0x00, 0xC5.toByte()), byteArrayOf(0x01, 0x00, 0x01))
        assertContentEquals(
            byteArrayOf(0x30, 0x09, 0x02, 0x02, 0x00, 0xC5.toByte(), 0x02, 0x03, 0x01, 0x00, 0x01),
            der,
        )
    }

    @Test
    fun `a 256 byte modulus uses the two byte length form`() {
        val modulus = ByteArray(256) { 0x7F }
        val der = RsaPublicKeyDer.encode(modulus, byteArrayOf(0x01, 0x00, 0x01))
        // SEQUENCE(len 0x0109) { INTEGER(len 0x0100) ..., INTEGER(len 3) ... }
        assertContentEquals(byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x09, 0x02, 0x82.toByte(), 0x01, 0x00), der.copyOfRange(0, 8))
    }

    @Test
    fun `leading zeros are trimmed and zero stays one byte`() {
        val der = RsaPublicKeyDer.encode(byteArrayOf(0, 0, 0x05), byteArrayOf(0))
        assertContentEquals(byteArrayOf(0x30, 0x06, 0x02, 0x01, 0x05, 0x02, 0x01, 0x00), der)
    }
}

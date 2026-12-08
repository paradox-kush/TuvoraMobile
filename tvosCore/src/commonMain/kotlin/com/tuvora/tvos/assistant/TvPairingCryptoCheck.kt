package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.api.PairingCrypto
import com.nuvio.app.features.assistant.connection.internal.Base64Url
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeRefusal
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope

/**
 * The golden-vector check (`PairingCryptoConformance.checkAll`) as MAIN code, so Apple TV's XCTest can run it against
 * the real CryptoKit bridge: a Kotlin/Native test binary cannot load Swift, and test code is not in the framework.
 * Same vector, same steps; returns the failed step names (empty = conforms) instead of throwing.
 *
 * The constants are a copy of `PairingGoldenVectors` (commonTest); `TvPairingCryptoCheckTest` fails if they drift.
 */
object TvPairingCryptoCheck {
    const val TV_PRIVATE_HEX = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"
    const val SIGNER_PRIVATE_HEX = "2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40"
    const val TV_PUBLIC = "BFFcPW6545a5BNP-yn9U_c0MwemXvzddylFa0KbDtANfRTa-OlDzGPv5pUdZAqIhUCvvDVfgjFOyzApW8X2fk1Q"
    const val SIGNER_PUBLIC = "BB8UAUa_sbJR-E9N2-DUzc_Xev2YSpUg41eUAh-DErue7JlaCLH6dwTfPcwLUKlmUmP7dxH5X5-KRJxQluR8iSs"
    const val SHARED_HEX = "4fe243908f378aa1c2a69538822e6ed908c3225d8692575507c649901245150a"
    const val KEY_HEX = "80a4a51b36de52010f7ccbe0d1a493fb1570e8b6497eed12e9a19bb07237b0f3"
    const val PAIRING_ID = "00112233-4455-6677-8899-aabbccddeeff"
    const val NONCE_HEX = "a0a1a2a3a4a5a6a7a8a9aaab"
    const val PLAINTEXT = "{\"hello\":\"tv\",\"n\":1}"
    const val ENVELOPE_JSON = "{\"v\":1,\"epk\":\"$SIGNER_PUBLIC\",\"n\":\"oKGio6Slpqeoqaqr\"," +
        "\"ct\":\"VSIAGqYrH5H4MdW7fsOMKmKz73f6tuGnygqWd-1PGkDg4P0_\"}"
    const val ENVELOPE = "eyJ2IjoxLCJlcGsiOiJCQjhVQVVhX3NiSlItRTlOMi1EVXpjX1hldjJZU3BVZzQxZVVBaC1ERXJ1ZTdKbGFDTEg2ZHdUZlBjd0xVS2xtVW1QN2R4SDVYNS1LUkp4UWx1UjhpU3MiLCJuIjoib0tHaW82U2xwcWVvcWFxciIsImN0IjoiVlNJQUdxWXJINUg0TWRXN2ZzT01LbUt6NzNmNnR1R255Z3FXZC0xUEdrRGc0UDBfIn0"
    const val RFC5869_IKM_HEX = "0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"
    const val RFC5869_SALT_HEX = "000102030405060708090a0b0c"
    const val RFC5869_INFO_HEX = "f0f1f2f3f4f5f6f7f8f9"
    const val RFC5869_OKM_HEX = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** Every step of the golden vector; the names of the ones that failed. A thrown primitive is a failure too. */
    fun failures(crypto: PairingCrypto): List<String> {
        val failed = mutableListOf<String>()
        fun check(name: String, ok: () -> Boolean) {
            if (runCatching(ok).getOrDefault(false) != true) failed += name
        }
        val tv = runCatching { crypto.importKeyPair(hex(TV_PRIVATE_HEX)) }.getOrNull() ?: return listOf("import TV key")
        val signer = runCatching { crypto.importKeyPair(hex(SIGNER_PRIVATE_HEX)) }.getOrNull() ?: return listOf("import signer key")
        val refused = EnvelopeResult.Refused(EnvelopeRefusal.AUTH_FAILED)

        check("TV public point from scalar") { Base64Url.encode(tv.publicKey) == TV_PUBLIC }
        check("signer public point from scalar") { Base64Url.encode(signer.publicKey) == SIGNER_PUBLIC }
        check("ECDH signer side") { crypto.agree(signer, tv.publicKey)?.contentEquals(hex(SHARED_HEX)) == true }
        check("ECDH TV side") { crypto.agree(tv, signer.publicKey)?.contentEquals(hex(SHARED_HEX)) == true }
        check("HKDF RFC 5869 A.1") {
            PairingEnvelope.hkdfSha256(crypto, hex(RFC5869_IKM_HEX), hex(RFC5869_SALT_HEX), hex(RFC5869_INFO_HEX), 42).contentEquals(hex(RFC5869_OKM_HEX))
        }
        check("pairing key") {
            PairingEnvelope.deriveKey(crypto, tv, signer.publicKey, PairingEnvelope.idBytes(PAIRING_ID)!!)?.contentEquals(hex(KEY_HEX)) == true
        }
        check("seal reproduces the golden envelope") {
            PairingEnvelope.seal(crypto, TV_PUBLIC, PAIRING_ID, PLAINTEXT, signerKey = signer, nonce = hex(NONCE_HEX)) == EnvelopeResult.Ok(ENVELOPE)
        }
        check("TV opens it") { PairingEnvelope.open(crypto, tv, PAIRING_ID, ENVELOPE) == EnvelopeResult.Ok(PLAINTEXT) }
        check("wrong pairing id refused") { PairingEnvelope.open(crypto, tv, "00112233-4455-6677-8899-aabbccddeef0", ENVELOPE) == refused }
        check("wrong TV key refused") { PairingEnvelope.open(crypto, crypto.generateKeyPair(), PAIRING_ID, ENVELOPE) == refused }
        check("tampered ciphertext refused") {
            val tampered = ENVELOPE_JSON.replace("\"ct\":\"V", "\"ct\":\"W")
            PairingEnvelope.open(crypto, tv, PAIRING_ID, Base64Url.encode(tampered.encodeToByteArray())) == refused
        }
        check("off-curve point refused") { crypto.agree(tv, hex(SHARED_HEX).let { byteArrayOf(0x04) + it + it }) == null }
        return failed
    }
}

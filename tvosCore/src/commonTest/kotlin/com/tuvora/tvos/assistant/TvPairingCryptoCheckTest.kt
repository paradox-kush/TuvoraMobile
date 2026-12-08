package com.tuvora.tvos.assistant

import com.nuvio.app.features.assistant.pairing.FakePairingCrypto
import com.nuvio.app.features.assistant.pairing.PairingGoldenVectors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The main-code copy of the golden vector that Apple TV's XCTest runs against CryptoKit (TuvoraTVTests/
 * AskPairingCryptoTests.swift). Here: it must not drift from `PairingGoldenVectors`, and it must be able to fail.
 */
class TvPairingCryptoCheckTest {
    @Test
    fun theCopiedVectorMatchesTheSharedOne() {
        val v = PairingGoldenVectors
        val c = TvPairingCryptoCheck
        assertEquals(
            listOf(
                v.TV_PRIVATE_HEX, v.SIGNER_PRIVATE_HEX, v.TV_PUBLIC, v.SIGNER_PUBLIC, v.SHARED_HEX, v.KEY_HEX, v.PAIRING_ID,
                v.NONCE_HEX, v.PLAINTEXT, v.ENVELOPE_JSON, v.ENVELOPE, v.RFC5869_IKM_HEX, v.RFC5869_SALT_HEX,
                v.RFC5869_INFO_HEX, v.RFC5869_OKM_HEX,
            ),
            listOf(
                c.TV_PRIVATE_HEX, c.SIGNER_PRIVATE_HEX, c.TV_PUBLIC, c.SIGNER_PUBLIC, c.SHARED_HEX, c.KEY_HEX, c.PAIRING_ID,
                c.NONCE_HEX, c.PLAINTEXT, c.ENVELOPE_JSON, c.ENVELOPE, c.RFC5869_IKM_HEX, c.RFC5869_SALT_HEX,
                c.RFC5869_INFO_HEX, c.RFC5869_OKM_HEX,
            ),
            "no drift from the shared golden vector",
        )
    }

    @Test
    fun aCryptoThatIsNotRealFailsTheCheck() {
        val failed = TvPairingCryptoCheck.failures(FakePairingCrypto())
        assertTrue("TV public point from scalar" in failed, "the fake's points are not P-256")
        assertTrue("seal reproduces the golden envelope" in failed, "nor is its cipher AES-GCM")
    }
}

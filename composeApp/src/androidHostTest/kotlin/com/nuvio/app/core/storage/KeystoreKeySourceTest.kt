package com.nuvio.app.core.storage

import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KeystoreKeySourceTest {
    private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    private val aad = "alias:profile.1".toByteArray()

    @Test
    fun `broken standard spec retries once with the simplified spec`() {
        val attempts = mutableListOf<KeyAttempt>()
        val source = KeystoreKeySource(lookup = { null }, generate = { a ->
            attempts += a
            if (a == KeyAttempt.STANDARD) throw ProviderException("standard spec refused") else aes()
        })
        assertTrue(source.obtain() is KeyOutcome.Ready, "simplified key is used")
        assertEquals(listOf(KeyAttempt.STANDARD, KeyAttempt.SIMPLIFIED), attempts, "each spec tried once")
    }

    @Test
    fun `a keystore that always throws degrades without throwing and never loops`() {
        var generations = 0
        val source = KeystoreKeySource(lookup = { throw KeyStoreException("no keystore") }, generate = {
            generations++
            throw ProviderException("boom", KeyStoreException("inner"))
        })
        repeat(5) { assertTrue(source.obtain() is KeyOutcome.Unavailable, "unavailable, not a crash") }
        assertEquals(2, generations, "two generations in total however often it is asked")
        val failure = (source.obtain() as KeyOutcome.Unavailable).failure
        assertEquals("ProviderException", failure.errorClass)
        assertEquals(KeystoreStage.GENERATE, failure.stage)
    }

    @Test
    fun `existing key is preferred and nothing is generated`() {
        val existing = aes()
        val source = KeystoreKeySource(lookup = { existing }, generate = { throw ProviderException("must not generate") })
        assertEquals(KeyOutcome.Ready(existing), source.obtain())
    }

    @Test
    fun `sealer reports unavailable instead of throwing when the key provider throws`() {
        val sealer = KeystoreSealer(KeystoreKeySource(lookup = { null }, generate = { throw ProviderException("x") }))
        assertTrue(sealer.seal(aad, "secret".toByteArray()) is SealResult.Unavailable, "seal degrades")
    }

    @Test
    fun `sealer round trips when the key works`() {
        val key = aes()
        val sealer = KeystoreSealer(KeystoreKeySource(lookup = { key }, generate = { throw AssertionError() }))
        val sealed = sealer.seal(aad, "secret".toByteArray()) as SealResult.Sealed
        val opened = sealer.open(aad, sealed.iv, sealed.ciphertext) as OpenResult.Opened
        assertContentEquals("secret".toByteArray(), opened.plain)
    }

    @Test
    fun `wrong aad is corrupt but a dead keystore keeps the bytes`() {
        val key = aes()
        val sealer = KeystoreSealer(KeystoreKeySource(lookup = { key }, generate = { throw AssertionError() }))
        val sealed = sealer.seal(aad, "secret".toByteArray()) as SealResult.Sealed
        assertEquals(OpenResult.Corrupt, sealer.open("alias:profile.2".toByteArray(), sealed.iv, sealed.ciphertext), "copied to another profile")
        val dead = KeystoreSealer(KeystoreKeySource(lookup = { throw KeyStoreException("dead") }, generate = { throw ProviderException("dead") }))
        assertTrue(dead.open(aad, sealed.iv, sealed.ciphertext) is OpenResult.KeyUnavailable, "dead keystore is not corrupt: keep the data")
    }

    @Test
    fun `a key the cipher refuses degrades and stops being used`() {
        val key = aes()
        var cipherCalls = 0
        val sealer = KeystoreSealer(KeystoreKeySource(lookup = { key }, generate = { throw AssertionError() }),
            cipherFactory = { cipherCalls++; throw ProviderException("keystore operation failed") })
        assertTrue(sealer.seal(aad, "a".toByteArray()) is SealResult.Unavailable)
        assertTrue(sealer.seal(aad, "b".toByteArray()) is SealResult.Unavailable)
        assertEquals(1, cipherCalls, "the broken key is not retried per write")
    }
}

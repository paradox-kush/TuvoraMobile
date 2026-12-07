package com.nuvio.app.features.assistant.pairing

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.PairingKeySource
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.api.TvConnectOutcome
import com.nuvio.app.features.assistant.connection.api.AuthCrypto
import com.nuvio.app.features.assistant.connection.api.ChatGptCredential
import com.nuvio.app.features.assistant.connection.api.ChatGptCredentialStore
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.SiwcInstallRecord
import com.nuvio.app.features.assistant.connection.api.SiwcInstallStore
import com.nuvio.app.features.assistant.connection.internal.AuthorizationResult
import com.nuvio.app.features.assistant.internal.pairing.EnvelopeResult
import com.nuvio.app.features.assistant.internal.pairing.PairingCredentialJson
import com.nuvio.app.features.assistant.internal.pairing.PairingEnvelope
import com.nuvio.app.features.assistant.internal.pairing.TvAuthorizationSigner
import com.nuvio.app.features.assistant.internal.pairing.TvAuthorizer
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvAuthorizationSignerTest {
    private val crypto = FakePairingCrypto()
    private val tvKeys = crypto.generateKeyPair()
    private val tvPublic = com.nuvio.app.features.assistant.connection.internal.Base64Url.encode(tvKeys.publicKey)
    private val pairingId = PairingGoldenVectors.PAIRING_ID

    private val phoneCredential = ChatGptCredential(
        clientId = "oaiapp_phone", extAgentHostId = "urn:uuid:phone-host", accessToken = "PHONE-ACCESS",
        refreshToken = "PHONE-REFRESH", expiresAtEpochSeconds = 10, scopes = listOf("chatgpt.tokens.use.direct"),
    )

    private class MemoryCredentialStore(var value: ChatGptCredential?) : ChatGptCredentialStore {
        var touched = false
        override suspend fun load() = value.also { touched = true }
        override suspend fun save(credential: ChatGptCredential) { touched = true; value = credential }
        override suspend fun clear() { touched = true; value = null }
    }

    private class Installs(var record: SiwcInstallRecord?) : SiwcInstallStore {
        var wrote = false
        override suspend fun read() = record
        override suspend fun write(record: SiwcInstallRecord) { wrote = true; this.record = record }
    }

    private class Authorizer(val result: (SiwcInstallRecord) -> AuthorizationResult) : TvAuthorizer {
        var installSeen: SiwcInstallRecord? = null
        var givenBack = 0
        override suspend fun authorize(install: SiwcInstallRecord): AuthorizationResult { installSeen = install; return result(install) }
        override suspend fun giveBack(granted: AuthorizationResult.Granted) { givenBack++ }
    }

    private class Relay(val answers: MutableList<RelayResult<DeliverStatus>>) : PairingRelayPort {
        val sent = mutableListOf<String>()
        override suspend fun listOpen(): RelayResult<List<OpenPairing>> = RelayResult.Failed
        override suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus> {
            sent += envelope
            return answers.removeAt(0)
        }
    }

    private val randomCrypto = object : AuthCrypto {
        override fun secureRandomBytes(size: Int) = ByteArray(size) { (it * 3 + 1).toByte() }
        override fun sha256(data: ByteArray) = ByteArray(32)
    }

    private fun granted(install: SiwcInstallRecord) = AuthorizationResult.Granted(
        credential = ChatGptCredential(
            clientId = install.issuedClientId ?: "oaiapp_new", extAgentHostId = install.extAgentHostId,
            accessToken = "TV-ACCESS", refreshToken = "TV-REFRESH", expiresAtEpochSeconds = 99,
            scopes = listOf("chatgpt.tokens.use.direct"), email = "a@b.c",
        ),
        newRegistration = false,
        revocationEndpoint = "https://auth.example/revoke",
    )

    private fun signer(authorizer: TvAuthorizer, installs: Installs, relay: Relay) =
        TvAuthorizationSigner(authorizer, installs, randomCrypto, crypto, relay)

    @Test
    fun `a delivery seals a new authorization to the TV and leaves the signer's own credential unchanged`() = runTest {
        val store = MemoryCredentialStore(phoneCredential)
        val installs = Installs(SiwcInstallRecord("urn:uuid:phone-host", "oaiapp_phone"))
        val authorizer = Authorizer { granted(it) }
        val relay = Relay(mutableListOf(RelayResult.Ok(DeliverStatus.DELIVERED)))

        val outcome = signer(authorizer, installs, relay).connectTv(pairingId, tvPublic, PairingKeySource.Server)

        assertEquals(TvConnectOutcome.Delivered, outcome)
        assertEquals(phoneCredential, store.value, "the phone's own credential is untouched")
        assertFalse(store.touched, "the signer never reads or writes the phone's credential store")
        assertFalse(installs.wrote, "the install record is not written either")
        assertNotEquals("urn:uuid:phone-host", authorizer.installSeen!!.extAgentHostId, "the TV gets its own host id")
        assertEquals("oaiapp_phone", authorizer.installSeen!!.issuedClientId, "the issued client id is reused (no second consent)")
        assertEquals(0, authorizer.givenBack, "a delivered grant now belongs to the TV")
        val opened = PairingEnvelope.open(crypto, tvKeys, pairingId, relay.sent.single())
        val record = PairingCredentialJson.decode((opened as EnvelopeResult.Ok).value)
        assertEquals("TV-REFRESH", record?.refreshToken, "the TV opens its own grant, not the phone's")
        assertFalse(relay.sent.single().contains("TV-REFRESH"), "the relay only ever sees ciphertext")
    }

    @Test
    fun `a QR key that differs from the server's key stops before ChatGPT is asked`() = runTest {
        val other = com.nuvio.app.features.assistant.connection.internal.Base64Url.encode(crypto.generateKeyPair().publicKey)
        val authorizer = Authorizer { granted(it) }
        val relay = Relay(mutableListOf())
        val outcome = signer(authorizer, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Qr(other))
        assertEquals(TvConnectOutcome.KeyMismatch, outcome)
        assertNull(authorizer.installSeen, "no authorization was started")
        assertTrue(relay.sent.isEmpty())
    }

    @Test
    fun `a matching QR key goes ahead`() = runTest {
        val relay = Relay(mutableListOf(RelayResult.Ok(DeliverStatus.DELIVERED)))
        val outcome = signer(Authorizer { granted(it) }, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Qr(tvPublic))
        assertEquals(TvConnectOutcome.Delivered, outcome)
    }

    @Test
    fun `a failed authorization sends nothing and reports the sign-in error`() = runTest {
        val relay = Relay(mutableListOf())
        val authorizer = Authorizer { AuthorizationResult.Failed(ConnectionError.SignIn.TimedOut) }
        val outcome = signer(authorizer, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Server)
        assertEquals(TvConnectOutcome.AuthorizationFailed(ConnectionError.SignIn.TimedOut), outcome)
        assertTrue(relay.sent.isEmpty())
    }

    @Test
    fun `a pairing that is gone gives the grant back`() = runTest {
        val authorizer = Authorizer { granted(it) }
        val relay = Relay(mutableListOf(RelayResult.Ok(DeliverStatus.NOT_FOUND)))
        val outcome = signer(authorizer, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Server)
        assertEquals(TvConnectOutcome.PairingGone, outcome)
        assertEquals(1, authorizer.givenBack, "nothing was delivered so the TV's grant is revoked")
    }

    @Test
    fun `a lost answer that hid a stored envelope counts as delivered and is not revoked`() = runTest {
        val authorizer = Authorizer { granted(it) }
        val relay = Relay(mutableListOf(RelayResult.Failed, RelayResult.Ok(DeliverStatus.ALREADY_DELIVERED)))
        val outcome = signer(authorizer, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Server)
        assertEquals(TvConnectOutcome.Delivered, outcome)
        assertEquals(0, authorizer.givenBack)
        assertEquals(2, relay.sent.size)
    }

    @Test
    fun `two failed deliveries give the grant back and say so`() = runTest {
        val authorizer = Authorizer { granted(it) }
        val relay = Relay(mutableListOf(RelayResult.Failed, RelayResult.Failed))
        val outcome = signer(authorizer, Installs(null), relay).connectTv(pairingId, tvPublic, PairingKeySource.Server)
        assertEquals(TvConnectOutcome.DeliveryFailed, outcome)
        assertEquals(1, authorizer.givenBack)
        assertNotNull(relay.sent.firstOrNull())
    }
}

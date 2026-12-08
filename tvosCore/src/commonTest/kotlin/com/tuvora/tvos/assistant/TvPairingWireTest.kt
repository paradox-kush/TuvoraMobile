package com.tuvora.tvos.assistant

import com.tuvora.tvos.storage.StorageTier
import com.tuvora.tvos.storage.TvStorageTierPolicy
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The relay's PostgREST answers as the TV reads them; an odd shape is a failure, never "waiting". */
class TvPairingWireTest {
    private fun json(s: String) = Json.parseToJsonElement(s)
    private val id = "00112233-4455-6677-8899-aabbccddeeff"

    @Test
    fun createReadsTheOneRowArray() {
        assertEquals(
            TvPairingCreated.Created(id, "4F7K"),
            TvPairingWire.created(json("""[{"id":"$id","code":"4F7K","expires_at":"2026-12-07T10:00:00Z"}]""")),
            "one row",
        )
    }

    @Test
    fun anOddCreateRowIsAFailure() {
        val failed = TvPairingCreated.Refused(TvPairingCreateRefusal.FAILED)
        assertEquals(failed, TvPairingWire.created(json("[]")), "no row")
        assertEquals(failed, TvPairingWire.created(json("""[{"id":"not-a-uuid","code":"4F7K"}]""")), "bad id")
        assertEquals(failed, TvPairingWire.created(json("""[{"id":"$id","code":"4f"}]""")), "bad code")
    }

    @Test
    fun takeReadsStatusAndEnvelope() {
        val delivered = TvPairingWire.take(json("""[{"status":"delivered","envelope":"abc"}]"""))
        assertEquals("delivered", delivered.status, "status")
        assertEquals("abc", delivered.envelope, "envelope")
        val waiting = TvPairingWire.take(json("""[{"status":"waiting","envelope":null}]"""))
        assertEquals("waiting", waiting.status, "waiting")
        assertNull(waiting.envelope, "no envelope while waiting")
    }

    @Test
    fun anOddTakeAnswerIsAFailedCall() {
        assertNull(TvPairingWire.take(json("[]")).status, "no row")
        assertNull(TvPairingWire.take(json("""[{"status":3}]""")).status, "not a string")
    }

    @Test
    fun createErrorsMapToTheirReasonWithoutTheMessage() {
        assertEquals(TvPairingCreateRefusal.TOO_MANY, TvPairingWire.createRefusal("too_many_pairings"), "rate limited")
        assertEquals(TvPairingCreateRefusal.NOT_SIGNED_IN, TvPairingWire.createRefusal("not_authenticated"), "signed out")
        assertEquals(TvPairingCreateRefusal.NOT_SIGNED_IN, TvPairingWire.createRefusal("JWT expired"), "expired token")
        assertEquals(TvPairingCreateRefusal.FAILED, TvPairingWire.createRefusal("invalid_label"), "anything else")
        assertEquals(TvPairingCreateRefusal.FAILED, TvPairingWire.createRefusal(null), "no message")
    }

    @Test
    fun askPrefsSurviveACachePurge() {
        assertEquals(StorageTier.Durable, TvStorageTierPolicy.tierFor(TvAskStorage.PREFS_KEY_PREFIX + "assistant_prefs.json"), "durable tier")
    }
}

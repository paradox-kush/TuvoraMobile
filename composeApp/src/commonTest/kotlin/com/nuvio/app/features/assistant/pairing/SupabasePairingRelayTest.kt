package com.nuvio.app.features.assistant.pairing

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.RelayResult
import com.nuvio.app.features.assistant.internal.pairing.RelayRpc
import com.nuvio.app.features.assistant.internal.pairing.SupabasePairingRelay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SupabasePairingRelayTest {
    private val id = PairingGoldenVectors.PAIRING_ID
    private val key = PairingGoldenVectors.TV_PUBLIC

    private fun relay(rpc: RelayRpc) = SupabasePairingRelay(rpc)

    @Test
    fun `list open reads the one-array shape newest first`() = runTest {
        val body = """[{"id":"$id","tv_label":"Living room","tv_public_key":"$key","code":"K7M2","expires_at":"2026-12-07T10:05:00+00:00"}]"""
        val result = relay { name, _ -> assertEquals("assistant_pairing_list_open", name); Json.parseToJsonElement(body) }.listOpen()
        val rows = (result as RelayResult.Ok).value
        assertEquals(1, rows.size)
        assertEquals("Living room", rows[0].tvLabel)
        assertEquals("K7M2", rows[0].code)
        assertEquals(1796637900L, rows[0].expiresAt.epochSeconds)
    }

    @Test
    fun `an empty list is an empty list and a malformed row is a failure`() = runTest {
        assertEquals(RelayResult.Ok(emptyList()), relay { _, _ -> Json.parseToJsonElement("[]") }.listOpen())
        assertEquals(RelayResult.Failed, relay { _, _ -> Json.parseToJsonElement("""[{"id":"x"}]""") }.listOpen())
        assertEquals(RelayResult.Failed, relay { _, _ -> Json.parseToJsonElement("""{"not":"an array"}""") }.listOpen())
    }

    @Test
    fun `a thrown error is a failure never an empty list and a signed-out error says so`() = runTest {
        assertEquals(RelayResult.Failed, relay { _, _ -> error("socket closed") }.listOpen())
        assertEquals(RelayResult.NotSignedIn, relay { _, _ -> error("not_authenticated") }.listOpen())
    }

    @Test
    fun `deliver sends the contract parameter names and maps each status`() = runTest {
        var params: JsonObject? = null
        val statuses = mapOf(
            "delivered" to DeliverStatus.DELIVERED, "already_delivered" to DeliverStatus.ALREADY_DELIVERED,
            "not_found" to DeliverStatus.NOT_FOUND, "invalid_envelope" to DeliverStatus.INVALID_ENVELOPE,
        )
        for ((wire, expected) in statuses) {
            val r = relay { name, p -> assertEquals("assistant_pairing_deliver", name); params = p; Json.parseToJsonElement("""[{"status":"$wire"}]""") }
                .deliver(id, "ENV")
            assertEquals(RelayResult.Ok(expected), r, wire)
        }
        assertEquals(id, params!!["p_id"]!!.jsonPrimitive.content)
        assertEquals("ENV", params!!["p_envelope"]!!.jsonPrimitive.content)
        assertIs<RelayResult.Failed>(relay { _, _ -> Json.parseToJsonElement("""[{"status":"mystery"}]""") }.deliver(id, "E"))
        assertTrue(relay { _, _ -> Json.parseToJsonElement("[]") }.deliver(id, "E") is RelayResult.Failed)
    }
}

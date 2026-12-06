package com.nuvio.app.features.assistant.internal.pairing

import com.nuvio.app.features.assistant.api.DeliverStatus
import com.nuvio.app.features.assistant.api.OpenPairing
import com.nuvio.app.features.assistant.api.PairingRelayPort
import com.nuvio.app.features.assistant.api.RelayResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Instant

/**
 * One Supabase RPC call. The composition root wires it to the signed-in client
 * (`client.postgrest.rpc(name, params).decodeAs<JsonElement>()`), so this feature names no foreign global. Throws on
 * any transport or server error; the relay classifies it.
 */
fun interface RelayRpc {
    suspend fun call(name: String, params: JsonObject): JsonElement
}

/**
 * The signer's half of the relay (PAIRING_CONTRACT §2): `assistant_pairing_list_open` and `assistant_pairing_deliver`.
 * PostgREST returns a `returns table` as a JSON array of one object; both shapes are read strictly, and anything
 * else is a failure, never an empty list. Each call has the house whole-call limit (60 s). Neither the envelope nor
 * a key is ever logged or put in an error.
 */
internal class SupabasePairingRelay(
    private val rpc: RelayRpc,
    private val callLimitMs: Long = 60_000L,
) : PairingRelayPort {
    override suspend fun listOpen(): RelayResult<List<OpenPairing>> = call(LIST_OPEN, JsonObject(emptyMap())) { body ->
        val rows = body as? JsonArray ?: return@call null
        rows.map { row -> row.toOpenPairing() ?: return@call null }
    }

    override suspend fun deliver(pairingId: String, envelope: String): RelayResult<DeliverStatus> =
        call(DELIVER, JsonObject(mapOf("p_id" to JsonPrimitive(pairingId), "p_envelope" to JsonPrimitive(envelope)))) { body ->
            val status = ((body as? JsonArray)?.singleOrNull() as? JsonObject)?.get("status")?.jsonPrimitive?.contentOrNull
            when (status) {
                "delivered" -> DeliverStatus.DELIVERED
                "already_delivered" -> DeliverStatus.ALREADY_DELIVERED
                "not_found" -> DeliverStatus.NOT_FOUND
                "invalid_envelope" -> DeliverStatus.INVALID_ENVELOPE
                else -> null
            }
        }

    private suspend fun <T> call(name: String, params: JsonObject, parse: (JsonElement) -> T?): RelayResult<T> {
        val body = try {
            withTimeoutOrNull(callLimitMs) { rpc.call(name, params) } ?: return RelayResult.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return if (looksSignedOut(e.message)) RelayResult.NotSignedIn else RelayResult.Failed
        }
        return parse(body)?.let { RelayResult.Ok(it) } ?: RelayResult.Failed
    }

    private fun JsonElement.toOpenPairing(): OpenPairing? {
        val o = this as? JsonObject ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val id = str("id")?.lowercase()?.takeIf(PairingKeyCheck::isPairingId) ?: return null
        val key = str("tv_public_key")?.takeIf { PairingKeyCheck.decodePublicKey(it) != null } ?: return null
        val expires = str("expires_at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        return OpenPairing(id = id, tvLabel = str("tv_label") ?: return null, tvPublicKey = key, code = str("code") ?: return null, expiresAt = expires)
    }

    private fun looksSignedOut(message: String?): Boolean {
        val m = message?.lowercase().orEmpty()
        return "not_authenticated" in m || "jwt" in m || "42501" in m || "not authenticated" in m
    }

    companion object {
        const val LIST_OPEN = "assistant_pairing_list_open"
        const val DELIVER = "assistant_pairing_deliver"
    }
}

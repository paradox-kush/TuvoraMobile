package com.tuvora.tvos.assistant

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The relay's answers as the TV reads them (backend note `backend-tv-pairing-relay.md`): PostgREST returns a
 * `returns table` RPC as a one-element JSON array; `create` errors arrive as a PostgREST error whose message is the
 * code string. Pure, so the shapes are tested without Supabase. An odd shape is a failure, never "waiting".
 */
object TvPairingWire {
    private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val CODE = Regex("^[A-Z0-9]{4}$")

    fun created(answer: JsonElement): TvPairingCreated {
        val row = firstRow(answer) ?: return TvPairingCreated.Refused(TvPairingCreateRefusal.FAILED)
        val id = row.string("id")?.takeIf { UUID.matches(it) }
        val code = row.string("code")?.takeIf { CODE.matches(it) }
        return if (id != null && code != null) TvPairingCreated.Created(id, code) else TvPairingCreated.Refused(TvPairingCreateRefusal.FAILED)
    }

    fun take(answer: JsonElement): TvPairingTake {
        val row = firstRow(answer) ?: return TvPairingTake(null, null)
        return TvPairingTake(row.string("status"), row.string("envelope")?.takeIf { it.isNotEmpty() })
    }

    /** A thrown `create` error's message → why there is no code. Never shows the message itself. */
    fun createRefusal(errorMessage: String?): TvPairingCreateRefusal {
        val m = errorMessage.orEmpty()
        return when {
            "too_many_pairings" in m -> TvPairingCreateRefusal.TOO_MANY
            "not_authenticated" in m || "JWT" in m || "42501" in m || "not available to OAuth" in m -> TvPairingCreateRefusal.NOT_SIGNED_IN
            else -> TvPairingCreateRefusal.FAILED
        }
    }

    private fun firstRow(answer: JsonElement): JsonObject? = when (answer) {
        is JsonArray -> answer.firstOrNull() as? JsonObject
        is JsonObject -> answer
        else -> null
    }

    private fun JsonObject.string(key: String): String? = when (val v = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) v.contentOrNull else null
        else -> null
    }
}

/** Where Ask keeps its small choices on Apple TV (durable user-defaults tier, see TvStorageTierPolicy). */
object TvAskStorage {
    const val PREFS_KEY_PREFIX = "tuvora.assistant."
}

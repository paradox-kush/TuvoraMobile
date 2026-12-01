package com.nuvio.app.features.iptv

import com.nuvio.app.core.telemetry.api.NamedTelemetryError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Incremental parser for one channel's `get_simple_data_table` response,
 * `{"epg_listings":[prog,…]}`, fed by whatever chunks the transport hands over (boundaries can
 * fall anywhere — mid-token, mid-string, mid-escape).
 *
 * `get_short_epg` returns only now-and-next, so the replay strip's PAST programmes have to come
 * from here — and this is the whole table, which on a 24-hour channel at a provider keeping a
 * fortnight of guide is far more than the guide can show. Nothing is retained but the current
 * element (a few hundred bytes) and the caller's row buffer, and rows outside the window are
 * refused before they can become objects: the XMLTV OOM this codebase already ate came from
 * reading an EPG body whole.
 *
 * The outer key scan is [com.nuvio.app.features.iptv.stalker.StalkerEpgStreamParser]'s, and the
 * element capture is [com.nuvio.app.features.iptv.match.XtreamCatalogIndexParser]'s — the latter
 * can't be reused directly because it requires the body to BE an array and errors on the `{`.
 * Field-level parsing is delegated to [XtreamClient.parseEpgProgramme] over the small captured
 * element, so every lenient quirk (base64, int-or-quoted-string, `has_archive`) behaves exactly as
 * it does on the short-EPG path.
 *
 * Epoch-skew correction ([XtreamEpochSkew]) happens HERE, before the keep-window: [manualOffsetMs]
 * (the per-playlist setting) wins outright; otherwise the response votes the liar equality and a
 * proven liar's epochs get [clockPairOffsetMs] subtracted. While the vote is open, rows wait in a
 * small bounded buffer — the window has to judge CORRECTED epochs, or a shifted panel's forward
 * edge would be refused at parse.
 *
 * Not thread-safe — one instance per response, driven from the transport's reader thread.
 */
internal class XtreamEpgTableParser(
    private val json: Json,
    private val nowMs: Long,
    private val catchUpDays: Int,
    manualOffsetMs: Long? = null,
    private val clockPairOffsetMs: Long? = null,
    private val onProgramme: (XtreamProgram) -> Unit,
) {
    // What the body is, from its first non-whitespace character (NuvioTV XtreamSimpleDataTable's cases).
    private enum class Shape { UNKNOWN, OBJECT, BARE_ARRAY, OTHER }
    private var shape = Shape.UNKNOWN
    /** A bare `[]` closed with nothing inside: PHP's empty table. */
    private var bareArrayEmpty = false

    // Outer scan: hunting `"epg_listings":` then its value.
    /** The `epg_listings` key was read: from here a body that ends early is truncated, not listings-less. */
    private var listingsSeen = false
    /** The listings array (or index-keyed object) opened. */
    private var started = false
    /** The listings ended: their array/object closed, or the value was a scalar (`null`, `false`). */
    private var finished = false
    /** The listings are an object keyed by index (`{"0":{…},"1":{…}}`), as a few panels send them. */
    private var keyed = false
    private var inString = false
    private var escaped = false
    private val lastString = StringBuilder()
    private var pendingListingsColon = false

    // Element capture, once inside the array.
    private var depth = 0
    private var skippingKey = false
    private val element = StringBuilder()

    // Epoch-skew vote (XtreamEpochSkew): with a manual offset the vote never opens and nothing is
    // buffered; otherwise parsed rows wait here (bounded) until the verdict fixes the offset.
    private var resolvedOffsetMs: Long? = manualOffsetMs
    private val pendingRows = ArrayList<XtreamProgram>()
    private var liarVotes = 0
    private var honestVotes = 0

    /** Rows delivered to [onProgramme]. */
    var deliveredCount: Int = 0
        private set

    /** Rows refused by the window/degenerate guards — the memory saving, worth logging. */
    var skippedCount: Int = 0
        private set

    fun feed(chunk: String) {
        for (c in chunk) {
            if (finished) return
            when (shape) {
                Shape.UNKNOWN -> when {
                    // A UTF-8 BOM before the body (PHP files saved "with BOM") is not content: the old whole-body
                    // parser ignored it, and classifying it as OTHER would count a healthy panel as refusing
                    // (precedent: FailoverProbePolicy.xtreamLogin).
                    c.isWhitespace() || c == '\uFEFF' -> Unit
                    c == '{' -> shape = Shape.OBJECT
                    c == '[' -> shape = Shape.BARE_ARRAY
                    else -> { shape = Shape.OTHER; return }   // HTML, a bare string, a number: not a table
                }
                Shape.BARE_ARRAY -> when {
                    c.isWhitespace() -> Unit
                    // `[]` is PHP's empty table; anything inside a bare array is not a table at all.
                    c == ']' -> { bareArrayEmpty = true; finished = true }
                    else -> { shape = Shape.OTHER; return }
                }
                Shape.OTHER -> return
                Shape.OBJECT -> if (started) arrayChar(c) else outerChar(c)
            }
        }
    }

    /**
     * Ends the parse.
     *
     * A body with no listings array, or one cut off mid-array, THROWS rather than reading as "this
     * channel has no guide". The caller DELETEs the channel's rows in the same transaction as the
     * insert, so committing a partial answer would silently replace a good day with half of one —
     * and a panel that errors mid-session answers with an object where the table should be, which
     * as an empty result would be stamped as "fetched" and not retried for six hours.
     *
     * The two failures are separate types so `iptv_load`'s `error_type` tells them apart (the same cases as
     * NuvioTV's `XtreamSimpleDataTable`):
     *  - [EpgTableMissingListingsException]: no `epg_listings` at all — `{"user_info":…}`, `{}`, HTML, a blank
     *    body, a bare string, a NON-empty bare array;
     *  - [EpgTableTruncatedException]: the listings began, then the body ended.
     * Both stay [IllegalStateException]s, as the old `check` throws were. Three shapes are an honest EMPTY table
     * (0 rows, not a failure — so they never count toward [GuideHistoryRefusalPolicy]): PHP's bare `[]`,
     * `{"epg_listings":[]}`, and a scalar listings value such as `"epg_listings":null` or `false`.
     */
    fun finish(): Int {
        when (shape) {
            Shape.UNKNOWN, Shape.OTHER -> throw EpgTableMissingListingsException()
            Shape.BARE_ARRAY -> if (bareArrayEmpty) return 0 else throw EpgTableMissingListingsException()
            Shape.OBJECT -> {
                if (!listingsSeen) throw EpgTableMissingListingsException()
                if (!finished) throw EpgTableTruncatedException()
            }
        }
        // A short table can end with the vote still open — resolve from whatever voted. (A
        // truncated body threw above, so a partial answer can never flush a half-vote.)
        if (resolvedOffsetMs == null) resolveVoteAndFlush()
        return deliveredCount
    }

    // --- outer ------------------------------------------------------------------------------

    private fun outerChar(c: Char) {
        if (inString) {
            when {
                escaped -> { lastString.append(c); escaped = false }
                c == '\\' -> escaped = true
                c == '"' -> inString = false
                else -> lastString.append(c)
            }
            return
        }
        if (pendingListingsColon && !c.isWhitespace()) {
            // The listings value's first character decides what it is (':' may be followed by whitespace only).
            pendingListingsColon = false
            when (c) {
                '[' -> { started = true; depth = 0 }
                '{' -> { started = true; keyed = true; depth = 0 }
                // `null`, `false` or any other scalar: the panel's way of saying "no programmes" — empty, not failed.
                else -> finished = true
            }
            return
        }
        when {
            c == '"' -> { inString = true; lastString.clear() }
            // Only a KEY can be followed by ':': the word inside some other field's VALUE closed its
            // own string, so `lastString` is that value and no ':' follows it.
            c == ':' -> if (lastString.toString() == LISTINGS_KEY) {
                pendingListingsColon = true
                listingsSeen = true
            }
            else -> Unit
        }
    }

    // --- inside the array -------------------------------------------------------------------

    private fun arrayChar(c: Char) {
        if (inString) {
            // An index key of keyed listings (a string at depth 0) is skipped, never captured.
            if (!skippingKey) element.append(c)
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> { inString = false; skippingKey = false }
            }
            return
        }
        when (c) {
            '"' -> {
                inString = true
                skippingKey = keyed && depth == 0
                if (!skippingKey) element.append(c)
            }
            ':' -> if (!(keyed && depth == 0)) element.append(c)
            '{', '[' -> { depth++; element.append(c) }
            '}' -> {
                if (keyed && depth == 0) {
                    // The keyed listings object closed.
                    flush()
                    finished = true
                    return
                }
                if (depth > 0) depth--
                element.append(c)
                if (depth == 0) flush()
            }
            ']' -> {
                if (depth == 0) {
                    flush()
                    if (!keyed) finished = true
                } else {
                    depth--
                    element.append(c)
                    if (depth == 0) flush()
                }
            }
            ',' -> if (depth == 0) flush() else element.append(c)
            else -> element.append(c)
        }
    }

    /** Parses one captured element and admits it, or counts it out. Garbage is skipped, never fatal. */
    private fun flush() {
        val text = element.toString().trim()
        element.clear()
        if (text.isEmpty()) return
        val obj = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: run {
            skippedCount++
            return
        }
        val programme = runCatching { XtreamClient.parseEpgProgramme(obj) }.getOrNull() ?: run {
            skippedCount++
            return
        }

        val resolved = resolvedOffsetMs
        if (resolved != null) {
            admit(programme.shiftedBy(resolved))
            return
        }

        // Vote from the raw fields (the string is never stored; parseEpgProgramme already
        // multiplied the epoch to ms, so the vote reads the element's own seconds).
        when (XtreamEpochSkew.vote(obj.rawString("start"), obj.rawString("start_timestamp")?.trim()?.toLongOrNull())) {
            true -> liarVotes++
            false -> honestVotes++
            null -> Unit
        }
        pendingRows.add(programme)
        if (liarVotes + honestVotes >= XtreamEpochSkew.SAMPLE_VOTE_CAP ||
            pendingRows.size >= XtreamEpochSkew.PENDING_ROW_CAP
        ) {
            resolveVoteAndFlush()
        }
    }

    /** Fixes the response's offset from the vote and releases the held rows in arrival order. */
    private fun resolveVoteAndFlush() {
        val offset = XtreamEpochSkew.effectiveOffsetMs(
            null,
            XtreamEpochSkew.verdict(liarVotes, honestVotes),
            clockPairOffsetMs,
        )
        resolvedOffsetMs = offset
        pendingRows.forEach { admit(it.shiftedBy(offset)) }
        pendingRows.clear()
    }

    /** The window judges CORRECTED epochs — the reason rows wait for the vote at all. */
    private fun admit(programme: XtreamProgram) {
        if (!CatchUpEpgPolicy.keepsRow(programme.startMs, programme.endMs, nowMs, catchUpDays)) {
            skippedCount++
            return
        }
        deliveredCount++
        onProgramme(programme)
    }

    private fun JsonObject.rawString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val LISTINGS_KEY = "epg_listings"
    }
}

/** The `get_simple_data_table` body held no `epg_listings` array: the panel answered something else (an error object). */
internal class EpgTableMissingListingsException :
    IllegalStateException("expected an epg_listings array, got none"), NamedTelemetryError {
    override val telemetryErrorName: String get() = "EpgTableMissingListingsException"
}

/** The `epg_listings` array never closed: the body was cut off mid-table. */
internal class EpgTableTruncatedException :
    IllegalStateException("epg_listings response ended mid-array"), NamedTelemetryError {
    override val telemetryErrorName: String get() = "EpgTableTruncatedException"
}

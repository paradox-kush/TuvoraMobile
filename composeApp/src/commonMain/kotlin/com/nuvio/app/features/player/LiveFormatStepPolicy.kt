package com.nuvio.app.features.player

/**
 * Lab S7c / B298: a live `.m3u8` link that answers an HTML page (or anything the engine cannot read) while the
 * provider serves the same stream as raw MPEG-TS under `.ts`. Reference players switch to the `.ts` form once;
 * Tuvora re-minted and re-requested the `.m3u8` through the whole reconnect ladder (five times on the phone).
 *
 * This is the pure decision: a first open that failed on the format (or ended with no text at all, as libmpv's
 * "loading failed" does) tries the `.ts` form ONCE, on a freshly minted link for a single-use (Stalker) source
 * — a spent link is never re-requested — before the bounded reconnect ladder. A URL rewrite only, so every
 * engine gets it (Android Media3 and libmpv, iOS libmpv). Twin of NuvioTV's `LiveFormatLadderPolicy`
 * sibling rule (same URL shapes).
 */
internal object LiveFormatStepPolicy {

    enum class Step { TS_FORM }

    fun next(
        url: String?,
        singleUse: Boolean,
        formatFailure: Boolean,
        openFailedWithoutText: Boolean,
        tried: Set<Step>,
    ): Step? {
        if (url == null || !(formatFailure || openFailedWithoutText)) return null
        if (Step.TS_FORM in tried) return null
        return Step.TS_FORM.takeIf { tsFormOf(url, singleUse) != null }
    }

    /** The URL a (fresh) link is opened at while [step] applies; unchanged when it has no `.ts` form. */
    fun apply(step: Step, url: String, singleUse: Boolean): String = when (step) {
        Step.TS_FORM -> tsFormOf(url, singleUse) ?: url
    }

    /**
     * The `.ts` form of a live `.m3u8` link, query kept (a play token rides it); null when there is none to guess.
     *  - Any link: the Xtream shape `http://host/[live/]user/pass/123.m3u8[?q]`.
     *  - A single-use (minted) link also: any path ending `.m3u8`, or an `extension=m3u8` parameter (Ministra). It is
     *    minted per open by the portal that serves both forms; a reusable non-Xtream URL is never guessed at.
     */
    fun tsFormOf(url: String, singleUse: Boolean): String? {
        val base = url.substringBefore('?')
        val query = url.substring(base.length)
        if (XTREAM_LIVE_M3U8.matches(base)) return base.dropLast(M3U8.length) + ".ts" + query
        if (!singleUse) return null
        if (base.endsWith(M3U8, ignoreCase = true) && base.substringAfter("://").contains('/')) {
            return base.dropLast(M3U8.length) + ".ts" + query
        }
        if (EXTENSION_M3U8.containsMatchIn(query)) {
            return base + EXTENSION_M3U8.replace(query) { it.groupValues[1] + "ts" }
        }
        return null
    }

    private const val M3U8 = ".m3u8"
    private val EXTENSION_M3U8 = Regex("([?&]extension=)m3u8(?=&|$)", RegexOption.IGNORE_CASE)
    private val XTREAM_LIVE_M3U8 =
        Regex("^https?://[^/?#]+(/live)?/[^/?#]+/[^/?#]+/\\d+\\.m3u8$", RegexOption.IGNORE_CASE)
}

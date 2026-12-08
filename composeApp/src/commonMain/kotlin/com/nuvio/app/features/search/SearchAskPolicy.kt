package com.nuvio.app.features.search

import com.nuvio.app.core.contracts.QueryKind

/**
 * What the Ask row under the Search field shows (DR-56, OPTION_B_ASK_IN_SEARCH_DESIGN.md §3). Takes plain values and
 * names no assistant object (ports, not globals). Pure; `:tvosCore` compiles it.
 */
sealed interface SearchAskRowState {
    /** S8: Ask is not offered or is hidden. The row is not composed: no gap, no placeholder. */
    data object Hidden : SearchAskRowState

    /** No query, or a single character (S1 to S3). [subline] names the plan when not connected. [examples]: S2. */
    data class Idle(val subline: String, val examples: Boolean) : SearchAskRowState

    /** A query of two or more characters (S4 to S6): reads `Ask about "‹text›"`. [text] is trimmed, spaces collapsed. */
    data class Query(val text: String, val kind: QueryKind) : SearchAskRowState {
        /** S5 adds a sub-line; S4 has none. */
        val subline: String? get() = if (kind == QueryKind.QuestionLike) SearchAskPolicy.SUBLINE_QUESTION else null
    }
}

object SearchAskPolicy {
    const val TITLE_IDLE = "Ask"
    const val SUBLINE_IDLE = "Describe what you want, in your own words"
    const val SUBLINE_NOT_CONNECTED = "Uses your own ChatGPT plan"
    const val SUBLINE_QUESTION = "Ask can answer questions like this"
    const val TAG_NEW = "New"
    const val CLOSE_EXAMPLES = "Close"
    val EXAMPLES: List<String> = listOf(
        "Something like Severance, but funny",
        "A film under two hours for tonight",
        "Tidy my Home rows",
    )

    /** A query is only offered to Ask from this many characters of its trimmed text (S4). */
    const val MIN_QUERY_CHARS = 2

    /** A question-like query has this many words or more. Language-neutral on purpose: no word lists. */
    const val QUESTION_MIN_WORDS = 4

    fun title(query: String): String = "Ask about \"$query\""

    /** Trimmed, and runs of whitespace count as one space. */
    fun normalize(query: String): String = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * Question-like when the normalized query has four or more words or ends with `?`; otherwise title-like. Blank
     * and one-character queries are [QueryKind.None]. Only changes a sub-line: never what a tap does, never hides
     * results, never sends. It also feeds telemetry as an enum.
     */
    fun queryKind(query: String): QueryKind {
        val q = normalize(query)
        if (q.length < MIN_QUERY_CHARS) return QueryKind.None
        val words = q.count { it == ' ' } + 1
        return if (words >= QUESTION_MIN_WORDS || q.endsWith("?") || q.endsWith("？")) QueryKind.QuestionLike else QueryKind.TitleLike
    }

    /**
     * The row for these inputs. [showExamples] is the caller's `AskEducationPolicy.showExamples`; it only matters while
     * idle. A query keeps the row in the same place with different words (S4 to S6).
     */
    fun row(askInNavigation: Boolean, connected: Boolean, query: String, showExamples: Boolean): SearchAskRowState {
        if (!askInNavigation) return SearchAskRowState.Hidden
        val kind = queryKind(query)
        if (kind != QueryKind.None) return SearchAskRowState.Query(normalize(query), kind)
        return SearchAskRowState.Idle(
            subline = if (connected) SUBLINE_IDLE else SUBLINE_NOT_CONNECTED,
            examples = showExamples,
        )
    }
}

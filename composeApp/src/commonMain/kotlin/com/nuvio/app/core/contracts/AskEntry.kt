package com.nuvio.app.core.contracts

/**
 * Where an open of Ask came from (DR-56, OPTION_B_ASK_IN_SEARCH_DESIGN.md §5). Pure and Compose-free on purpose: it is
 * shared by the Search row (a non-fork file that may not name the assistant feature) and the assistant's telemetry, and
 * `:tvosCore` compiles it. [key] is the closed `assistant_entry.entry` vocabulary; never user text.
 */
enum class AskEntry(val key: String) {
    /** The tablet pill's Ask item. Desktop and the TVs report their own navigation entries under the same key. */
    Nav("nav"),
    /** Search's Ask row with no query typed (S1 to S3). */
    SearchRowIdle("search_row_idle"),
    /** Search's Ask row reading `Ask about "…"` (S4 to S6). */
    SearchRowQuery("search_row_query"),
    /** One of the three example chips (E2). */
    SearchExample("search_example"),
    /** Anything else (Settings, a menu item). */
    Other("other"),
}

/** What a Search query looks like, for the row's sub-line and for telemetry. Never sent anywhere as text. */
enum class QueryKind(val key: String) {
    None("none"),
    TitleLike("title_like"),
    QuestionLike("question_like"),
}

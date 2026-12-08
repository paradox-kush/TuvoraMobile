package com.nuvio.app.features.search.ask

import com.nuvio.app.core.contracts.QueryKind
import com.nuvio.app.features.search.SearchAskPolicy
import com.nuvio.app.features.search.SearchAskRowState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** DR-56 §3: the Ask row's states S1 to S8 and the language-neutral question test (OPTION_B_ASK_IN_SEARCH_DESIGN.md §3.4). */
class SearchAskPolicyTest {
    private val queries = listOf("", " ", "a", "du", "dune", "who directed dune?", "something funny for tonight", "  ", "What We Do in the Shadows")

    @Test
    fun `the row is hidden whenever Ask is not offered for any query and any flags`() {
        for (q in queries) for (connected in listOf(true, false)) for (examples in listOf(true, false)) {
            assertEquals(SearchAskRowState.Hidden, SearchAskPolicy.row(false, connected, q, examples), "q=\"$q\" connected=$connected examples=$examples")
        }
    }

    @Test
    fun `a blank or one character query is idle`() {
        for (q in listOf("", "   ", "a", "  a  ", "?")) {
            assertIs<SearchAskRowState.Idle>(SearchAskPolicy.row(true, true, q, false), "q=\"$q\"")
        }
    }

    @Test
    fun `two characters make it a query`() {
        val row = assertIs<SearchAskRowState.Query>(SearchAskPolicy.row(true, true, "du", false))
        assertEquals("du", row.text)
    }

    @Test
    fun `dune is title-like`() {
        assertEquals(QueryKind.TitleLike, SearchAskPolicy.queryKind("dune"))
        assertNull(assertIs<SearchAskRowState.Query>(SearchAskPolicy.row(true, true, "dune", false)).subline, "S4 has no sub-line")
    }

    @Test
    fun `four or more words or a question mark is question-like`() {
        assertEquals(QueryKind.QuestionLike, SearchAskPolicy.queryKind("something funny for tonight"))
        assertEquals(QueryKind.QuestionLike, SearchAskPolicy.queryKind("who directed dune?"))
        assertEquals(QueryKind.QuestionLike, SearchAskPolicy.queryKind("dune?"))
        assertEquals(SearchAskPolicy.SUBLINE_QUESTION, assertIs<SearchAskRowState.Query>(SearchAskPolicy.row(true, true, "who directed dune?", false)).subline)
    }

    @Test
    fun `three words stay title-like with no question mark`() {
        assertEquals(QueryKind.TitleLike, SearchAskPolicy.queryKind("the dark knight"))
    }

    @Test
    fun `whitespace is trimmed and a run of spaces counts once`() {
        assertEquals(QueryKind.TitleLike, SearchAskPolicy.queryKind("  the     dark   knight  "))
        assertEquals(QueryKind.QuestionLike, SearchAskPolicy.queryKind("  the dark   knight rises"))
        assertEquals("the dark knight", assertIs<SearchAskRowState.Query>(SearchAskPolicy.row(true, true, "  the   dark knight ", false)).text)
    }

    @Test
    fun `blank and one character queries have no kind`() {
        assertEquals(QueryKind.None, SearchAskPolicy.queryKind(""))
        assertEquals(QueryKind.None, SearchAskPolicy.queryKind("   "))
        assertEquals(QueryKind.None, SearchAskPolicy.queryKind("x"))
    }

    @Test
    fun `idle shows the plan sub-line when ChatGPT is not connected and the normal one when it is`() {
        assertEquals(SearchAskPolicy.SUBLINE_IDLE, assertIs<SearchAskRowState.Idle>(SearchAskPolicy.row(true, true, "", false)).subline)
        assertEquals(SearchAskPolicy.SUBLINE_NOT_CONNECTED, assertIs<SearchAskRowState.Idle>(SearchAskPolicy.row(true, false, "", false)).subline)
    }

    @Test
    fun `a query row reads the same whether or not ChatGPT is connected`() {
        assertEquals(SearchAskPolicy.row(true, true, "dune", false), SearchAskPolicy.row(true, false, "dune", false), "S6 does not nag")
    }

    @Test
    fun `examples are on only when the caller asks and only while idle`() {
        assertEquals(true, assertIs<SearchAskRowState.Idle>(SearchAskPolicy.row(true, true, "", true)).examples)
        assertEquals(false, assertIs<SearchAskRowState.Idle>(SearchAskPolicy.row(true, true, "", false)).examples)
        assertIs<SearchAskRowState.Query>(SearchAskPolicy.row(true, true, "dune", true), "a query closes the examples up")
    }

    @Test
    fun `the three examples are the approved ones`() {
        assertEquals(
            listOf("Something like Severance, but funny", "A film under two hours for tonight", "Tidy my Home rows"),
            SearchAskPolicy.EXAMPLES,
        )
    }

    @Test
    fun `the row title quotes the query`() {
        assertEquals("Ask about \"dune\"", SearchAskPolicy.title("dune"))
    }
}

package com.nuvio.app.features.assistant

import com.nuvio.app.features.assistant.api.AnswerBlock
import com.nuvio.app.features.assistant.api.DropReason
import com.nuvio.app.features.assistant.api.GenNode
import com.nuvio.app.features.assistant.api.HandedOutKind
import com.nuvio.app.features.assistant.api.TableCell
import com.nuvio.app.features.assistant.api.ToolValue
import com.nuvio.app.features.assistant.api.TurnToolFacts
import com.nuvio.app.features.assistant.api.ValidatedAnswer
import com.nuvio.app.features.assistant.internal.genui.AnswerValidator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Registry v1 rules, modelled on the Phase 0 probe's checks (probe/genui/run.mjs) and PATTERN §3.3. */
class AnswerValidatorTest {
    // ------------------------------------------------------------------ tiny builders
    private fun s(v: String) = GenNode.Str(v)
    private fun arr(vararg items: GenNode) = GenNode.Arr(items.toList())
    private fun strs(vararg v: String) = GenNode.Arr(v.map { GenNode.Str(it) })
    private fun call(name: String, vararg args: GenNode) = GenNode.Call(name, args.toList())
    private fun fact(ref: String) = GenNode.Obj(mapOf("f" to GenNode.Str(ref)))
    private fun answer(vararg blocks: GenNode) = call("Answer", arr(*blocks))
    private fun num(v: Double) = ToolValue.Num(v)
    private fun obj(vararg f: Pair<String, ToolValue>) = ToolValue.Obj(f.toMap())

    private val titles = setOf("tt6751668", "tt0364569", "tt1190539", "tt0000004", "tt0000005")
    private val facts = TurnToolFacts(
        results = mapOf(
            "r1" to obj("episodes_left" to num(6.0), "percent" to num(40.0), "season" to num(2.0)),
            "r2" to obj(
                "groups" to ToolValue.Arr((1..25).map { obj("name" to ToolValue.Str("Group $it"), "count" to num(it.toDouble())) }),
                "hidden" to num(214.0),
            ),
            "r3" to ToolValue.Arr(titles.map { obj("id" to ToolValue.Str(it)) }),
        ),
        handedOut = mapOf(
            HandedOutKind.TITLE to titles,
            HandedOutKind.PROGRAMME to setOf("pg1", "pg2"),
            HandedOutKind.PROGRESS to setOf("tt-severance"),
        ),
        titleNames = mapOf("tt6751668" to "Parasite", "tt0364569" to "Oldboy"),
        titleToolsCalled = true,
    )

    private fun laid(result: ValidatedAnswer): ValidatedAnswer.Laid = assertIs<ValidatedAnswer.Laid>(result)

    @Test
    fun `the probe's suggestion example passes whole`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call("Text", s("Three tense ones under two hours.")),
                    call("Posters", strs("tt6751668", "tt0364569", "tt1190539"), s("Tense and short")),
                    call("Chips", strs("Only films from the 2010s", "Make it a collection")),
                ),
                facts,
            ),
        )
        assertEquals(3, r.blocks.size, "all blocks kept")
        assertTrue(r.drops.isEmpty(), "nothing dropped")
        assertTrue(r.isSuggestions, "posters make it Suggestions")
    }

    @Test
    fun `stats take fact references that resolve and nothing typed in`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call("Text", s("You're halfway through.")),
                    call("Stats", arr(call("Stat", fact("r1.episodes_left"), s("in this season")), call("Stat", fact("r1.percent")), call("Stat", GenNode.Num(7.0)), call("Stat", fact("r1.missing")))),
                ),
                facts,
            ),
        )
        val stats = r.blocks.filterIsInstance<AnswerBlock.Stats>().single()
        assertEquals(listOf("r1.episodes_left", "r1.percent"), stats.items.map { it.fact.ref }, "only resolving refs")
        assertEquals(num(6.0), stats.items[0].fact.value, "value from the tool")
        assertTrue(DropReason.WRONG_TYPE in r.drops, "typed number dropped")
        assertTrue(DropReason.FACT_NOT_RESOLVED in r.drops, "unknown field dropped")
        assertFalse(r.isSuggestions, "no posters: Answer")
    }

    @Test
    fun `a stats block with nothing resolving is dropped`() {
        val r = laid(AnswerValidator.validate(answer(call("Text", s("Here.")), call("Stats", arr(call("Stat", s("6"))))), facts))
        assertTrue(r.blocks.none { it is AnswerBlock.Stats }, "empty Stats dropped")
    }

    @Test
    fun `poster ids must come from a title tool in this turn`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("Posters", strs("tt6751668", "tt-from-memory", "tt0364569", "tt1190539", "pg1"), s("Picks"), s("tt-unknown"))),
                facts,
            ),
        )
        val row = r.blocks.filterIsInstance<AnswerBlock.Posters>().single()
        assertEquals(listOf("tt6751668", "tt0364569", "tt1190539"), row.ids, "unknown and programme ids dropped")
        assertEquals(null, row.anchor, "anchor not from tools ignored")
        assertEquals(2, r.drops.count { it == DropReason.ID_NOT_FROM_TOOLS }, "counted")
    }

    @Test
    fun `a posters row with no valid id is dropped and never drawn as text`() {
        val r = AnswerValidator.validate(answer(call("Posters", strs("made-up-1", "made-up-2"))), facts)
        assertIs<ValidatedAnswer.Unusable>(r, "no valid block and no prose: G1")
    }

    @Test
    fun `guide and progress take ids from their own tools`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("Guide", strs("pg1", "tt6751668")), call("Progress", s("tt-severance")), call("Progress", s("tt6751668"))),
                facts,
            ),
        )
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Guide(listOf("pg1")), AnswerBlock.Progress("tt-severance")), r.blocks, "ids per kind")
    }

    @Test
    fun `a second guide block is dropped - the probe's one miss`() {
        val r = laid(AnswerValidator.validate(answer(call("Guide", strs("pg1")), call("Guide", strs("pg2"))), facts))
        assertEquals(1, r.blocks.count { it is AnswerBlock.Guide }, "one Guide")
        assertTrue(DropReason.TOO_MANY_OF_KIND in r.drops, "counted")
    }

    @Test
    fun `more than six blocks are cut and text is limited to two`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call("Text", s("One.")), call("Text", s("Two.")), call("Text", s("Three.")),
                    call("Stats", arr(call("Stat", fact("r1.season")))), call("Progress", s("tt-severance")),
                    call("Guide", strs("pg1")), call("Chips", strs("More")),
                ),
                facts,
            ),
        )
        assertEquals(2, r.blocks.count { it is AnswerBlock.Text }, "two Text")
        assertTrue(r.blocks.none { it is AnswerBlock.Chips }, "the seventh block is cut")
        assertTrue(DropReason.TOO_MANY_BLOCKS in r.drops && DropReason.TOO_MANY_OF_KIND in r.drops, "both counted")
    }

    @Test
    fun `a sentence with a number no tool returned is dropped and the rest stays`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("Text", s("You have 6 episodes left. That is about 90 hours of TV. Enjoy it."))),
                facts,
            ),
        )
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("You have 6 episodes left. Enjoy it.")), r.blocks, "90 is not a tool value")
        assertTrue(DropReason.NUMBER_NOT_FROM_TOOLS in r.drops, "counted")
    }

    @Test
    fun `numbers are read with separators and percent`() {
        val r = laid(AnswerValidator.validate(answer(call("Text", s("You hid 214 channels. 40% done."))), facts))
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("You hid 214 channels. 40% done.")), r.blocks, "both from tools")
        assertEquals(listOf(1234.0, 4.5), AnswerValidatorNumbers.of("1,234 and 4.5"), "1,234 and 4.5")
    }

    @Test
    fun `text is one plain line cut at a sentence end and links go`() {
        val long = List(20) { "This is sentence number one of many." }.joinToString(" ")
        val r = laid(AnswerValidator.validate(answer(call("Text", s("**Hello**\nthere. See https://example.com for more. $long"))), facts))
        val body = (r.blocks.single() as AnswerBlock.Text).body
        assertTrue(body.length <= AnswerValidator.TEXT_MAX, "≤ 280")
        assertTrue(body.startsWith("Hello there."), "markup and line break gone")
        assertFalse(body.contains("http"), "link sentence dropped")
        assertTrue(body.endsWith("."), "cut at a sentence end")
    }

    @Test
    fun `a thin posters row folds into the first row`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call("Posters", strs("tt6751668", "tt0364569", "tt1190539"), s("Best matches")),
                    call("Posters", strs("tt0000004", "tt0000005"), s("Older")),
                ),
                facts,
            ),
        )
        val rows = r.blocks.filterIsInstance<AnswerBlock.Posters>()
        assertEquals(1, rows.size, "folded")
        assertEquals(5, rows.single().ids.size, "ids moved into row 1")
    }

    @Test
    fun `save as a collection needs a posters row`() {
        val r = laid(AnswerValidator.validate(answer(call("Text", s("Nothing to save.")), call("SaveAsCollection", s("Mine"))), facts))
        assertTrue(r.blocks.none { it is AnswerBlock.SaveAsCollection }, "dropped")
        assertTrue(DropReason.SAVE_WITHOUT_POSTERS in r.drops, "counted")
    }

    @Test
    fun `sources appear only when web search ran and are added if the model left them out`() {
        val noWeb = laid(AnswerValidator.validate(answer(call("Text", s("Hi.")), call("Sources")), facts))
        assertTrue(noWeb.blocks.none { it == AnswerBlock.Sources }, "no web search: no Sources")
        val web = laid(AnswerValidator.validate(answer(call("Text", s("It won."))), facts.copy(webSearchRan = true)))
        assertEquals(AnswerBlock.Sources, web.blocks.last(), "device adds Sources at the end")
    }

    @Test
    fun `unknown components and features outside the profile drop only their block`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("Text", s("Kept.")), call("Button", s("Delete everything")), call("Chips", arr(GenNode.Unsupported("query")))),
                facts,
            ),
        )
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("Kept.")), r.blocks, "only the valid block")
        assertTrue(DropReason.UNKNOWN_COMPONENT in r.drops && DropReason.UNSUPPORTED_FEATURE in r.drops, "both counted")
    }

    @Test
    fun `in a suggestion request a list of titles from memory is dropped and prose is the fallback`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("List", strs("The Handmaiden", "Memories of Murder"), s("Try these"))),
                facts,
                prose = "I couldn't confirm those in your catalog.",
                suggestionRequest = true,
            ),
        )
        assertTrue(r.fellBackToProse, "fallback")
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("I couldn't confirm those in your catalog.")), r.blocks, "prose as Text")
        assertTrue(DropReason.RECOMMENDATION_NOT_FROM_TOOLS in r.drops, "counted")

        val fromTools = laid(AnswerValidator.validate(answer(call("List", strs("Parasite", "Oldboy"))), facts, suggestionRequest = true))
        assertEquals(listOf<AnswerBlock>(AnswerBlock.ListOfWords(listOf("Parasite", "Oldboy"), null)), fromTools.blocks, "tool titles allowed")
    }

    @Test
    fun `chips alone are not an answer`() {
        val r = AnswerValidator.validate(answer(call("Chips", strs("Try again"))), facts)
        assertIs<ValidatedAnswer.Unusable>(r, "G1 rather than an empty card")
    }

    @Test
    fun `no root falls back to prose and never shows OpenUI Lang`() {
        val r = laid(AnswerValidator.validate(null, facts, prose = "root = Answer([t])\nSure, here it is."))
        assertEquals(listOf<AnswerBlock>(AnswerBlock.Text("Sure, here it is.")), r.blocks, "statement line removed")
        assertIs<ValidatedAnswer.Unusable>(AnswerValidator.validate(call("Text", s("not a root")), facts), "wrong root and no prose")
    }

    @Test
    fun `a list drawn from a tool result says how many more there are`() {
        val r = laid(
            AnswerValidator.validate(
                answer(call("List", GenNode.Obj(mapOf("each" to s("r2.groups"), "show" to s("name"), "detail" to s("count"))), s("Your groups"))),
                facts,
            ),
        )
        val list = r.blocks.single() as AnswerBlock.ListFromTool
        assertEquals(20, list.rows.size, "20 rows")
        assertEquals(5, list.moreCount, "and 5 more")
    }

    @Test
    fun `a table cell that does not resolve drops its row and words are marked`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call(
                        "Table",
                        strs("What", "How many"),
                        arr(arr(s("Hidden channels"), fact("r2.hidden")), arr(s("Ghosts"), fact("r2.nope"))),
                    ),
                ),
                facts,
            ),
        )
        val table = r.blocks.single() as AnswerBlock.Table
        assertEquals(1, table.rows.size, "unresolved row dropped")
        assertIs<TableCell.Fact>(table.rows[0][1], "fact cell")
        assertTrue(table.hasModelWords, "In the assistant's words")
    }

    @Test
    fun `fact references walk into lists by index`() {
        assertEquals(ToolValue.Str("Group 3"), AnswerValidator.resolve("r2.groups.2.name", facts), "index path")
        assertEquals(null, AnswerValidator.resolve("r9.anything", facts), "unknown handle")
    }

    @Test
    fun `over-long chips and names are cut at a word end`() {
        val r = laid(
            AnswerValidator.validate(
                answer(
                    call("Text", s("Here.")),
                    call("Chips", strs("Make a collection of every Korean thriller from the last decade please")),
                ),
                facts,
            ),
        )
        val chip = (r.blocks[1] as AnswerBlock.Chips).requests.single()
        assertTrue(chip.length <= AnswerValidator.CHIP_MAX, "≤ 48")
        assertFalse(chip.endsWith(" "), "word end")
    }
}

/** Exposes the internal number reader to this test without widening the validator's API. */
private object AnswerValidatorNumbers {
    fun of(text: String): List<Double> = AnswerValidator.numbersIn(text)
}

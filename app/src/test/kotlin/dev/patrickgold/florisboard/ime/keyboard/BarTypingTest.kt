package dev.patrickgold.florisboard.ime.keyboard

import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.AutoCorrection
import dev.patrickgold.florisboard.ime.nlp.CompoundPrefix
import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import dev.patrickgold.florisboard.ime.text.composing.Appender
import dev.patrickgold.florisboard.ime.text.composing.Composer
import dev.patrickgold.florisboard.ime.text.composing.HangulUnicode
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The translate bar with a small dictionary behind it, and the keys as `KeyboardManager` hands them on. */
class BarTypingTest {
    @BeforeTest
    fun start() = TouchTrace.typeInto(TouchTrace.Place.BAR)

    @AfterTest
    fun end() {
        TouchTrace.forget(TouchTrace.Place.BAR)
        TouchTrace.typeInto(TouchTrace.Place.APP)
    }

    private class Bar : BarTyping.Help {
        val typing = BarTyping(this)
        var field = FieldText("")
        val text get() = field.text.replaceRange(field.cursor, field.cursor, "|")

        /** What Space makes of a word, the word before a finished one, and a word on its own. */
        val corrections = mutableMapOf("teh" to "the", "cornel" to "colonel", "yprk" to "York", "frpm" to "from")
        val revisions = mapOf(
            "hone and" to "home", "hone from" to "home", "new york" to "New", "new yprk" to "New",
            "their busy" to "they're",
        )
        val capitals = mapOf("i" to "I", "monday" to "Monday")

        /** Every word that was asked about, with whether all of its letters had their taps. */
        val asked = mutableListOf<Pair<String, Boolean>>()

        /** What the user is known to have meant, as typed. */
        val meant = mutableListOf<String>()
        private val held = PendingUndo<AutoCorrection>()

        override var composer: Composer = Appender
        override var convertsInput = false
        override var writesSpaces = true
        override var tightensSpaces = false
        override var deletesGlidesWhole = false
        override val punctuation = PunctuationRule.Fallback.copy(id = "test", symbolsTighteningSpace = ".,?!:;")

        override fun contentOf(field: FieldText): EditorContent {
            val before = field.text.substring(0, field.cursor)
            val start = before.length - before.takeLastWhile { it.isLetterOrDigit() || it == '\'' }.length
            val range = if (start == before.length) EditorRange.Unspecified else EditorRange(start, before.length)
            return EditorContent(field.text, 0, EditorRange.cursor(field.cursor), range, range)
        }

        override fun continuesWord(word: String, next: Char) = word.isNotEmpty() && next == '\''

        override fun answerAtWordEnd(content: EditorContent, endingChar: Char?): BarTyping.Answer {
            val word = content.composingText
            asked += word to (TouchTrace.pointsFor(word) != null)
            val corrected = corrections[word.lowercase()].takeUnless { typing.staysAsTyped(content) }
            val before = content.textBeforeSelection.removeSuffix(word)
            val previous = before.trimEnd(' ').takeLastWhile { it.isLetter() }
            val revised = revisions["$previous $word".lowercase()] ?: revisions["$previous $corrected"]
            val revision = revised?.let {
                WordRevision(
                    typed = previous,
                    revised = it,
                    start = before.trimEnd(' ').length - previous.length,
                    between = before.takeLastWhile { char -> char == ' ' },
                    next = corrected ?: word,
                    onlyAtSentenceEnd = it == "they're",
                )
            }
            val others = if (corrected == "the") listOf(WordSuggestionCandidate("ten")) else emptyList()
            return BarTyping.Answer(corrected, others, revision)
        }

        override fun capitalOf(word: String, before: String) = capitals[word]
        override fun revisionBeforePicked(content: EditorContent) = answerAtWordEnd(content, null).revision
        override fun isUndoneRevision(revision: WordRevision) = revision.typed in meant
        override fun notePicked(typed: String, picked: String, compound: CompoundPrefix?) = Unit
        override fun hold(undo: AutoCorrection, isWordOpen: Boolean) {
            held.hold(undo, isWordOpen)?.let(::confirm)
        }
        override fun confirm(undo: AutoCorrection) {
            meant += undo.typedForUndo
        }

        private fun press(code: Int, write: () -> FieldText) {
            held.onKey(code)?.let(::confirm)
            field = write()
        }

        /** Types [text], where `<` is a Backspace and a line break is Enter. */
        fun type(text: String) = apply {
            for (char in text) {
                if (char.isLetter()) TouchTrace.markPendingExact()
                when (char) {
                    ' ' -> press(KeyCode.SPACE) { typing.space(field) }
                    '<' -> press(KeyCode.DELETE) { typing.delete(field) }
                    '\n' -> press(KeyCode.ENTER) { typing.breakLine(field) }
                    else -> press(char.code) { typing.type(field, char.toString()) }
                }
            }
        }

        /** One key that writes all of [text]. */
        fun key(text: String) = apply { press(text.codePointAt(0)) { typing.type(field, text) } }
        fun pick(word: String, isWord: Boolean = true) = apply { field = typing.pick(field, word, isWord) }
        fun glide(word: String) = apply { field = typing.glide(field, word) }
        fun at(cursor: Int) = apply { field = FieldText(field.text, cursor) }
        val offeredBack get() = typing.offersBack(contentOf(field)).map { it.text.toString() }
        fun takeBack(typed: String) = apply { field = typing.takeBackFromStrip(field, typed) }
    }

    private fun bar(text: String) = Bar().type(text)

    /** The bar holding [text], with the cursor at `|`, that came there by no key. */
    private fun dictated(text: String) = Bar().apply { field = FieldText(text.replace("|", ""), text.indexOf('|')) }

    // The word at the cursor

    @Test
    fun `a word typed in the bar is asked about with its taps`() {
        assertEquals(listOf("so" to true, "cant" to true, "wait" to true), bar("so cant wait ").asked)
        assertEquals("cart" to true, bar("cat<rt ").asked.last(), "a backspace takes its tap along")
    }

    @Test
    fun `words that were not typed are asked about without taps`() {
        assertEquals("cant" to false, dictated("so ca|").type("nt ").asked.last())
    }

    @Test
    fun aCompoundUndoKeepsThePrefixInItsMeaning() {
        val bar = Bar().apply { corrections["trem"] = "term" }
        assertEquals("a long-term |", bar.type("a long-trem ").text)
        assertEquals("a long-trem|", bar.type("<").text)
        assertEquals("a long-trem |", bar.type(" ").text)
        assertEquals(listOf("long-trem"), bar.meant)
    }

    @Test
    fun `Space corrects the word it ends`() {
        assertEquals("so the cat |", bar("so teh cat ").text)
        assertEquals("in the |end", dictated("in teh| end").type(" ").text, "the space that stands there is that one")
        assertEquals("in the  |end", dictated("in teh| end").type("  ").text, "but not of a second one")
    }

    @Test
    fun `a mark or an emoji ends a word as well`() {
        assertEquals("so the, cat|", bar("so teh, cat").text)
        assertEquals("(the)|", bar("(teh)").text)
        assertEquals("so the❤️|", bar("so teh").key("❤️").text)
        assertEquals("so the!!|", bar("so teh").key("!!").text)
    }

    @Test
    fun `a mark takes the space that ended a corrected word`() {
        assertEquals("so the,|", bar("so teh ,").text)
        assertEquals("so cat ,|", bar("so cat ,").text, "but not one behind a word typed right")
        assertEquals("so the (|", bar("so teh (").text)
        val tightening = Bar().apply { tightensSpaces = true }
        assertEquals("so cat,|", tightening.type("so cat ,").text)
    }

    @Test
    fun `a line break corrects what was just typed`() {
        assertEquals("so the\n|", bar("so teh\n").text)
        assertEquals("so teh\n|", dictated("so teh|").type("\n").text, "not what was dictated or pasted")
    }

    @Test
    fun `a name or an address that goes on behind a mark is put back`() {
        assertEquals("ask cornel.holton|", bar("ask cornel.holton").text)
        assertEquals("ask colonel. Holton|", bar("ask cornel. Holton").text)
        assertEquals("cornel-holton@|", bar("cornel-holton@").text)
        assertEquals("cornel.de|", bar("cornel").key(".de").text)
    }

    @Test
    fun `a shape-based language converts its letters and writes no space`() {
        val bar = Bar().apply { convertsInput = true; writesSpaces = false; corrections["ni"] = "你" }
        assertEquals("你|", bar.type("ni ").text)
        assertEquals("ni|", bar.type("<").text)
        assertEquals("你|", bar.type(" ").text, "taken back, it can still be converted")
    }

    @Test
    fun `text written over what is marked belongs to no word`() {
        val bar = bar("so teh cat")
        bar.field = FieldText("so teh cat", cursor = 6, selection = 6..10)
        assertEquals("so teh |", bar.type(" ").text)
        bar.field = FieldText("so teh", cursor = 3, selection = 3..6)
        assertEquals("so x|", bar.type("x").text)
    }

    // The word before it

    @Test
    fun `the next word shows the one before it to be a slip`() {
        assertEquals("got home and |", bar("got hone and ").text)
        assertEquals("got home and,|", bar("got hone and,").text)
        assertEquals("got home from |", bar("got hone frpm ").text)
        assertEquals("got home and\n|", bar("got hone and\n").text)
    }

    @Test
    fun enterKeepsTheRevisionAndItsUndoOnTheSameLine() {
        val bar = bar("got hone and\n")
        assertEquals(listOf("hone"), bar.offeredBack)
        assertEquals("got hone and\n|", bar.takeBack("hone").text)
        assertEquals("got hone and\n|", bar("got hone and\n<").text)
        assertEquals("got hone and|", bar("got hone and\n<<").text)
        assertEquals("got home and\n|", bar("got hone and\nx<").text)
        assertEquals("got home from\n|", bar("got hone frpm\n").text)
        assertEquals("got home frpm\n|", bar("got hone frpm\n<").text)
        assertEquals("in New York\n|", bar("in new yprk\n").text)
        assertEquals("in new yprk\n|", bar("in new yprk\n<").text)
        assertEquals("their busy\n|", bar("their busy\n").text)
        assertEquals("got hone\nand\n|", bar("got hone\nand\n").text)
        assertEquals("got hone and\n|", dictated("got hone |").type("and\n").text)
    }

    @Test
    fun `a name of two words gets both capitals`() {
        assertEquals("in New York |", bar("in new yprk ").text)
        assertEquals("in New York |", bar("in new ").pick("York").text)
        assertEquals("in New York |", bar("in ").pick("new").type("yprk ").text)
        assertEquals("in New York |", bar("in ").glide("new").type(" yprk ").text)
    }

    @Test
    fun `a word that was not typed is not revised`() {
        assertEquals("got hone and |", dictated("got hone |").type("and ").text)
        assertEquals("got hone and |", bar("got ").pick("hone").type("and ").text)
    }

    // Taking back

    @Test
    fun `a backspace takes the correction back, and the word stays so`() {
        val bar = bar("so teh <")
        assertEquals("so teh|", bar.text)
        assertEquals("so teh |", bar.type(" ").text)
        assertEquals(listOf("teh"), bar.meant)
        assertEquals("so teh,|", bar("so teh,<").text)
        assertEquals("so teh\n|", bar("so teh\n<").text)
        assertEquals("so teh❤️|", bar("so teh").key("❤️").type("<").text)
    }

    @Test
    fun `a word taken back and typed anew stays too`() {
        assertEquals("so teh |", bar("so teh <<h ").text)
        assertEquals("so teh |", bar("so teh <<<<teh ").text)
        assertEquals("so ten |", bar("so teh <<n ").text)
        assertEquals("so teh the |", bar("so teh < teh ").text, "only where it was taken back")
    }

    @Test
    fun `a corrected word deleted and typed again as before stays`() {
        assertEquals("so teh |", bar("so teh x<<<<<teh ").text)
        val bar = bar("so teh ")
        bar.field = bar.typing.delete(bar.field, byWord = true)
        assertEquals("so |", bar.text)
        assertEquals("so teh |", bar.type("teh ").text)
    }

    @Test
    fun `a space that stood there before stays there`() {
        assertEquals("in teh| end", dictated("in teh| end").type(" <").text)
        assertEquals("in the,| end", dictated("in teh| end").type(" ,").text)
    }

    @Test
    fun `a backspace takes back the last thing changed`() {
        assertEquals("got hone and |", bar("got hone and <").text, "the word before the finished one")
        assertEquals("got home frpm|", bar("got hone frpm <").text, "the one at the cursor, where both were")
        assertEquals("in new yprk|", bar("in new yprk <").text, "a name whole")
        assertEquals("got hone and|", bar("got hone and <<").text)
    }

    @Test
    fun `only the next key takes back`() {
        val bar = bar("so teh ")
        bar.typing.otherKey()
        assertEquals("so the|", bar.type("<").text)
        assertEquals("so the|", bar("so teh ").at(2).also { it.typing.cursorMoved() }.at(7).type("<").text)
    }

    @Test
    fun `the strip offers the typed word back`() {
        val bar = bar("so teh ")
        assertEquals(listOf("teh"), bar.offeredBack)
        assertEquals("so teh |", bar.takeBack("teh").text)
        assertEquals(emptyList(), bar.offeredBack)
        assertEquals("so teh cat |", bar.type("cat ").text)
        assertEquals(listOf("hone"), bar("got hone and ").offeredBack)
        assertEquals("got hone and |", bar("got hone and ").takeBack("hone").text)
        assertEquals("in new yprk |", bar("in new yprk ").takeBack("yprk").text)
    }

    @Test
    fun `it is offered again when the cursor comes back to it`() {
        val bar = bar("so teh cat ").at(5)
        assertEquals(listOf("teh", "ten"), bar.offeredBack)
        assertEquals("so teh| cat ", bar.takeBack("teh").text)
        assertEquals(listOf("teh"), bar.meant)
        assertEquals(emptyList(), bar("so teh cat ").at(9).offeredBack)
    }

    @Test
    fun `what was changed is found where something else has written`() {
        val bar = bar("so teh cat ")
        bar.field = FieldText("Hallo! ${bar.field.text}", cursor = 13)
        bar.type("x<")
        assertEquals(listOf("teh", "ten"), bar.offeredBack)
        assertEquals("Hallo! so teh| cat ", bar.takeBack("teh").text)
    }

    @Test
    fun `a new text begins with nothing to take back`() {
        val bar = bar("so teh <")
        bar.field = FieldText("")
        assertEquals("so the |", bar.type("so teh ").text)
        bar.typing.forget()
        assertEquals(emptyList(), bar.offeredBack, "closed, and opened with the same text again")
        bar.at(5)
        assertEquals(emptyList(), bar.offeredBack)
    }

    // Capitals

    @Test
    fun `a word gets the capital its language insists on`() {
        assertEquals("so I |", bar("so i ").text)
        assertEquals("so I\n|", bar("so i\n").text)
        assertEquals("so i.|", bar("so i.").text, "i.e.")
        assertEquals("so i |", bar("so i < ").text)
        assertEquals("on monday |", bar("on monday <<y ").text)
    }

    // The space behind a picked word

    @Test
    fun `the space behind a picked word is the one typed next`() {
        assertEquals("so hello |", bar("so hel").pick("hello").type(" ").text)
        assertEquals("so hello  |", bar("so hel").pick("hello").type("  ").text)
        assertEquals("so hello you|", bar("so hel").pick("hello").type("you").text)
        assertEquals("so hello |end", bar("so hel end").at(6).pick("hello").type(" ").text)
    }

    @Test
    fun `a mark takes the space behind a picked word`() {
        assertEquals("so hello,|", bar("so hel").pick("hello").type(",").text)
        assertEquals("so hello)|", bar("so hel").pick("hello").type(")").text)
        assertEquals("so hello\n|", bar("so hel").pick("hello").type("\n").text)
        assertEquals("so hello $|", bar("so hel").pick("hello").type("$").text)
        assertEquals("so hello,| end", bar("so hel end").at(6).pick("hello").type(",").text)
        assertEquals("so hello ,|", bar("so hel").pick("hello").type(" ,").text, "but not the user's own")
    }

    @Test
    fun `a picked word replaces the word at the cursor and no more`() {
        assertEquals("so hello |", bar("so hexlo").at(5).pick("hello").text)
        assertEquals("well-known |", bar("well-knwon").pick("known").text)
        assertEquals("just |call", bar("call").at(0).type("jus").pick("just").text)
        assertEquals("a receipt|?", bar("a recie?").at(7).pick("receipt").text)
        assertEquals("a receipt x|?", bar("a recie?").at(7).pick("receipt").type("x").text)
    }

    @Test
    fun `a glided word is followed by a space and not corrected`() {
        assertEquals("hello you|", Bar().glide("hello").type("you").text)
        assertEquals("teh, |", Bar().glide("teh").type(", ").text)
        assertEquals("teh cat|", Bar().glide("teh").glide("cat").text)
        assertEquals("hell|", Bar().glide("hello").type("<").text)
        val whole = Bar().apply { deletesGlidesWhole = true }
        assertEquals("so |", whole.type("so").glide("hello").type("<").text)
    }

    // Two taps of Space, and letters made of several

    @Test
    fun aPeriodShortcutSettlesTheSamePhraseAsATypedPeriod() {
        val bar = bar("their busy ")
        assertEquals("their busy |", bar.text)
        bar.field = bar.typing.space(bar.field, second = ". ")
        assertEquals("they're busy. |", bar.text)
        assertEquals("their busy. |", bar.type("<").text)
        val comma = bar("their busy ")
        comma.field = comma.typing.space(comma.field, second = ", ")
        assertEquals("their busy, |", comma.text)
        assertEquals("their busy schedule |", bar("their busy schedule ").text)
        assertEquals("they're busy.|", bar("their busy.").text)
    }

    @Test
    fun `two taps of Space write what is set for them`() {
        val bar = bar("so teh ")
        bar.field = bar.typing.space(bar.field, second = ". ")
        assertEquals("so the. |", bar.text)
        bar.field = bar.typing.space(bar.field, second = ". ")
        assertEquals("so the.  |", bar.text, "the sentence has ended")
    }

    @Test
    fun `Korean letters make syllables`() {
        val bar = Bar().apply { composer = HangulUnicode() }
        assertEquals("한국|", bar.type("ㅎㅏㄴㄱㅜㄱ").text)
        assertEquals(FieldText("한"), FieldText("하").compose("ㄴ", HangulUnicode()))
        assertEquals(FieldText("ㄴ"), FieldText("하", 1, selection = 0..1).compose("ㄴ", HangulUnicode()))
    }
}

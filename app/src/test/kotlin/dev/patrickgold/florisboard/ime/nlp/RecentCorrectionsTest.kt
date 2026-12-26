package dev.patrickgold.florisboard.ime.nlp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The changes made in a field, found again when the cursor comes back to one ([RecentCorrections]), driven on a text
 * with a cursor as the keyboard drives it.
 */
class RecentCorrectionsTest {
    /** A text field and the keyboard on it: what is typed, corrected and taken back happens to both. */
    private class Field(var text: String = "", limit: Int = 20) {
        val recent = RecentCorrections(limit)
        var cursor = text.length
        var selectionEnd = cursor

        /** What the app or the user writes without the keyboard's doing anything about it. */
        fun type(typed: String) {
            text = text.replaceRange(cursor, selectionEnd, typed)
            at(cursor + typed.length)
        }

        /** Typed on the keys, which the keyboard knows of. */
        private fun typeKeys(typed: String) {
            for (key in typed) {
                type(key.toString())
                recent.moved(cursor - 1, 1)
            }
        }

        fun at(position: Int) {
            cursor = position
            selectionEnd = position
        }

        /** The cursor right behind the [nth] place [word] stands at, from 1. */
        fun behind(word: String, nth: Int = 1) = at(placeOf(word, nth) + word.length)

        fun select(word: String) {
            cursor = placeOf(word)
            selectionEnd = cursor + word.length
        }

        private fun placeOf(word: String, nth: Int = 1): Int {
            var place = -1
            repeat(nth) { place = text.indexOf(word, place + 1).also { check(it >= 0) { "no $word in $text" } } }
            return place
        }

        /** [typed] ends at the cursor and becomes [corrected]. */
        fun correct(typed: String, corrected: String, ending: String = " ", isPlaceKnown: Boolean = true) {
            typeKeys(typed)
            val before = text.take(cursor - typed.length)
            val change = if (typed.equals(corrected, ignoreCase = true)) SilentChange.CAPITAL else SilentChange.CORRECTION
            recent.noted(
                AutoCorrection(corrected, typed, change, start = if (isPlaceKnown) before.length else -1),
                textBefore = before,
                atEndOfText = cursor == text.length,
            )
            recent.moved(cursor, corrected.length - typed.length)
            text = before + corrected + text.drop(cursor)
            at(before.length + corrected.length)
            typeKeys(ending)
        }

        /** The word before the last one is revised once the last one has ended, as in "a while lot ". */
        fun revise(typed: String, revised: String, change: SilentChange = SilentChange.CORRECTION) {
            val start = text.lastIndexOf(typed)
            text = text.replaceRange(start, start + typed.length, revised)
            at(cursor + revised.length - typed.length)
            recent.noted(
                AutoCorrection(revised, typed, change, start), text.take(start), atEndOfText = false,
                textBehind = text.length - start - revised.length,
            )
            recent.moved(start + typed.length, revised.length - typed.length)
        }

        /** Backspace, [times] times: a letter each, or what is selected. */
        fun backspace(times: Int = 1) = repeat(times) {
            val from = selectionEnd
            val to = if (cursor == selectionEnd) cursor - 1 else cursor
            text = text.removeRange(to, from)
            at(to)
            recent.deleted(from, to, leavesEmpty = text.isEmpty())
        }

        /**
         * [word] typed by the user, over what is selected if anything is, and ended. Returns the word the keyboard had
         * made of it before, when this takes that back.
         */
        fun write(word: String, ending: String = " "): String? {
            recent.writing(isFieldEmpty = text.isEmpty())
            if (selectionEnd > cursor) recent.deleted(selectionEnd, cursor, leavesEmpty = false)
            val start = cursor
            typeKeys(word)
            val stays = recent.staysAsTyped(word, start)
            val takenBack = recent.wordEnded(word, start)?.inserted
            assertEquals(takenBack != null, stays, "the strip says beforehand what Space will do")
            typeKeys(ending)
            return takenBack
        }

        fun found(knowsPlace: Boolean = true): RecentCorrections.Found? = recent.find(
            textBefore = text.take(cursor),
            selected = text.substring(cursor, selectionEnd),
            textAfter = text.drop(selectionEnd),
            start = if (knowsPlace) cursor else -1,
        )

        /** The word the strip offers first. */
        fun offered(knowsPlace: Boolean = true): String? = found(knowsPlace)?.entry?.correction?.replaced

        /** The tap on it. */
        fun takeBack() {
            val found = assertNotNull(found())
            val correction = found.entry.correction
            if (!found.isSelected) {
                assertTrue(text.take(cursor).endsWith(correction.inserted.take(found.behindCursor)))
                assertTrue(text.drop(cursor).startsWith(correction.inserted.drop(found.behindCursor)))
                val start = cursor - found.behindCursor
                selectionEnd = cursor + found.aheadOfCursor
                cursor = start
            }
            type(correction.replaced)
            putBack(correction)
        }

        /** The backspace right after [corrected] was written for [typed], with [ending] behind it. */
        fun undo(typed: String, corrected: String, ending: String = " ", isKept: Boolean = true) {
            val start = cursor - ending.length - corrected.length
            assertTrue(text.startsWith(corrected + ending, start))
            val isCapital = typed.equals(corrected, ignoreCase = true)
            val change = if (isCapital) SilentChange.CAPITAL else SilentChange.CORRECTION
            if (!isKept) recent.clear()
            text = text.replaceRange(start, start + corrected.length, typed)
            at(cursor + typed.length - corrected.length)
            putBack(AutoCorrection(corrected, typed, change, start))
        }

        private fun putBack(correction: AutoCorrection) {
            recent.takenBack(correction)
            val end = correction.start + correction.inserted.length
            recent.moved(end, correction.replaced.length - correction.inserted.length)
        }

        /** Whether the word the cursor is right behind stays as typed when it ends now, [length] long. */
        fun stays(length: Int): Boolean = recent.staysAsTyped(text.substring(cursor - length, cursor), cursor - length)

        /** That word ends. Returns the word the keyboard had made of it, when this takes that back for good. */
        fun end(length: Int, ending: String = " "): String? {
            val takenBack = recent.wordEnded(text.substring(cursor - length, cursor), cursor - length)?.inserted
            typeKeys(ending)
            return takenBack
        }
    }

    @Test
    fun `a word changed some words ago is offered as typed when the cursor comes back to it`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat and left")
        assertNull(field.offered(), "at the end of another word")
        field.behind("the")
        assertEquals("teh", field.offered())
        assertEquals("teh", field.offered(knowsPlace = false), "told by the text in front of it alone")
        field.takeBack()
        assertEquals("I saw teh cat and left", field.text)
        assertEquals("I saw teh".length, field.cursor)
        assertNull(field.offered(), "once")
    }

    @Test
    fun `the cursor may stand anywhere in the word but not in front of it`() {
        for (inside in 1..3) {
            val field = Field("I saw ")
            field.correct("teh", "the")
            field.type("cat")
            field.at(6 + inside)
            assertEquals("teh", field.offered(), "$inside letters in")
            field.takeBack()
            assertEquals("I saw teh cat", field.text)
        }
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.at(6)
        assertNull(field.offered())
    }

    @Test
    fun `a double tap on the word finds it too`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.select("the")
        assertTrue(assertNotNull(field.found()).isSelected)
        field.takeBack()
        assertEquals("I saw teh cat", field.text)

        val other = Field("I saw ")
        other.correct("teh", "the")
        other.type("cat")
        other.select("the cat")
        assertNull(other.offered(), "more than the word is selected")
        other.select("th")
        assertNull(other.offered(), "less than the word is selected")
    }

    @Test
    fun `two words typed as one are found as a whole`() {
        val field = Field("that is ")
        field.correct("alot", "a lot")
        field.type("of work")
        field.behind("a lot")
        assertEquals("alot", field.offered())
        field.at(field.cursor - 4)
        assertEquals("alot", field.offered(), "at the first of them")
        field.takeBack()
        assertEquals("that is alot of work", field.text)
    }

    @Test
    fun `the same word elsewhere is the user's own`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("end of the road")
        field.behind("the", nth = 2)
        assertNull(field.offered())
    }

    @Test
    fun `a word that only holds the changed one is another word`() {
        val field = Field("I saw ")
        field.correct("teh", "the", ending = "")
        field.type("n ")
        field.at(9)
        assertNull(field.offered(), "then")

        val possessive = Field("I saw ")
        possessive.correct("jhon", "john", ending = "")
        possessive.type("'s car")
        possessive.at(10)
        assertNull(possessive.offered(), "john's")

        val quoted = Field("I saw '")
        quoted.correct("teh", "the", ending = "'")
        quoted.behind("the")
        assertEquals("teh", quoted.offered(), "a quote is no letter of it")
    }

    @Test
    fun `it is found again after something was written further up`() {
        val field = Field("I went out and saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.at(0)
        field.type("Yesterday ")
        field.behind("the")
        assertEquals("teh", field.offered())
        field.takeBack()
        assertEquals("Yesterday I went out and saw teh cat", field.text)
    }

    @Test
    fun `at the start of the text nothing stands in front of it`() {
        val field = Field()
        field.correct("Teh", "The")
        field.type("cat. The end")
        field.behind("The")
        assertEquals("Teh", field.offered())
        field.behind("The", nth = 2)
        assertNull(field.offered(), "not at every word that starts a sentence")
    }

    @Test
    fun `a revision is one like any other, and the words after it move with it`() {
        val field = Field("a ")
        field.type("whle ")
        field.correct("lto", "lot")
        field.revise("whle", "while")
        field.type("of it")
        field.behind("lot")
        assertEquals("lto", field.offered(), "its place moved, and what stands before it changed")
        field.behind("while")
        assertEquals("whle", field.offered())
        field.takeBack()
        assertEquals("a whle lot of it", field.text)
        field.behind("lot")
        assertEquals("lto", field.offered())
    }

    @Test
    fun `a word written anew at the same place takes the place of the old one`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.correct("cta", "cat")
        field.text = "I saw "
        field.at(6)
        field.correct("thw", "the")
        field.type("cat")
        field.behind("the")
        assertEquals("thw", field.offered())
        field.behind("cat")
        assertNull(field.offered(), "what stood further on was deleted")
    }

    @Test
    fun `a change made in the middle of the text keeps what stands after it`() {
        val field = Field("I ")
        field.type("saw it on the table ")
        field.correct("adn", "and")
        field.type("left")
        field.behind("I ")
        field.correct("jsut", "just")
        field.behind("and")
        assertEquals("adn", field.offered(), "by the text in front of it")
        field.behind("just")
        assertEquals("jsut", field.offered())
    }

    @Test
    fun `only so many are kept, the newest`() {
        val field = Field(limit = 2)
        field.correct("teh", "the")
        field.correct("cta", "cat")
        field.correct("adn", "and")
        field.behind("the")
        assertNull(field.offered())
        field.behind("cat")
        assertEquals("cta", field.offered())
        field.behind("and")
        assertEquals("adn", field.offered())
    }

    @Test
    fun `nothing is offered where the editor does not say where the word stood`() {
        val field = Field("I saw ")
        field.correct("teh", "the", isPlaceKnown = false)
        field.behind("the")
        assertNull(field.offered())
    }

    @Test
    fun `nothing is left once the field is`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.recent.clear()
        field.behind("the")
        assertNull(field.offered())
        assertTrue(field.recent.isEmpty)
    }

    @Test
    fun `a changed word deleted and typed again as before is taken back`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("the ".length)
        assertEquals("the", field.write("teh"))
        assertEquals("I saw teh ", field.text)
        field.backspace("teh ".length)
        assertNull(field.write("teh"), "once")

        val inPart = Field("I saw ")
        inPart.correct("teh", "the")
        inPart.type("cat")
        inPart.behind("the")
        inPart.backspace(2)
        inPart.type("eh")
        assertEquals("the", inPart.recent.wordEnded("teh", 6)?.inserted, "two of its letters deleted, two typed")
    }

    @Test
    fun `a word taken back stays when only the space behind it goes`() {
        for ((typed, corrected) in listOf("cornel" to "colonel", "teh" to "the", "occured" to "occurred")) {
            for (ending in listOf(" ", ",", "'", "\n")) {
                val field = Field("We met ")
                field.correct(typed, corrected)
                field.undo(typed, corrected)
                assertNull(field.offered(), "nothing left to take back")
                field.backspace()
                assertEquals("We met $typed", field.text)
                assertTrue(field.stays(typed.length), "$typed at '$ending'")
                assertNull(field.end(typed.length, ending), "the space may have been all that was meant to go")
                field.backspace()
                assertTrue(field.stays(typed.length), "$typed, ended twice")
            }
        }
    }

    @Test
    fun `a word taken back stays in what an apostrophe or a hyphen makes of it`() {
        for (more in listOf("'s", "\u2019s", "-Holton")) {
            val field = Field("We met ")
            field.correct("cornel", "colonel")
            field.undo("cornel", "colonel")
            field.backspace()
            field.type(more)
            assertTrue(field.stays("cornel$more".length), more)
            assertNull(field.end("cornel$more".length), more)
        }
        val capital = Field("and ")
        capital.correct("i", "I")
        capital.undo("i", "I")
        capital.backspace()
        assertTrue(capital.stays(1))
        capital.type("'m")
        assertTrue(!capital.stays(3), "a small i says nothing of i'm")
    }

    @Test
    fun `a word taken back, deleted and typed again is taken back for good`() {
        val field = Field("We met ")
        field.correct("cornel", "colonel")
        field.undo("cornel", "colonel")
        field.backspace("cornel ".length)
        assertEquals("colonel", field.write("cornel"))

        val partly = Field("We met ")
        partly.correct("cornel", "colonel")
        partly.undo("cornel", "colonel")
        partly.backspace("el ".length)
        partly.type("el")
        assertTrue(partly.stays("cornel".length))
        assertEquals("colonel", partly.end("cornel".length))
    }

    @Test
    fun `a revised word deleted with the one behind it and typed again is taken back`() {
        for (isUndone in listOf(false, true)) {
            val field = Field("Hello, ")
            field.type("were going ")
            field.revise("were", "we're")
            if (isUndone) field.undo("were", "we're", ending = " going ")
            field.backspace(field.text.length - "Hello, ".length)
            assertEquals("we're", field.write("were"), "undone first: $isUndone")
        }
        val goneOn = Field("Hello, ")
        goneOn.type("were going ")
        goneOn.revise("were", "we're")
        goneOn.type("to ")
        goneOn.backspace(goneOn.text.length - "Hello, ".length)
        assertNull(goneOn.write("were"), "more words had followed by then")
    }

    @Test
    fun `another word at the place of one taken back is judged like any other`() {
        val field = Field("We met ")
        field.correct("cornel", "colonel")
        field.undo("cornel", "colonel")
        field.backspace("cornel ".length)
        assertNull(field.write("cornre"))
        field.backspace("cornre ".length)
        assertNull(field.write("cornel"), "and the place is free again")

        val longer = Field("We met ")
        longer.correct("cornel", "colonel")
        longer.undo("cornel", "colonel")
        longer.backspace()
        longer.type("s")
        assertTrue(!longer.stays("cornels".length))
        assertNull(longer.end("cornels".length))
    }

    /** "nwe" becomes "new" at its own Space, and "New" once "york" stands behind it. */
    private fun nweYork() = Field("to ").apply {
        correct("nwe", "new")
        type("York ")
        revise("new", "New", SilentChange.CAPITAL)
    }

    @Test
    fun `a word changed twice is offered back as it was typed`() {
        val field = nweYork()
        assertEquals("to New York ", field.text)
        assertEquals("to nwe York ", field.recent.within(field.text, 0).takenOutOf(field.text, 0))
        field.behind("New")
        val change = assertNotNull(field.found()).entry.correction
        assertEquals(AutoCorrection("New", "nwe", SilentChange.CORRECTION, start = 3), change)
        field.takeBack()
        assertEquals("to nwe York ", field.text)
        assertNull(field.offered(), "nothing is left to take back")
        assertTrue(field.stays(length = 3))
    }

    @Test
    fun `the last change of a word changed twice can be taken back alone`() {
        val field = nweYork()
        field.undo("new", "New", ending = " York ")
        assertEquals("to new York ", field.text)
        field.behind("new")
        assertTrue(field.stays(length = 3), "Space gives it no capital again")
        assertEquals("nwe", field.offered(), "and what it was before is still there")
        field.takeBack()
        assertEquals("to nwe York ", field.text)
        assertNull(field.offered())
    }

    @Test
    fun `a word changed twice and typed again as at first is taken back`() {
        fun deleted() = nweYork().apply {
            backspace(times = "New York ".length)
            assertEquals("to ", text)
        }
        assertEquals("new", deleted().write("nwe"), "the first change of it")
        assertEquals("New", deleted().write("new"), "the second")
        assertNull(deleted().write("now"))
    }

    @Test
    fun `a word taken back moves with the text in front of it, and what follows it moves with the word`() {
        val field = Field("We met ")
        field.correct("cornel", "colonel")
        field.undo("cornel", "colonel")
        field.correct("adn", "and")
        field.behind("We ")
        field.correct("jsut", "just")
        field.behind("cornel")
        assertTrue(field.stays("cornel".length))
        field.behind("and")
        assertEquals("adn", field.offered())
        field.behind("We just")
        field.backspace("We just".length)
        field.behind("cornel")
        assertTrue(field.stays("cornel".length))
    }

    @Test
    fun `more than the word deleted, one taken back starts afresh as well`() {
        val field = Field("We met ")
        field.correct("cornel", "colonel")
        field.undo("cornel", "colonel")
        field.type("in the park")
        field.backspace("cornel in the park".length)
        assertNull(field.write("cornel"))
    }

    @Test
    fun `a change that was never kept stays as well once it is taken back`() {
        val field = Field("so do ")
        field.correct("i", "I")
        field.undo("i", "I", isKept = false)
        field.backspace()
        assertTrue(field.stays(1))
        field.behind("so do")
        assertTrue(!field.stays(2))

        val recent = RecentCorrections()
        recent.takenBack(AutoCorrection("colonel", "cornel", SilentChange.CORRECTION, start = -1))
        assertTrue(recent.isEmpty, "nor does one without a place")
    }

    @Test
    fun `typed over the selected word it is taken back too`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.select("the")
        assertEquals("the", field.write("teh", ending = ""))
        assertEquals("I saw teh cat", field.text)
    }

    @Test
    fun `another word typed in its place takes nothing back`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("the ".length)
        assertNull(field.write("ten"))
        field.backspace("ten ".length)
        assertNull(field.write("teh"), "that slip is judged like any other")
    }

    @Test
    fun `a word that is being deleted is not offered as typed`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace(2)
        field.type("e")
        assertNull(field.offered())
    }

    @Test
    fun `whoever deletes more than the word starts afresh`() {
        val field = Field("I saw ")
        field.correct("teh", "the")
        field.backspace("w the ".length)
        field.type("w ")
        assertNull(field.write("teh"))

        // Also where the deleting stops exactly at the word, or in it, key by key or all at once.
        for (left in listOf("I saw ", "I saw t")) {
            val long = Field("I saw ")
            long.correct("teh", "the")
            long.type("cat runing over the road")
            long.backspace(long.text.length - left.length)
            assertNull(long.write("teh".drop(left.length - 6)), left)

            val swiped = Field("I saw ")
            swiped.correct("teh", "the")
            swiped.type("cat runing over the road")
            swiped.at(left.length)
            swiped.selectionEnd = swiped.text.length
            swiped.backspace()
            assertEquals(left, swiped.text)
            assertNull(swiped.write("teh".drop(left.length - 6)), left)
        }

        val whole = Field()
        whole.correct("Teh", "The")
        whole.type("cat sat")
        whole.backspace("The cat sat".length)
        assertNull(whole.write("Teh"), "the whole text deleted, where nothing stands before the word")

        val selected = Field()
        selected.correct("Teh", "The")
        selected.type("cat sat")
        selected.select("The cat sat")
        assertNull(selected.write("Teh"), "all of it typed over")
    }

    @Test
    fun `the first word of a text can be typed again as well`() {
        val field = Field()
        field.correct("Teh", "The", ending = ". ")
        field.backspace("The. ".length)
        assertEquals("", field.text)
        assertEquals("The", field.write("teh"), "whatever its case")
    }

    @Test
    fun `where only the case was changed the case has to be the typed one`() {
        val field = Field("on ")
        field.correct("monday", "Monday")
        field.backspace("Monday ".length)
        assertNull(field.write("Monday"))

        val again = Field("on ")
        again.correct("monday", "Monday")
        again.backspace("Monday ".length)
        assertEquals("Monday", again.write("monday"))
    }

    @Test
    fun `what the app emptied is another text`() {
        val sent = Field()
        sent.correct("Teh", "The")
        sent.text = ""
        sent.at(0)
        assertNull(sent.write("Teh"))
        assertTrue(sent.recent.isEmpty)

        val deletedThenSent = Field()
        deletedThenSent.correct("Teh", "The")
        deletedThenSent.backspace("The ".length)
        deletedThenSent.recent.emptied()
        assertEquals("The", deletedThenSent.write("Teh"), "the report of a field the user emptied")
        deletedThenSent.correct("cta", "cat")
        deletedThenSent.text = ""
        deletedThenSent.recent.emptied()
        assertTrue(deletedThenSent.recent.isEmpty)
    }

    @Test
    fun `what is deleted further up moves the words after it`() {
        val field = Field("I really saw ")
        field.correct("teh", "the")
        field.type("cat")
        field.behind("really ")
        field.backspace("really ".length)
        field.behind("the")
        assertEquals("teh", field.offered())
        field.backspace("the".length)
        assertEquals("the", field.write("teh", ending = ""))
        assertEquals("I saw teh cat", field.text)
    }

    @Test
    fun `a word replaced further up leaves the next one where it is`() {
        for (other in listOf("dog", "elephant", "ox")) {
            val field = Field("I saw the cat ")
            field.correct("adn", "and")
            field.type("left")
            field.behind("cat")
            field.backspace("cat".length)
            field.write(other, ending = "")
            field.behind("and")
            assertEquals("adn", field.offered(), other)
        }
    }

    @Test
    fun `a word corrected further up leaves the next one where it is`() {
        for ((typed, corrected) in listOf("jsut" to "just", "occured" to "occurred", "tthhe" to "the")) {
            val field = Field("I ")
            field.type("saw ")
            field.correct("adn", "and")
            field.type("left")
            field.at(2)
            field.correct(typed, corrected)
            field.behind("and")
            assertEquals("adn", field.offered(), corrected)
        }
        val field = Field("a ")
        field.type("whhhle ")
        field.correct("lto", "lot")
        field.revise("whhhle", "while")
        field.behind("lot")
        assertEquals("lto", field.offered(), "the word behind a revision that made the text shorter")
    }

    @Test
    fun `all that was changed in a name is put back at once`() {
        val field = Field("teh mail is ")
        field.correct("jhon", "john", ending = "-")
        field.correct("smtih", "smith", ending = "-")
        field.type("lee")
        val start = "teh mail is ".length
        val name = field.text.drop(start)
        assertEquals("john-smith-lee", name)
        val changes = field.recent.within(name, start)
        assertEquals(listOf("smtih", "jhon"), changes.map { it.replaced })
        assertEquals("jhon-smtih-lee", changes.takenOutOf(name, start))

        assertEquals(listOf("smtih"), field.recent.within("smith-lee", start + 5).map { it.replaced }, "and none before it")
        assertEquals(emptyList(), field.recent.within("mark-smyth-lee", start), "nothing that no longer stands")
        assertEquals(emptyList(), field.recent.within(name, -1), "nor where the place is not known")

        // Of another length than what was typed.
        val longer = Field("")
        longer.correct("recieved", "received", ending = "-")
        longer.correct("tommorow", "tomorrow", ending = "-")
        longer.correct("occured", "occurred", ending = ".")
        assertEquals("recieved-tommorow-occured.", longer.recent.within(longer.text, 0).takenOutOf(longer.text, 0))
    }

    @Test
    fun `an editor that curls the apostrophe it is sent holds the same words`() {
        val field = Field("I ").apply {
            correct("dont", "don't")
            correct("dodn't", "didn't")
        }
        field.text = field.text.replace('\'', '’')
        field.behind("didn’t")
        assertEquals("dodn't", field.offered())
        field.select("don’t")
        assertEquals("dont", field.offered())
        field.behind("didn’")
        assertEquals("dodn't", field.offered(knowsPlace = false), "found by the text before it")
        assertEquals("I dont dodn't ", field.recent.within(field.text, 0).takenOutOf(field.text, 0))

        field.behind("didn’t ")
        field.backspace(times = 7)
        assertEquals("didn't", field.write("dodn’t"), "typed again as before")
    }

    @Test
    fun `what else the word could have become comes with it`() {
        fun word(text: String, isTaken: Boolean = false) =
            WordSuggestionCandidate(text, isEligibleForAutoCommit = isTaken)
        val strip = listOf(word("tge"), word("the", isTaken = true), word("The"), word("tie"), word("tee"), word("toe"))
        val others = strip.otherReadings(typed = "tge")
        assertEquals(listOf("tie", "tee"), others.map { it.text }, "neither the typed word nor the one taken")
        assertEquals(emptyList(), strip.drop(2).otherReadings(typed = "tge"), "nothing taken, nothing to choose over")

        val recent = RecentCorrections()
        fun noted(inserted: String) = recent.noted(
            AutoCorrection(inserted, "tge", SilentChange.CORRECTION, start = 6), "I saw ", atEndOfText = true, others,
        )
        noted("the")
        assertEquals(others, recent.find("I saw the", "", " cat", start = 9)?.others)
        assertEquals(emptyList(), recent.find("I saw ", "the", " cat", start = 6)?.others, "selected")
        noted("t he")
        assertEquals(emptyList(), recent.find("I saw t he", "", " cat", start = 10)?.others, "two words")
    }

    @Test
    fun `deleting and retyping an undone name keeps both capitals off only for that name`() {
        val recent = RecentCorrections()
        val first = AutoCorrection("New", "new", SilentChange.CAPITAL, start = 3)
        val last = AutoCorrection("York", "york", SilentChange.CAPITAL, start = 7)
        recent.noted(last, "To new ", atEndOfText = true)
        recent.noted(first, "To ", atEndOfText = false, textBehind = 6)
        recent.takenBack(last)
        recent.takenBack(first, last)
        for (i in 12 downTo 4) recent.deleted(i, i - 1, leavesEmpty = false)
        for (i in 3..5) recent.moved(i, 1)
        assertNull(recent.wordEnded("new", 3), "do not learn to reject New on its own")
        assertTrue(recent.staysAsTyped("york", 7))
        assertFalse(recent.staysAsTyped("jersey", 7))
        assertFalse(recent.staysAsTyped("york", 17))
        assertFalse(recent.staysAsTyped("York", 7))
        recent.clear()
        assertFalse(recent.staysAsTyped("york", 7))
    }

    @Test
    fun `reversing a correction does not offer the same word as its own undo`() {
        val recent = RecentCorrections()
        recent.noted(AutoCorrection("right", "tight", SilentChange.CORRECTION, 4), "Any ", true)
        recent.noted(AutoCorrection("tight", "right", SilentChange.CORRECTION, 4), "Any ", false)
        val remaining = recent.within("Any tight corner ", 0).single()
        assertEquals("right", remaining.replaced)
        assertEquals("tight", remaining.inserted)
    }
}
